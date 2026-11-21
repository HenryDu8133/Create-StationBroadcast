package com.trainbroadcast.client;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.BroadcastHostBlock;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import org.joml.Matrix4f;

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
 * 广播主机正面的电平表 / 小屏 / 指示灯。
 *
 * <p>使用自带白色贴图 + 实体渲染类型绘制，不依赖 {@code debugQuads}，
 * 因此在光影/着色器环境下也能正常显示；四个朝向都按世界坐标直接计算，
 * 不会出现“背面朝外看不见”的问题。
 */
@OnlyIn(Dist.CLIENT)
public class BroadcastHostBlockEntityRenderer implements BlockEntityRenderer<BroadcastHostBlockEntity> {

    private static final ResourceLocation PANEL_TEXTURE =
        ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "textures/block/panel_white.png");

    private static final int SEGMENTS = 12;
    private static final float SEG_HEIGHT = 0.16F / 16.0F;
    private static final float SEG_PITCH = 0.20F / 16.0F;
    private static final float METER_Y0 = 2.1F / 16.0F;
    /** 两列 LED 的横向范围（左、右）。 */
    private static final float[][] COLUMNS = {
        {10.7F / 16.0F, 11.5F / 16.0F},
        {12.5F / 16.0F, 13.3F / 16.0F}
    };

    // 正面左侧：一条细电平条 + 右侧动态小屏 + 指示灯（u 为沿正面的横向比例）
    private static final float PANEL_U0 = 4.55F / 16.0F;
    private static final float PANEL_U1 = 9.45F / 16.0F;
    private static final float PANEL_Y0 = 1.55F / 16.0F;
    private static final float PANEL_Y1 = 4.45F / 16.0F;
    private static final float BAR_U0 = 4.75F / 16.0F;
    private static final float BAR_U1 = 5.05F / 16.0F;
    private static final float BAR_Y0 = 1.7F / 16.0F;
    private static final float BAR_Y1 = 4.3F / 16.0F;
    private static final float SCR_U0 = 5.3F / 16.0F;
    private static final float SCR_U1 = 9.3F / 16.0F;
    private static final float SCR_Y0 = 1.7F / 16.0F;
    private static final float SCR_Y1 = 4.3F / 16.0F;
    private static final float LAMP_U0 = 9.6F / 16.0F;
    private static final float LAMP_U1 = 9.9F / 16.0F;
    private static final float LAMP_Y0 = 4.5F / 16.0F;
    private static final float LAMP_Y1 = 4.8F / 16.0F;

    /**
     * 正面向外的表面坐标（0~1 的方块局部坐标）。
     *
     * <p>模型正面并不在方块中心：朝北/朝西时面板在 0.5/16 处，朝南/朝东时
     * 模型旋转 180° 后落在 15.5/16 处。之前统一按 0.5 计算，面板整个陷在
     * 实体模型内部，所以“看不到材质变化”。
     */
    private static final float FRONT_MIN = 0.5F / 16.0F;
    private static final float FRONT_MAX = 15.5F / 16.0F;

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

        // 面板底
        faceQuad(vc, pose, facing, PANEL_U0, PANEL_U1, PANEL_Y0, PANEL_Y1, 0.0010F,
            new int[]{0x08, 0x0A, 0x0E, 240});

        // 一条细电平条（根据总输出变化）
        int thinSegments = 16;
        float thinHeight = (BAR_Y1 - BAR_Y0) / thinSegments;
        int thinLit = Math.round(level * thinSegments);
        for (int i = 0; i < thinSegments; i++) {
            float y0 = BAR_Y0 + i * thinHeight;
            int[] color = i < thinLit
                ? thinColor(i, thinSegments)
                : new int[]{0x1A, 0x1D, 0x22, 220};
            faceQuad(vc, pose, facing, BAR_U0, BAR_U1, y0, y0 + thinHeight * 0.78F, 0.0035F, color);
        }

        // 小屏：动态频谱
        faceQuad(vc, pose, facing, SCR_U0, SCR_U1, SCR_Y0, SCR_Y1, 0.0020F,
            new int[]{0x05, 0x12, 0x16, 255});
        int bars = 4;
        float gap = 0.45F / 16.0F;
        float barWidth = (SCR_U1 - SCR_U0 - gap * (bars + 1)) / bars;
        for (int b = 0; b < bars; b++) {
            double wave = 0.42
                + 0.30 * Math.sin(time * (2.4 + b * 0.6) + b * 1.7)
                + 0.16 * Math.sin(time * (7.1 + b * 0.9) + b * 0.9);
            float height = (SCR_Y1 - SCR_Y0) * (float) Math.max(0.02, Math.min(1.0, wave * level));
            float u0 = SCR_U0 + gap + b * (barWidth + gap);
            faceQuad(vc, pose, facing, u0, u0 + barWidth, SCR_Y0, SCR_Y0 + height, 0.0050F,
                new int[]{0x2E, 0xC8, 0xC8, 240});
        }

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

    private static void addVertex(VertexConsumer vc, Matrix4f pose, float x, float y, float z, int[] c) {
        vc.addVertex(pose, x, y, z)
            .setColor(c[0], c[1], c[2], c[3])
            .setUv(0.5F, 0.5F)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(0xF000F0)
            .setNormal(0.0F, 0.0F, -1.0F);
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
