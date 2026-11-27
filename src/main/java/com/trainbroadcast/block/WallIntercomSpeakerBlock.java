package com.trainbroadcast.block;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 壁挂式对讲音箱：扁平方箱贴在侧墙上，圆形穿孔网罩朝外。
 * 行为与壁挂音柱完全一致，只是模型与选中形状不同。
 */
public class WallIntercomSpeakerBlock extends SpeakerBlock {

    // 与 wall_intercom_speaker.json 保持一致：箱体 + 面板 + 墙板，安装深度约 5 像素。
    private static final VoxelShape SHAPE_NORTH = Block.box(2.7, 2.7, 11.2, 13.3, 13.3, 16);
    private static final VoxelShape SHAPE_SOUTH = Block.box(2.7, 2.7, 0, 13.3, 13.3, 4.8);
    private static final VoxelShape SHAPE_EAST = Block.box(11.2, 2.7, 2.7, 16, 13.3, 13.3);
    private static final VoxelShape SHAPE_WEST = Block.box(0, 2.7, 2.7, 4.8, 13.3, 13.3);

    public WallIntercomSpeakerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends SpeakerBlock> codec() {
        return simpleCodec(WallIntercomSpeakerBlock::new);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return switch (state.getValue(FACING)) {
            case SOUTH -> SHAPE_SOUTH;
            case EAST -> SHAPE_EAST;
            case WEST -> SHAPE_WEST;
            default -> SHAPE_NORTH;
        };
    }
}
