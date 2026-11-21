package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.List;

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
import net.minecraft.resources.ResourceLocation;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * 广播主机：正面显示屏 + 顶部共用大电平表 + 凸起指示灯。
 *
 * <p>模型正面并不在方块中心：朝北/朝西时面板在 0.5/16 处，朝南/朝东时
 * 模型旋转 180° 后落在 15.5/16 处，所以所有面板坐标必须按朝向分别取。
 *
 * <p>发光效果用 {@code entityTranslucentEmissive} 在每颗灯珠外围叠一圈
 * 半透明同色光晕（核心用不透明色块），看起来有“亮起来”的感觉。
 */
@OnlyIn(Dist.CLIENT)
public class BroadcastHostBlockEntityRenderer implements BlockEntityRenderer<BroadcastHostBlockEntity> {

    private static final ResourceLocation PANEL_TEXTURE =
        ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "textures/block/panel_white.png");

    /** 正面向外的表面坐标（0~1 的方块局部坐标）。 */
    private static final float FRONT_MIN = 0.5F / 16.0F;
    private static final float FRONT_MAX = 15.5F / 16.0F;

    /** 正面显示屏（深色底）范围。 */
    private static final float PANEL_U0 = 2.2F / 16.0F;
    private static final float PANEL_U1 = 10.4F / 16.0F;
    private static final float PANEL_Y0 = 1.1F / 16.0F;
    private static final float PANEL_Y1 = 5.0F / 16.0F;

    /** 屏幕文字：字号是原来的一半，可放 4 行。 */
    private static final float TEXT_U0 = 2.45F / 16.0F;
    private static final float TEXT_U1 = 10.15F / 16.0F;
    private static final float TEXT_Y = 4.75F / 16.0F;
    private static final float TEXT_SCALE = 1.0F / 192.0F;
    private static final float TEXT_LINE_PITCH = 9.0F;

    /** 凸起指示灯（屏幕左上角）。 */
    private static final float LAMP_U0 = 1.3F / 16.0F;
    private static final float LAMP_U1 = 1.95F / 16.0F;
    private static final float LAMP_Y0 = 4.9F / 16.0F;
    private static final float LAMP_Y1 = 5.55F / 16.0F;

    /** 右侧双列 LED 电平柱。 */
    private static final int SEGMENTS = 12;
    private static final float SEG_HEIGHT = 0.16F / 16.0F;
    private static final float SEG_PITCH = 0.20F / 16.0F;
    private static final float METER_Y0 = 2.1F / 16.0F;
    private static final float[][] COLUMNS = {
        {10.7F / 16.0F, 11.5F / 16.0F},
        {12.5F / 16.0F, 13.3F / 16.0F}
    };

    /** 顶部共用电平表（横贯整机的一条长表）。 */
    private static final int TOP_SEGMENTS = 32;
    private static final float TOP_METER_X0 = 1.6F / 16.0F;
    private static final float TOP_METER_X1 = 14.4F / 16.0F;
    private static final float TOP_METER_Z0 = 1.7F / 16.0F;
    private static final float TOP_METER_Z1 = 3.9F / 16.0F;
    private static final float TOP_METER_Y = 6.56F / 16.0F;

    private static final int TEXT_MAIN = 0xFFE7B0;
    private static final int TEXT_LIVE = 0x7CF08C;
    private static final int TEXT_IDLE = 0x8A939E;
    private static final int TEXT_TIME = 0x9FD8FF;
    private static final int TEXT_DIM = 0x9AA6B2;

    public BroadcastHostBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(BroadcastHostBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int light, int overlay) {
        var state = be.getBlockState();
        if (!state.hasProperty(BroadcastHostBlock.FACING))
            return;
        boolean active = state.hasProperty(BroadcastHostBlock.ACTIVE)
            && state.getValue(BroadcastHostBlock.ACTIVE);
        boolean lit = active || AnnouncementSequencer.isPlaying();

        float master = Math.max(0.0F, Math.min(2.0F, be.getMasterVolume()));
        float level = lit ? Math.min(1.0F, simulateLevel() * Math.max(0.05F, master)) : 0.0F;
        Direction facing = state.getValue(BroadcastHostBlock.FACING);

        // 注意：同一个 BufferSource 上切换 RenderType 会结束上一批，
        // 所以实体层全部画完后再取发光层，否则会抛 "Not building!"。
        VertexConsumer vc = buffer.getBuffer(RenderType.entitySolid(PANEL_TEXTURE));
        Matrix4f pose = poseStack.last().pose();

        // 正面深色显示屏
        faceQuad(vc, pose, facing, PANEL_U0, PANEL_U1, PANEL_Y0, PANEL_Y1, 0.0010F,
            new int[]{0x08, 0x0A, 0x0E, 255});
        // 屏内顶部高光，让屏幕有“亮着”的感觉
        faceQuad(vc, pose, facing, PANEL_U0, PANEL_U1, PANEL_Y1 - 0.06F / 16.0F, PANEL_Y1,
            0.0016F, new int[]{0x1B, 0x26, 0x30, 255});

        // 凸起指示灯：深色底座 + 发光灯芯 + 光晕
        int[] lampColor = lit
            ? new int[]{0x46, 0xF0, 0x76}
            : new int[]{0x55, 0x22, 0x22};
        frontBox(vc, pose, facing, LAMP_U0, LAMP_U1, LAMP_Y0, LAMP_Y1, 0.0010F, 0.0090F,
            new int[]{0x18, 0x1B, 0x20, 255});
        frontBox(vc, pose, facing, LAMP_U0 + 0.12F / 16.0F, LAMP_U1 - 0.12F / 16.0F,
            LAMP_Y0 + 0.12F / 16.0F, LAMP_Y1 - 0.12F / 16.0F, 0.0090F, 0.0190F, lampColor);

        // 右侧双列 LED 电平柱（灯芯）
        int litSeg = litSegments(level);
        for (float[] column : COLUMNS) {
            for (int i = 0; i < SEGMENTS; i++) {
                float y0 = METER_Y0 + i * SEG_PITCH;
                faceQuad(vc, pose, facing, column[0], column[1], y0, y0 + SEG_HEIGHT, 0.0035F,
                    i < litSeg ? segmentColor(i) : new int[]{0x24, 0x29, 0x31, 255});
            }
        }

        // 顶部共用大电平表（灯芯）
        float segWidth = (TOP_METER_X1 - TOP_METER_X0) / TOP_SEGMENTS;
        int topLit = Math.round(level * TOP_SEGMENTS);
        for (int i = 0; i < TOP_SEGMENTS; i++) {
            float x0 = TOP_METER_X0 + i * segWidth;
            float x1 = x0 + segWidth * 0.72F;
            topQuad(vc, pose, x0, x1, TOP_METER_Z0, TOP_METER_Z1, TOP_METER_Y,
                i < topLit ? topColor(i) : new int[]{0x24, 0x29, 0x31, 255});
        }

        // 发光层：实体层画完后才取这个 RenderType
        VertexConsumer glow = buffer.getBuffer(RenderType.entityTranslucentEmissive(PANEL_TEXTURE));

        if (lit)
            faceGlow(glow, pose, facing, LAMP_U0 + 0.02F / 16.0F, LAMP_U1 - 0.02F / 16.0F,
                LAMP_Y0 + 0.02F / 16.0F, LAMP_Y1 - 0.02F / 16.0F, 0.0175F, lampColor);

        for (float[] column : COLUMNS) {
            for (int i = 0; i < litSeg && i < SEGMENTS; i++) {
                float y0 = METER_Y0 + i * SEG_PITCH;
                faceGlow(glow, pose, facing, column[0] - 0.10F / 16.0F, column[1] + 0.10F / 16.0F,
                    y0 - 0.05F / 16.0F, y0 + SEG_HEIGHT + 0.05F / 16.0F, 0.0030F, segmentColor(i));
            }
        }

        for (int i = 0; i < topLit; i++) {
            float x0 = TOP_METER_X0 + i * segWidth;
            topGlow(glow, pose, x0 - 0.04F / 16.0F, x0 + segWidth * 0.80F,
                TOP_METER_Z0 - 0.10F / 16.0F, TOP_METER_Z1 + 0.06F / 16.0F, topColor(i));
        }

        drawPanelText(be, poseStack, buffer, facing, lit);
    }

    /** 屏幕文字：站点名 / 状态 / 时间 / 正在播放的内容。 */
    private static void drawPanelText(BroadcastHostBlockEntity be, PoseStack poseStack,
                                      MultiBufferSource buffer, Direction facing, boolean lit) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.font == null)
            return;

        String site = be.getChineseName();
        if (site == null || site.isBlank())
            site = be.getStationId();
        if (site == null || site.isBlank())
            site = "未绑定";

        String token = lit ? AnnouncementSequencer.getCurrentToken() : "";
        if (token == null || token.isBlank())
            token = "—";

        List<String> lines = new ArrayList<>(4);
        List<Integer> colors = new ArrayList<>(4);
        lines.add(site);
        colors.add(TEXT_MAIN);
        lines.add(lit ? "播放中" : "待机");
        colors.add(lit ? TEXT_LIVE : TEXT_IDLE);
        lines.add(timeText(be));
        colors.add(TEXT_TIME);
        lines.add("> " + token);
        colors.add(TEXT_DIM);

        poseStack.pushPose();
        float offset = 0.0018F;
        switch (facing) {
            case SOUTH -> poseStack.translate(TEXT_U0, TEXT_Y, FRONT_MAX + offset);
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

        Font font = mc.font;
        for (int i = 0; i < lines.size(); i++) {
            font.drawInBatch(lines.get(i), 0.0F, i * TEXT_LINE_PITCH, colors.get(i), false,
                poseStack.last().pose(), buffer, Font.DisplayMode.NORMAL, 0, 0xF000F0);
        }
        poseStack.popPose();
    }

    /** 游戏内时间 HH:mm（0 tick = 06:00）。 */
    private static String timeText(BroadcastHostBlockEntity be) {
        var level = be.getLevel();
        if (level == null)
            return "--:--";
        long dayTime = Math.floorMod(level.getDayTime(), 24_000L);
        int totalMinutes = (int) (dayTime * 24L * 60L / 24_000L);
        int hours = (totalMinutes / 60 + 6) % 24;
        int minutes = totalMinutes % 60;
        return String.format("%02d:%02d", hours, minutes);
    }

    private static int litSegments(float level) {
        return Math.max(0, Math.min(SEGMENTS, Math.round(level * SEGMENTS)));
    }

    /**
     * 在方块正面上绘制一个矩形。
     *
     * @param u0/u1  沿正面的横向范围（0~1，左到右）
     * @param y0/y1  垂直范围（0~1，方块底部到顶部）
     * @param offset 从正面表面再向外偏移的距离（越大越靠外，用来分层）
     */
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

    /** 半透明发光光晕（比灯珠本身略大，形成亮边）。 */
    private static void faceGlow(VertexConsumer glow, Matrix4f pose, Direction facing,
                                 float u0, float u1, float y0, float y1, float offset, int[] c) {
        faceQuad(glow, pose, facing, u0, u1, y0, y1, offset, c, 115);
    }

    /** 正面凸起的小方块（指示灯用）：外侧正面 + 四个侧面。 */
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

        panelQuad(vc, pose, a0y0o, a0y1o, a1y1o, a1y0o, c);   // 正面
        panelQuad(vc, pose, a0y1i, a1y1i, a1y1o, a0y1o, c);   // 顶面
        panelQuad(vc, pose, a0y0o, a1y0o, a1y0i, a0y0i, c);   // 底面
        panelQuad(vc, pose, a0y0i, a0y1i, a0y1o, a0y0o, c);   // 左侧
        panelQuad(vc, pose, a1y0o, a1y1o, a1y1i, a1y0i, c);   // 右侧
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

    /** 顶部平面上的矩形（法线朝上）。 */
    private static void topQuad(VertexConsumer vc, Matrix4f pose,
                                float x0, float x1, float z0, float z1, float y, int[] c) {
        int alpha = c.length > 3 ? c[3] : 255;
        addVertexUp(vc, pose, x0, y, z0, c, alpha);
        addVertexUp(vc, pose, x0, y, z1, c, alpha);
        addVertexUp(vc, pose, x1, y, z1, c, alpha);
        addVertexUp(vc, pose, x1, y, z0, c, alpha);
        addVertexUp(vc, pose, x1, y, z0, c, alpha);
        addVertexUp(vc, pose, x1, y, z1, c, alpha);
        addVertexUp(vc, pose, x0, y, z1, c, alpha);
        addVertexUp(vc, pose, x0, y, z0, c, alpha);
    }

    private static void topGlow(VertexConsumer glow, Matrix4f pose,
                                float x0, float x1, float z0, float z1, int[] c) {
        topQuad(glow, pose, x0, x1, z0, z1, TOP_METER_Y - 0.0002F, c);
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

    private static void addVertexUp(VertexConsumer vc, Matrix4f pose, float x, float y, float z,
                                    int[] c, int alpha) {
        vc.addVertex(pose, x, y, z)
            .setColor(c[0], c[1], c[2], alpha)
            .setUv(0.5F, 0.5F)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(0xF000F0)
            .setNormal(0.0F, 1.0F, 0.0F);
    }

    /** 正面电平柱配色（更亮的荧光色）。 */
    private static int[] segmentColor(int index) {
        if (index >= SEGMENTS - 2)
            return new int[]{0xFF, 0x45, 0x3A};
        if (index >= SEGMENTS - 5)
            return new int[]{0xFF, 0xD1, 0x3A};
        return new int[]{0x2F, 0xF0, 0x5F};
    }

    /** 顶部共用大电平表配色。 */
    private static int[] topColor(int index) {
        if (index >= TOP_SEGMENTS - 3)
            return new int[]{0xFF, 0x45, 0x3A};
        if (index >= TOP_SEGMENTS - 8)
            return new int[]{0xFF, 0xD1, 0x3A};
        return new int[]{0x2F, 0xF0, 0x5F};
    }

    /** 多段正弦模拟电平，0~1。 */
    private static float simulateLevel() {
        double t = (System.currentTimeMillis() % 60_000L) / 1000.0;
        double wave = 0.58
            + 0.22 * Math.sin(t * 3.1)
            + 0.12 * Math.sin(t * 7.7 + 1.3)
            + 0.06 * Math.sin(t * 17.3 + 0.6);
        return (float) Math.max(0.06, Math.min(1.0, wave));
    }

    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlocks.BROADCAST_HOST_BE.get(), BroadcastHostBlockEntityRenderer::new);
    }
}
