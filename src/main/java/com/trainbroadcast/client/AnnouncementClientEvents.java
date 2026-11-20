package com.trainbroadcast.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.BlockPos;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Client-side hooks driving the announcement sequencer: advance the token queue
 * once per client tick, and drop any in-flight broadcast when leaving a world so
 * stale clips do not survive a disconnect.
 */
@OnlyIn(Dist.CLIENT)
public class AnnouncementClientEvents {

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        AnnouncementSequencer.tick();
    }

    @SubscribeEvent
    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        AnnouncementSequencer.stop();
    }

    @SubscribeEvent
    public void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            var hovered = BroadcastHostScreen.hoveredSpeaker;
            if (hovered != null && Minecraft.getInstance().level != null && hovered.dimension().equals(Minecraft.getInstance().level.dimension().location())) {
                PoseStack poseStack = event.getPoseStack();
                net.minecraft.world.phys.Vec3 cameraPos = event.getCamera().getPosition();
                VertexConsumer vertexConsumer = Minecraft.getInstance().renderBuffers().bufferSource().getBuffer(RenderType.lines());

                AABB aabb = new AABB(
                    hovered.minCorner().getX(), hovered.minCorner().getY(), hovered.minCorner().getZ(),
                    hovered.maxCorner().getX() + 1, hovered.maxCorner().getY() + 1, hovered.maxCorner().getZ() + 1
                ).move(-cameraPos.x, -cameraPos.y, -cameraPos.z).inflate(0.02);

                LevelRenderer.renderLineBox(poseStack, vertexConsumer, aabb, 1.0F, 0.5F, 0.0F, 1.0F); // Orange outline
                Minecraft.getInstance().renderBuffers().bufferSource().endBatch(RenderType.lines());
            }
        }
    }
}
