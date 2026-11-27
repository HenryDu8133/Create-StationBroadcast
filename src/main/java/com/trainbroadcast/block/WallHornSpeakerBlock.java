package com.trainbroadcast.block;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 挂壁式号角喇叭：背板固定在墙上，号角体朝外伸出，与吊挂式同一套造型。
 * 行为与壁挂音柱完全一致，只是模型与选中形状不同。
 */
public class WallHornSpeakerBlock extends SpeakerBlock {

    // 背板 + 支臂 + 下俯 22.5° 的小箱体，形状与 wall_horn_speaker.json 保持一致。
    private static final VoxelShape SHAPE_NORTH = Shapes.or(
        Block.box(6.5, 9.4, 15.2, 9.5, 12.8, 16),
        Block.box(7.6, 11.8, 9.8, 8.4, 12.6, 15.2),
        Block.box(5, 6.65, 5.55, 11, 12.76, 11.86));
    private static final VoxelShape SHAPE_SOUTH = Shapes.or(
        Block.box(6.5, 9.4, 0, 9.5, 12.8, 0.8),
        Block.box(7.6, 11.8, 0.8, 8.4, 12.6, 6.2),
        Block.box(5, 6.65, 4.14, 11, 12.76, 10.45));
    private static final VoxelShape SHAPE_EAST = Shapes.or(
        Block.box(15.2, 9.4, 6.5, 16, 12.8, 9.5),
        Block.box(9.8, 11.8, 7.6, 15.2, 12.6, 8.4),
        Block.box(5.55, 6.65, 5, 11.86, 12.76, 11));
    private static final VoxelShape SHAPE_WEST = Shapes.or(
        Block.box(0, 9.4, 6.5, 0.8, 12.8, 9.5),
        Block.box(0.8, 11.8, 7.6, 6.2, 12.6, 8.4),
        Block.box(4.14, 6.65, 5, 10.45, 12.76, 11));

    public WallHornSpeakerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends SpeakerBlock> codec() {
        return simpleCodec(WallHornSpeakerBlock::new);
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
