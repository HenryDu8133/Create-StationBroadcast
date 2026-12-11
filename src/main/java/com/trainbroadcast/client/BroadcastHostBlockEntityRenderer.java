package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.BroadcastHostBlock;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import org.joml.Matrix4f;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

@OnlyIn(Dist.CLIENT)
public class BroadcastHostBlockEntityRenderer implements BlockEntityRenderer<BroadcastHostBlockEntity> {

    private static final ResourceLocation PANEL_TEXTURE =
        ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "textures/block/panel_white.png");

    private static final float FRONT_MIN = 0.5F / 16.0F;
    private static final float FRONT_MAX = 15.5F / 16.0F;

    private static final float PANEL_U0 = 2.2F / 16.0F;
    private static final float PANEL_U1 = 10.4F / 16.0F;
    private static final float PANEL_Y0 = 1.1F / 16.0F;
    private static final float PANEL_Y1 = 5.0F / 16.0F;

    private static final float TEXT_U0 = 2.45F / 16.0F;
    private static final float TEXT_U1 = 10.15F / 16.0F;
    private static final float TEXT_Y = 4.75F / 16.0F;
    private static final float TEXT_SCALE = 1.0F / 192.0F;
    private static final float TEXT_LINE_PITCH = 9.0F;
    private static final int TEXT_MAX_PX = Math.round((TEXT_U1 - TEXT_U0) * 192.0F) - 2;
    private static final int TEXT_MAX_LINES = 5;

    private static final float LAMP_U0 = 1.3F / 16.0F;
    private static final float LAMP_U1 = 1.95F / 16.0F;
    private static final float LAMP_Y0 = 4.9F / 16.0F;
    private static final float LAMP_Y1 = 5.55F / 16.0F;

    private static final int SEGMENTS = 12;
    private static final float SEG_HEIGHT = 0.11F / 16.0F;
    private static final float SEG_PITCH = 0.17F / 16.0F;
    private static final float METER_Y0 = 2.1F / 16.0F;
    private static final float[][] COLUMNS = {
        {10.75F / 16.0F, 11.35F / 16.0F},
        {12.55F / 16.0F, 13.15F / 16.0F}
    };

    private static final int[] OFF_COLOR = {0x14, 0x18, 0x1E, 255};

    private static final int TEXT_MAIN = 0xFFE7B0;
    private static final int TEXT_LIVE = 0x7CF08C;
    private static final int TEXT_IDLE = 0x8A939E;
    private static final int TEXT_TIME = 0x9FD8FF;
    private static final int TEXT_DIM = 0x9AA6B2;
    private static final int TEXT_BGM = 0x6FD3FF;

    private static final float METER_LAG_SECONDS = 0.20F;

    private final java.util.Map<BroadcastHostBlockEntity, Float> meterLevels =
        new java.util.WeakHashMap<>();

    public BroadcastHostBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(BroadcastHostBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int light, int overlay) {
        var state = be.getBlockState();
        if (!state.hasProperty(BroadcastHostBlock.FACING))
            return;
        boolean lit = ownsCurrentBroadcast(be) && AnnouncementSequencer.isAudible();

        float master = Math.max(0.0F, Math.min(2.0F, be.getMasterVolume()));
        float target = lit
            ? Math.min(1.0F, AnnouncementSequencer.currentLevel(METER_LAG_SECONDS)
                * Math.max(0.05F, master))
            : 0.0F;
        float meter = this.meterLevels.getOrDefault(be, 0.0F);
        if (target > meter)
            meter = target;
        else
            meter += (target - meter) * 0.25F;
        this.meterLevels.put(be, meter);
        float level = meter;
        Direction facing = state.getValue(BroadcastHostBlock.FACING);

        VertexConsumer vc = buffer.getBuffer(RenderType.entitySolid(PANEL_TEXTURE));
        Matrix4f pose = poseStack.last().pose();

        faceQuad(vc, pose, facing, PANEL_U0, PANEL_U1, PANEL_Y0, PANEL_Y1, 0.0010F,
            new int[]{0x08, 0x0A, 0x0E, 255});
        faceQuad(vc, pose, facing, PANEL_U0, PANEL_U1, PANEL_Y1 - 0.06F / 16.0F, PANEL_Y1,
            0.0016F, new int[]{0x1B, 0x26, 0x30, 255});

        int[] lampColor = lit
            ? new int[]{0x46, 0xF0, 0x76}
            : new int[]{0x55, 0x22, 0x22};
        frontBox(vc, pose, facing, LAMP_U0, LAMP_U1, LAMP_Y0, LAMP_Y1, 0.0010F, 0.0090F,
            new int[]{0x18, 0x1B, 0x20, 255});
        frontBox(vc, pose, facing, LAMP_U0 + 0.12F / 16.0F, LAMP_U1 - 0.12F / 16.0F,
            LAMP_Y0 + 0.12F / 16.0F, LAMP_Y1 - 0.12F / 16.0F, 0.0090F, 0.0190F, lampColor);

        int litSeg = litSegments(level);
        for (float[] column : COLUMNS) {
            for (int i = 0; i < SEGMENTS; i++) {
                float y0 = METER_Y0 + i * SEG_PITCH;
                faceQuad(vc, pose, facing, column[0], column[1], y0, y0 + SEG_HEIGHT, 0.0035F,
                    i < litSeg ? segmentColor(i) : OFF_COLOR);
            }
        }

        drawPanelText(be, poseStack, buffer, facing, lit);
    }

    private static boolean ownsCurrentBroadcast(BroadcastHostBlockEntity be) {
        String scope = AnnouncementSequencer.getCurrentStation();
        return scope.isBlank() || stationMatches(scope, be);
    }

    /** 判断某个站点标识（播报或 BGM）是否属于该广播主机。 */
    private static boolean stationMatches(String scope, BroadcastHostBlockEntity be) {
        if (scope == null || scope.isBlank())
            return false;
        String id = be.getStationId() == null ? "" : be.getStationId().trim().toLowerCase(Locale.ROOT);
        String name = be.getChineseName() == null ? "" : be.getChineseName().trim();
        String lower = scope.toLowerCase(Locale.ROOT);
        if (!id.isEmpty() && (lower.equals(id) || lower.contains(id) || id.contains(lower)))
            return true;
        return !name.isEmpty() && scope.equalsIgnoreCase(name);
    }

    /** 该主机对应站点正在播放的 BGM 曲目 token；无则返回空串。 */
    private static String bgmTrackFor(BroadcastHostBlockEntity be) {
        return stationMatches(BgmController.currentStation(), be) ? BgmController.currentTrackToken() : "";
    }

    private static void drawPanelText(BroadcastHostBlockEntity be, PoseStack poseStack,
                                      MultiBufferSource buffer, Direction facing, boolean lit) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.font == null)
            return;

        String site = be.getChineseName();
        if (site == null || site.isBlank())
            site = be.getStationId();
        if (site == null || site.isBlank())
            site = Component.translatable("create_stationbroadcast.misc.host_unbound").getString();

        String content = lit ? AnnouncementSequencer.getCurrentTitle() : "";
        if (content == null || content.isBlank())
            content = "—";

        Font font = mc.font;
        List<String> lines = new ArrayList<>(TEXT_MAX_LINES);
        List<Integer> colors = new ArrayList<>(TEXT_MAX_LINES);
        lines.add(TextWrap.ellipsis(font, site, TEXT_MAX_PX));
        colors.add(TEXT_MAIN);
        lines.add(lit
            ? Component.translatable("create_stationbroadcast.misc.host_playing").getString()
            : Component.translatable("create_stationbroadcast.misc.host_idle").getString());
        colors.add(lit ? TEXT_LIVE : TEXT_IDLE);
        lines.add(timeText(be));
        colors.add(TEXT_TIME);
        String bgmTrack = bgmTrackFor(be);
        if (!bgmTrack.isBlank()) {
            lines.add(TextWrap.ellipsis(font,
                Component.translatable("create_stationbroadcast.misc.host_bgm", bgmTrack).getString(), TEXT_MAX_PX));
            colors.add(TEXT_BGM);
        }
        int contentCap = TEXT_MAX_LINES - lines.size();
        if (contentCap > 0) {
            for (String line : TextWrap.wrap(font, "> " + content, TEXT_MAX_PX, contentCap)) {
                lines.add(line);
                colors.add(TEXT_DIM);
            }
        }

        poseStack.pushPose();
        float offset = 0.0018F;
        switch (facing) {
            case SOUTH -> poseStack.translate(1.0F - TEXT_U1, TEXT_Y, FRONT_MAX + offset);
            case EAST -> {
                poseStack.translate(FRONT_MAX + offset, TEXT_Y, TEXT_U1);
                poseStack.mulPose(Axis.YP.rotationDegrees(90));
            }
            case WEST -> {
                poseStack.translate(FRONT_MIN - offset, TEXT_Y, 1.0F - TEXT_U1);
                poseStack.mulPose(Axis.YP.rotationDegrees(-90));
            }
            default -> {
                poseStack.translate(TEXT_U1, TEXT_Y, FRONT_MIN - offset);
                poseStack.mulPose(Axis.YP.rotationDegrees(180));
            }
        }
        poseStack.scale(TEXT_SCALE, -TEXT_SCALE, TEXT_SCALE);

        for (int i = 0; i < lines.size() && i < TEXT_MAX_LINES; i++) {
            font.drawInBatch(lines.get(i), 0.0F, i * TEXT_LINE_PITCH, colors.get(i), false,
                poseStack.last().pose(), buffer, Font.DisplayMode.NORMAL, 0, 0xF000F0);
        }
        poseStack.popPose();
    }

    private static String timeText(BroadcastHostBlockEntity be) {
        var level = be.getLevel();
        if (level == null)
            return "--:--:--";
        long totalSeconds = Math.floorMod(level.getGameTime() / 20L + 6L * 3600L, 86_400L);
        int hours = (int) (totalSeconds / 3600L);
        int minutes = (int) (totalSeconds / 60L % 60L);
        int seconds = (int) (totalSeconds % 60L);
        return String.format("%02d:%02d:%02d", hours, minutes, seconds);
    }

    private static int litSegments(float level) {
        return Math.max(0, Math.min(SEGMENTS, Math.round(level * SEGMENTS)));
    }

    private static void faceQuad(VertexConsumer vc, Matrix4f pose, Direction facing,
                                 float u0, float u1, float y0, float y1, float offset, int[] c) {
        faceQuad(vc, pose, facing, u0, u1, y0, y1, offset, c, c.length > 3 ? c[3] : 255);
    }

    private static void faceQuad(VertexConsumer vc, Matrix4f pose, Direction facing,
                                 float u0, float u1, float y0, float y1, float offset,
                                 int[] c, int alpha) {
        float x0, x1, z0, z1;
        boolean alongX;
        switch (facing) {
            case SOUTH -> {
                x0 = 1.0F - u1;
                x1 = 1.0F - u0;
                z0 = z1 = FRONT_MAX + offset;
                alongX = false;
            }
            case EAST -> {
                z0 = u0;
                z1 = u1;
                x0 = x1 = FRONT_MAX + offset;
                alongX = true;
            }
            case WEST -> {
                z0 = 1.0F - u1;
                z1 = 1.0F - u0;
                x0 = x1 = FRONT_MIN - offset;
                alongX = true;
            }
            default -> {
                x0 = u0;
                x1 = u1;
                z0 = z1 = FRONT_MIN - offset;
                alongX = false;
            }
        }

        if (alongX) {
            float x = x0;
            addVertex(vc, pose, x, y0, z0, c, alpha);
            addVertex(vc, pose, x, y1, z0, c, alpha);
            addVertex(vc, pose, x, y1, z1, c, alpha);
            addVertex(vc, pose, x, y0, z1, c, alpha);
            addVertex(vc, pose, x, y0, z1, c, alpha);
            addVertex(vc, pose, x, y1, z1, c, alpha);
            addVertex(vc, pose, x, y1, z0, c, alpha);
            addVertex(vc, pose, x, y0, z0, c, alpha);
        } else {
            float z = z0;
            addVertex(vc, pose, x0, y0, z, c, alpha);
            addVertex(vc, pose, x0, y1, z, c, alpha);
            addVertex(vc, pose, x1, y1, z, c, alpha);
            addVertex(vc, pose, x1, y0, z, c, alpha);
            addVertex(vc, pose, x1, y0, z, c, alpha);
            addVertex(vc, pose, x1, y1, z, c, alpha);
            addVertex(vc, pose, x0, y1, z, c, alpha);
            addVertex(vc, pose, x0, y0, z, c, alpha);
        }
    }

    private static void frontBox(VertexConsumer vc, Matrix4f pose, Direction facing,
                                 float u0, float u1, float y0, float y1,
                                 float dIn, float dOut, int[] c) {
        float[] a0y0i = frontPoint(facing, u0, y0, dIn);
        float[] a0y1i = frontPoint(facing, u0, y1, dIn);
        float[] a1y0i = frontPoint(facing, u1, y0, dIn);
        float[] a1y1i = frontPoint(facing, u1, y1, dIn);
        float[] a0y0o = frontPoint(facing, u0, y0, dOut);
        float[] a0y1o = frontPoint(facing, u0, y1, dOut);
        float[] a1y0o = frontPoint(facing, u1, y0, dOut);
        float[] a1y1o = frontPoint(facing, u1, y1, dOut);

        panelQuad(vc, pose, a0y0o, a0y1o, a1y1o, a1y0o, c);
        panelQuad(vc, pose, a0y1i, a1y1i, a1y1o, a0y1o, c);
        panelQuad(vc, pose, a0y0o, a1y0o, a1y0i, a0y0i, c);
        panelQuad(vc, pose, a0y0i, a0y1i, a0y1o, a0y0o, c);
        panelQuad(vc, pose, a1y0o, a1y1o, a1y1i, a1y0i, c);
    }

    private static float[] frontPoint(Direction facing, float a, float y, float depth) {
        return switch (facing) {
            case SOUTH -> new float[]{1.0F - a, y, FRONT_MAX + depth};
            case EAST -> new float[]{FRONT_MAX + depth, y, a};
            case WEST -> new float[]{FRONT_MIN - depth, y, 1.0F - a};
            default -> new float[]{a, y, FRONT_MIN - depth};
        };
    }

    private static void panelQuad(VertexConsumer vc, Matrix4f pose,
                                  float[] p0, float[] p1, float[] p2, float[] p3, int[] c) {
        int alpha = c.length > 3 ? c[3] : 255;
        addVertex(vc, pose, p0[0], p0[1], p0[2], c, alpha);
        addVertex(vc, pose, p1[0], p1[1], p1[2], c, alpha);
        addVertex(vc, pose, p2[0], p2[1], p2[2], c, alpha);
        addVertex(vc, pose, p3[0], p3[1], p3[2], c, alpha);
        addVertex(vc, pose, p3[0], p3[1], p3[2], c, alpha);
        addVertex(vc, pose, p2[0], p2[1], p2[2], c, alpha);
        addVertex(vc, pose, p1[0], p1[1], p1[2], c, alpha);
        addVertex(vc, pose, p0[0], p0[1], p0[2], c, alpha);
    }

    private static void addVertex(VertexConsumer vc, Matrix4f pose, float x, float y, float z,
                                  int[] c, int alpha) {
        vc.addVertex(pose, x, y, z)
            .setColor(c[0], c[1], c[2], alpha)
            .setUv(0.5F, 0.5F)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(0xF000F0)
            .setNormal(0.0F, 0.0F, -1.0F);
    }

    private static int[] segmentColor(int index) {
        if (index >= SEGMENTS - 2)
            return new int[]{0xFF, 0x6B, 0x5E};
        if (index >= SEGMENTS - 5)
            return new int[]{0xFF, 0xE0, 0x66};
        return new int[]{0x66, 0xFF, 0x99};
    }

    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlocks.BROADCAST_HOST_BE.get(), BroadcastHostBlockEntityRenderer::new);
    }
}
