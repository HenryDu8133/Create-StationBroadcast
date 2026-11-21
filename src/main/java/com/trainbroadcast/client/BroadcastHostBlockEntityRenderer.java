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
 * 广播主机正面屏幕 + 顶部调音台电平。
 *
 * <p>正面的深色屏 / 文字 / 指示灯用自带白色贴图 + 实体渲染类型绘制，
 * 不依赖 {@code debugQuads}，因此在光影/着色器环境下也能正常显示；
 * 四个朝向都按世界坐标直接计算，不会出现“背面朝外看不见”的问题。
 *
 * <p>模型正面并不在方块中心：朝北/朝西时面板在 0.5/16 处，朝南/朝东时
 * 模型旋转 180° 后落在 15.5/16 处，所以面板坐标必须按朝向分别取。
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

    /** 屏幕文字区域（左/右锚点由朝向决定）。 */
    private static final float TEXT_U0 = 2.45F / 16.0F;
    private static final float TEXT_U1 = 10.15F / 16.0F;
    private static final float TEXT_Y = 4.8F / 16.0F;
    /** 每个字体像素对应的方块尺寸。 */
    private static final float TEXT_SCALE = 1.0F / 96.0F;

    /** 播放指示灯。 */
    private static final float LAMP_U0 = 9.55F / 16.0F;
    private static final float LAMP_U1 = 9.95F / 16.0F;
    private static final float LAMP_Y0 = 4.45F / 16.0F;
    private static final float LAMP_Y1 = 4.85F / 16.0F;

    /** 右侧双列 LED 电平柱。 */
    private static final int SEGMENTS = 12;
    private static final float SEG_HEIGHT = 0.16F / 16.0F;
    private static final float SEG_PITCH = 0.20F / 16.0F;
    private static final float METER_Y0 = 2.1F / 16.0F;
    private static final float[][] COLUMNS = {
        {10.7F / 16.0F, 11.5F / 16.0F},
        {12.5F / 16.0F, 13.3F / 16.0F}
    };

    /** 顶部调音台：4 条通道（3 个分路 + 1 个总输出）的 LED 电平条。 */
    private static final float[][] TOP_CHANNELS = {
        {2.75F / 16.0F, 3.25F / 16.0F},
        {5.75F / 16.0F, 6.25F / 16.0F},
        {8.75F / 16.0F, 9.25F / 16.0F},
        {12.625F / 16.0F, 13.375F / 16.0F}
    };
    private static final float TOP_Y = 6.52F / 16.0F;
    private static final float TOP_Z0 = 5.55F / 16.0F;
    private static final float TOP_Z1 = 6.95F / 16.0F;
    private static final int TOP_SEGMENTS = 8;

    private static final int TEXT_MAIN = 0xFFE7B0;
    private static final int TEXT_LIVE = 0x7CF08C;
    private static final int TEXT_IDLE = 0x8A939E;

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
        double time = (System.currentTimeMillis() % 60_000L) / 1000.0;
        Direction facing = state.getValue(BroadcastHostBlock.FACING);

        VertexConsumer vc = buffer.getBuffer(RenderType.entitySolid(PANEL_TEXTURE));
        Matrix4f pose = poseStack.last().pose();

        // 正面深色显示屏
        faceQuad(vc, pose, facing, PANEL_U0, PANEL_U1, PANEL_Y0, PANEL_Y1, 0.0010F,
            new int[]{0x08, 0x0A, 0x0E, 240});
        // 屏内顶部高光条，让屏幕有“亮着”的感觉
        faceQuad(vc, pose, facing, PANEL_U0, PANEL_U1, PANEL_Y1 - 0.06F / 16.0F, PANEL_Y1,
            0.0016F, new int[]{0x1B, 0x26, 0x30, 240});

        // 播放指示灯
        int[] lamp = lit
            ? new int[]{0x50, 0xE8, 0x80, 255}
            : new int[]{0x3A, 0x18, 0x18, 230};
        faceQuad(vc, pose, facing, LAMP_U0, LAMP_U1, LAMP_Y0, LAMP_Y1, 0.0045F, lamp);

        // 右侧双列 LED 电平柱
        for (float[] column : COLUMNS) {
            for (int i = 0; i < SEGMENTS; i++) {
                int[] color = i < litSegments(level)
                    ? segmentColor(i)
                    : new int[]{0x2E, 0x32, 0x3A, 225};
                float y0 = METER_Y0 + i * SEG_PITCH;
                faceQuad(vc, pose, facing, column[0], column[1], y0, y0 + SEG_HEIGHT, 0.0035F, color);
            }
        }

        // 顶部调音台：每条通道一组 LED 电平条（不播报时只显示暗格）
        for (int channel = 0; channel < TOP_CHANNELS.length; channel++) {
            float channelLevel = lit
                ? Math.max(0.0F, Math.min(1.0F, level * (0.72F + 0.28F
                    * (float) Math.sin(time * (2.1 + channel * 0.7) + channel * 1.9))))
                : 0.0F;
            int litSeg = Math.round(channelLevel * TOP_SEGMENTS);
            float[] column = TOP_CHANNELS[channel];
            for (int i = 0; i < TOP_SEGMENTS; i++) {
                float z0 = TOP_Z0 + i * ((TOP_Z1 - TOP_Z0) / TOP_SEGMENTS);
                float z1 = z0 + ((TOP_Z1 - TOP_Z0) / TOP_SEGMENTS) * 0.72F;
                int[] color = i < litSeg ? topColor(i) : new int[]{0x1E, 0x22, 0x28, 235};
                topQuad(vc, pose, column[0], column[1], z0, z1, color);
            }
        }

        // 屏上文字（站名 + 状态）
        drawPanelText(be, poseStack, buffer, facing, lit);
    }

    /** 在正面屏幕上绘制两行文字：站点名 / 播放状态。 */
    private static void drawPanelText(BroadcastHostBlockEntity be, PoseStack poseStack,
                                      MultiBufferSource buffer, Direction facing, boolean lit) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.font == null)
            return;
        List<String> lines = new ArrayList<>(2);
        String site = be.getChineseName();
        if (site == null || site.isBlank())
            site = be.getStationId();
        if (site == null || site.isBlank())
            site = "未绑定";
        lines.add(site);
        lines.add(lit ? "播放中" : "待机");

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
            String line = lines.get(i);
            int color = i == 0 ? TEXT_MAIN : (lit ? TEXT_LIVE : TEXT_IDLE);
            font.drawInBatch(line, 0.0F, i * 10.0F, color, false,
                poseStack.last().pose(), buffer, Font.DisplayMode.NORMAL, 0, 0xF000F0);
        }
        poseStack.popPose();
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
            addVertex(vc, pose, x, y0, z0, c);
            addVertex(vc, pose, x, y1, z0, c);
            addVertex(vc, pose, x, y1, z1, c);
            addVertex(vc, pose, x, y0, z1, c);
            // 反面
            addVertex(vc, pose, x, y0, z1, c);
            addVertex(vc, pose, x, y1, z1, c);
            addVertex(vc, pose, x, y1, z0, c);
            addVertex(vc, pose, x, y0, z0, c);
        } else {
            float z = z0;
            addVertex(vc, pose, x0, y0, z, c);
            addVertex(vc, pose, x0, y1, z, c);
            addVertex(vc, pose, x1, y1, z, c);
            addVertex(vc, pose, x1, y0, z, c);
            // 反面
            addVertex(vc, pose, x1, y0, z, c);
            addVertex(vc, pose, x1, y1, z, c);
            addVertex(vc, pose, x0, y1, z, c);
            addVertex(vc, pose, x0, y0, z, c);
        }
    }

    /** 顶部平面上的矩形（法线朝上）。 */
    private static void topQuad(VertexConsumer vc, Matrix4f pose,
                                float x0, float x1, float z0, float z1, int[] c) {
        float y = TOP_Y;
        addVertexUp(vc, pose, x0, y, z0, c);
        addVertexUp(vc, pose, x0, y, z1, c);
        addVertexUp(vc, pose, x1, y, z1, c);
        addVertexUp(vc, pose, x1, y, z0, c);
        // 反面（避免某些视角被背面剔除）
        addVertexUp(vc, pose, x1, y, z0, c);
        addVertexUp(vc, pose, x1, y, z1, c);
        addVertexUp(vc, pose, x0, y, z1, c);
        addVertexUp(vc, pose, x0, y, z0, c);
    }

    private static void addVertex(VertexConsumer vc, Matrix4f pose, float x, float y, float z, int[] c) {
        vc.addVertex(pose, x, y, z)
            .setColor(c[0], c[1], c[2], c[3])
            .setUv(0.5F, 0.5F)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(0xF000F0)
            .setNormal(0.0F, 0.0F, -1.0F);
    }

    private static void addVertexUp(VertexConsumer vc, Matrix4f pose, float x, float y, float z, int[] c) {
        vc.addVertex(pose, x, y, z)
            .setColor(c[0], c[1], c[2], c[3])
            .setUv(0.5F, 0.5F)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(0xF000F0)
            .setNormal(0.0F, 1.0F, 0.0F);
    }

    private static int[] segmentColor(int index) {
        if (index >= SEGMENTS - 2)
            return new int[]{0xE0, 0x50, 0x50, 235};
        if (index >= SEGMENTS - 5)
            return new int[]{0xE0, 0xC0, 0x40, 235};
        return new int[]{0x3F, 0xBF, 0x6F, 235};
    }

    /** 顶部通道电平条配色（绿 → 黄 → 红）。 */
    private static int[] topColor(int index) {
        if (index >= TOP_SEGMENTS - 1)
            return new int[]{0xE0, 0x50, 0x50, 235};
        if (index >= TOP_SEGMENTS - 3)
            return new int[]{0xE0, 0xC0, 0x40, 235};
        return new int[]{0x3F, 0xBF, 0x6F, 235};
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
