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
 * 广播主机正面的小电平表：只要有音箱在播放（ACTIVE 状态），
 * 就在正面小面板上显示 5 段模拟电平（0~100）。面板位置与模型里的
 * [10.2, 2, 0.2] ~ [13.8, 4, 0.5] 凹槽一致。
 */
@OnlyIn(Dist.CLIENT)
public class BroadcastHostBlockEntityRenderer implements BlockEntityRenderer<BroadcastHostBlockEntity> {

    private static final int BARS = 5;
    private static final float METER_X0 = 10.42F / 16.0F;
    private static final float METER_X1 = 13.58F / 16.0F;
    private static final float METER_Y0 = 2.12F / 16.0F;
    private static final float METER_MAX_HEIGHT = 1.72F / 16.0F;
    private static final float METER_Z = 0.16F / 16.0F;

    private static final int[][] BAR_COLORS = {
        {0x3F, 0xBF, 0x6F},
        {0x3F, 0xBF, 0x6F},
        {0x3F, 0xBF, 0x6F},
        {0xE0, 0xC0, 0x40},
        {0xE0, 0x50, 0x50}
    };

    public BroadcastHostBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(BroadcastHostBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int light, int overlay) {
        var state = be.getBlockState();
        if (!state.hasProperty(BroadcastHostBlock.ACTIVE) || !state.getValue(BroadcastHostBlock.ACTIVE))
            return;

        float level = simulateLevel();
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
        float slot = (METER_X1 - METER_X0) / BARS;
        float height = METER_MAX_HEIGHT * level;
        for (int i = 0; i < BARS; i++) {
            float x0 = METER_X0 + slot * i + 0.012F;
            float x1 = METER_X0 + slot * (i + 1) - 0.012F;
            bar(vc, pose, x0, x1, METER_Y0, METER_Y0 + height, BAR_COLORS[i]);
        }

        poseStack.popPose();
    }

    private static void bar(VertexConsumer vc, Matrix4f pose, float x0, float x1, float y0, float y1, int[] c) {
        vc.addVertex(pose, x0, y0, METER_Z).setColor(c[0], c[1], c[2], 230);
        vc.addVertex(pose, x0, y1, METER_Z).setColor(c[0], c[1], c[2], 230);
        vc.addVertex(pose, x1, y1, METER_Z).setColor(c[0], c[1], c[2], 230);
        vc.addVertex(pose, x1, y0, METER_Z).setColor(c[0], c[1], c[2], 230);
    }

    /** 多段正弦模拟电平，0~1，和调音台保持一致的表头手感。 */
    private static float simulateLevel() {
        double t = (System.currentTimeMillis() % 60_000L) / 1000.0;
        double wave = 0.58
            + 0.22 * Math.sin(t * 3.1)
            + 0.12 * Math.sin(t * 7.7 + 1.3)
            + 0.06 * Math.sin(t * 17.3 + 0.6);
        return (float) Math.max(0.08, Math.min(1.0, wave));
    }

    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlocks.BROADCAST_HOST_BE.get(), BroadcastHostBlockEntityRenderer::new);
    }
}
