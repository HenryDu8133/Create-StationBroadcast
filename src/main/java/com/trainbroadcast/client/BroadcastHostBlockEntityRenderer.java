package com.trainbroadcast.client;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.block.BroadcastHostBlock;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import org.joml.Matrix4f;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * 广播主机正面的竖向多段 LED 电平柱。
 * 只要任意音箱正在播放（方块状态 ACTIVE），两列 LED 就按模拟电平从下往上点亮，
 * 绿 -> 黄 -> 红，最大 100。
 */
@OnlyIn(Dist.CLIENT)
public class BroadcastHostBlockEntityRenderer implements BlockEntityRenderer<BroadcastHostBlockEntity> {

    private static final int SEGMENTS = 12;
    private static final float SEG_HEIGHT = 0.16F / 16.0F;
    private static final float SEG_PITCH = 0.20F / 16.0F;
    private static final float METER_Y0 = 2.1F / 16.0F;
    /** 贴面绘制：略前于正面面板（z=0.5），只绘制 LED 本身，不铺底板，避免遮挡模型细节。 */
    private static final float METER_Z = 0.45F;
    /** 两列 LED 的横向范围（左、右）。 */
    private static final float[][] COLUMNS = {
        {10.7F / 16.0F, 11.5F / 16.0F},
        {12.5F / 16.0F, 13.3F / 16.0F}
    };

    // 正面左侧：一条细电平条 + 右侧小块动态屏 + 指示灯
    private static final float PANEL_X0 = 4.55F / 16.0F;
    private static final float PANEL_X1 = 9.45F / 16.0F;
    private static final float PANEL_Y0 = 1.55F / 16.0F;
    private static final float PANEL_Y1 = 4.45F / 16.0F;
    private static final float BAR_X0 = 4.75F / 16.0F;
    private static final float BAR_X1 = 5.05F / 16.0F;
    private static final float BAR_Y0 = 1.7F / 16.0F;
    private static final float BAR_Y1 = 4.3F / 16.0F;
    private static final float SCR_X0 = 5.3F / 16.0F;
    private static final float SCR_X1 = 9.3F / 16.0F;
    private static final float SCR_Y0 = 1.7F / 16.0F;
    private static final float SCR_Y1 = 4.3F / 16.0F;
    private static final float LAMP_X0 = 9.6F / 16.0F;
    private static final float LAMP_X1 = 9.9F / 16.0F;
    private static final float LAMP_Y0 = 4.5F / 16.0F;
    private static final float LAMP_Y1 = 4.8F / 16.0F;

    public BroadcastHostBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(BroadcastHostBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int light, int overlay) {
        var state = be.getBlockState();
        boolean active = state.hasProperty(BroadcastHostBlock.ACTIVE)
            && state.getValue(BroadcastHostBlock.ACTIVE);
        // 客户端正在播放广播时也点亮，避免方块状态同步延迟
        boolean lit = active || AnnouncementSequencer.isPlaying();

        int litSegments = lit ? Math.max(1, Math.round(simulateLevel() * SEGMENTS)) : 0;
        Direction facing = state.getValue(BroadcastHostBlock.FACING);
        float yRot = switch (facing) {
            case EAST -> 90.0F;
            case SOUTH -> 180.0F;
            case WEST -> 270.0F;
            default -> 0.0F;
        };

        poseStack.pushPose();
        poseStack.translate(0.5F, 0.0F, 0.5F);
        poseStack.mulPose(Axis.YP.rotationDegrees(-yRot));
        poseStack.translate(-0.5F, 0.0F, -0.5F);

        VertexConsumer vc = buffer.getBuffer(RenderType.debugQuads());
        Matrix4f pose = poseStack.last().pose();

        // ---- 正面左侧：细电平条 + 动态小屏 + 指示灯 --------------------
        float master = Math.max(0.0F, Math.min(2.0F, be.getMasterVolume()));
        float level = lit ? Math.min(1.0F, simulateLevel() * Math.max(0.05F, master)) : 0.0F;
        double time = (System.currentTimeMillis() % 60_000L) / 1000.0;

        // 面板底
        quadZ(vc, pose, PANEL_X0, PANEL_X1, PANEL_Y0, PANEL_Y1, 0.454F,
            new int[]{0x08, 0x0A, 0x0E, 240});

        // 一条细电平条（根据总输出变化）
        int thinSegments = 16;
        float thinHeight = (BAR_Y1 - BAR_Y0) / thinSegments;
        int thinLit = Math.round(level * thinSegments);
        for (int i = 0; i < thinSegments; i++) {
            float y0 = BAR_Y0 + i * thinHeight;
            int[] color = i < thinLit
                ? thinColor(i, thinSegments)
                : new int[]{0x1A, 0x1D, 0x22, 200};
            quadZ(vc, pose, BAR_X0, BAR_X1, y0, y0 + thinHeight * 0.78F, 0.450F, color);
        }

        // 小屏：动态频谱
        quadZ(vc, pose, SCR_X0, SCR_X1, SCR_Y0, SCR_Y1, 0.452F,
            new int[]{0x05, 0x12, 0x16, 255});
        int bars = 4;
        float gap = 0.45F / 16.0F;
        float barWidth = (SCR_X1 - SCR_X0 - gap * (bars + 1)) / bars;
        for (int b = 0; b < bars; b++) {
            double wave = 0.42
                + 0.30 * Math.sin(time * (2.4 + b * 0.6) + b * 1.7)
                + 0.16 * Math.sin(time * (7.1 + b * 0.9) + b * 0.9);
            float height = (SCR_Y1 - SCR_Y0) * (float) Math.max(0.02, Math.min(1.0, wave * level));
            float x0 = SCR_X0 + gap + b * (barWidth + gap);
            quadZ(vc, pose, x0, x0 + barWidth, SCR_Y0, SCR_Y0 + height, 0.449F,
                new int[]{0x2E, 0xC8, 0xC8, 235});
        }

        // 播放指示灯
        int[] lamp = lit
            ? new int[]{0x50, 0xE8, 0x80, 255}
            : new int[]{0x3A, 0x18, 0x18, 220};
        quadZ(vc, pose, LAMP_X0, LAMP_X1, LAMP_Y0, LAMP_Y1, 0.448F, lamp);

        // ---- 右侧双列 LED 电平柱 ----------------------------------------
        // 面板外框：让电平表在方块正面一眼可见
        drawFrame(vc, pose, COLUMNS[0][0] - 0.02F, COLUMNS[1][1] + 0.02F,
            METER_Y0 - 0.01F, METER_Y0 + SEGMENTS * SEG_PITCH + 0.01F, METER_Z + 0.002F,
            new int[]{0x55, 0x5B, 0x66, 200});
        // 只画 LED 段：未点亮的段用暗色，点亮段按电平变色。
        for (float[] column : COLUMNS) {
            for (int i = 0; i < SEGMENTS; i++) {
                int[] color = i < litSegments ? segmentColor(i) : new int[]{0x2E, 0x32, 0x3A, 220};
                float y0 = METER_Y0 + i * SEG_PITCH;
                quad(vc, pose, column[0], column[1], y0, y0 + SEG_HEIGHT, color);
            }
        }

        poseStack.popPose();
    }

    private static int[] segmentColor(int index) {
        if (index >= SEGMENTS - 2)
            return new int[]{0xE0, 0x50, 0x50, 235};
        if (index >= SEGMENTS - 5)
            return new int[]{0xE0, 0xC0, 0x40, 235};
        return new int[]{0x3F, 0xBF, 0x6F, 235};
    }

    /** 正面细电平条的配色（绿 → 黄 → 红）。 */
    private static int[] thinColor(int index, int segments) {
        if (index >= segments - 2)
            return new int[]{0xE0, 0x50, 0x50, 235};
        if (index >= segments - 5)
            return new int[]{0xE0, 0xC0, 0x40, 235};
        return new int[]{0x3F, 0xBF, 0x6F, 235};
    }

    private static void quad(VertexConsumer vc, Matrix4f pose, float x0, float x1,
                             float y0, float y1, int[] c) {
        quadZ(vc, pose, x0, x1, y0, y1, METER_Z, c);
    }

    /** 画一个 1 像素宽的矩形外框。 */
    private static void drawFrame(VertexConsumer vc, Matrix4f pose, float x0, float x1,
                                  float y0, float y1, float z, int[] c) {
        float t = 0.01F;
        quadZ(vc, pose, x0, x1, y1 - t, y1, z, c);
        quadZ(vc, pose, x0, x1, y0, y0 + t, z, c);
        quadZ(vc, pose, x0, x0 + t, y0, y1, z, c);
        quadZ(vc, pose, x1 - t, x1, y0, y1, z, c);
    }

    private static void quadZ(VertexConsumer vc, Matrix4f pose, float x0, float x1,
                              float y0, float y1, float z, int[] c) {
        // 正反两面都写一遍，避免因背面剔除导致在部分视角/光影下完全看不到
        vc.addVertex(pose, x0, y0, z).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x0, y1, z).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x1, y1, z).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x1, y0, z).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x1, y0, z).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x1, y1, z).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x0, y1, z).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x0, y0, z).setColor(c[0], c[1], c[2], c[3]);
    }

    /** 多段正弦模拟电平，0~1，和调音台保持一致的表头手感。 */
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
