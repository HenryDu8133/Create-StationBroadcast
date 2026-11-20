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
 * 广播主机顶部那块平躺 VU 表的动态覆盖层。
 * 播放播报时按模拟电平点亮 5 段（绿/绿/绿/黄/红），最大 100。
 */
@OnlyIn(Dist.CLIENT)
public class BroadcastHostBlockEntityRenderer implements BlockEntityRenderer<BroadcastHostBlockEntity> {

    private static final int BARS = 5;
    /** 模型里电平面板的范围（单位：格）。 */
    private static final float PANEL_X0 = 1.5F / 16.0F;
    private static final float PANEL_X1 = 14.5F / 16.0F;
    private static final float PANEL_Z0 = 12.7F / 16.0F;
    private static final float PANEL_Z1 = 14.3F / 16.0F;
    private static final float PANEL_Y = 6.535F / 16.0F;

    private static final int[][] BAR_COLORS = {
        {0x3F, 0xBF, 0x6F, 0xD0},
        {0x3F, 0xBF, 0x6F, 0xD0},
        {0x3F, 0xBF, 0x6F, 0xD0},
        {0xE0, 0xC0, 0x40, 0xD0},
        {0xE0, 0x50, 0x50, 0xD0}
    };

    public BroadcastHostBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(BroadcastHostBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int light, int overlay) {
        if (!AnnouncementSequencer.isPlaying())
            return;

        float level = simulateLevel();
        int lit = Math.round(level * BARS);
        if (lit <= 0)
            return;

        Direction facing = be.getBlockState().getValue(BroadcastHostBlock.FACING);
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
        float slot = (PANEL_X1 - PANEL_X0) / BARS;
        for (int i = 0; i < Math.min(lit, BARS); i++) {
            int[] c = BAR_COLORS[i];
            quad(vc, pose, PANEL_X0 + slot * i + 0.015F, PANEL_X0 + slot * (i + 1) - 0.015F, c);
        }

        poseStack.popPose();
    }

    private static void quad(VertexConsumer vc, Matrix4f pose, float x0, float x1, int[] c) {
        vc.addVertex(pose, x0, PANEL_Y, PANEL_Z0).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x0, PANEL_Y, PANEL_Z1).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x1, PANEL_Y, PANEL_Z1).setColor(c[0], c[1], c[2], c[3]);
        vc.addVertex(pose, x1, PANEL_Y, PANEL_Z0).setColor(c[0], c[1], c[2], c[3]);
    }

    /** 和调音台一致的多段正弦模拟，0~1。 */
    private static float simulateLevel() {
        double t = (System.currentTimeMillis() % 60_000L) / 1000.0;
        double wave = 0.62
            + 0.22 * Math.sin(t * 3.1)
            + 0.10 * Math.sin(t * 7.7 + 1.3)
            + 0.06 * Math.sin(t * 17.3 + 0.6);
        return (float) Math.max(0.0, Math.min(1.0, wave));
    }

    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlocks.BROADCAST_HOST_BE.get(), BroadcastHostBlockEntityRenderer::new);
    }
}
