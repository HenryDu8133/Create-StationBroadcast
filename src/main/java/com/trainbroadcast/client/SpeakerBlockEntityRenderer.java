package com.trainbroadcast.client;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.item.SpeakerItem;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * Draws the speaker's coverage box as a wireframe outline, visible while the
 * player holds a speaker item so the area can be seen and (re)configured.
 */
@OnlyIn(Dist.CLIENT)
public class SpeakerBlockEntityRenderer implements BlockEntityRenderer<SpeakerBlockEntity> {

    public SpeakerBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(SpeakerBlockEntity be, float partialTick, PoseStack poseStack, MultiBufferSource buffer,
                       int light, int overlay) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null)
            return;
        ItemStack main = mc.player.getMainHandItem();
        ItemStack off = mc.player.getOffhandItem();
        if (!(main.getItem() instanceof SpeakerItem) && !(off.getItem() instanceof SpeakerItem))
            return;

        BlockPos pos = be.getBlockPos();
        BlockPos min = be.getMinCorner();
        BlockPos max = be.getMaxCorner();

        AABB box = new AABB(
            min.getX() - pos.getX(), min.getY() - pos.getY(), min.getZ() - pos.getZ(),
            max.getX() - pos.getX() + 1.0, max.getY() - pos.getY() + 1.0, max.getZ() - pos.getZ() + 1.0);

        poseStack.pushPose();
        VertexConsumer vc = buffer.getBuffer(RenderType.lines());
        LevelRenderer.renderLineBox(poseStack, vc, box, 0.2F, 1.0F, 0.3F, 0.9F);
        poseStack.popPose();
    }

    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(ModBlocks.SPEAKER_BE.get(), SpeakerBlockEntityRenderer::new);
    }
}
