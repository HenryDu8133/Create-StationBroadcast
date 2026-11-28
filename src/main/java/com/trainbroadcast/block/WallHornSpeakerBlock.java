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

    // 背板 + 支臂 + U 形托架 + 下俯 22.5° 的号角，形状与 wall_horn_speaker.json 保持一致。
    private static final VoxelShape SHAPE_NORTH = Shapes.or(
        Block.box(6.4, 9.6, 9.8, 9.6, 13, 16),
        Block.box(5, 6.53, 4.1, 11, 12.55, 11.87));
    private static final VoxelShape SHAPE_SOUTH = Shapes.or(
        Block.box(6.4, 9.6, 0, 9.6, 13, 6.2),
        Block.box(5, 6.53, 4.13, 11, 12.55, 11.9));
    private static final VoxelShape SHAPE_EAST = Shapes.or(
        Block.box(0, 9.6, 6.4, 6.2, 13, 9.6),
        Block.box(4.13, 6.53, 5, 11.9, 12.55, 11));
    private static final VoxelShape SHAPE_WEST = Shapes.or(
        Block.box(9.8, 9.6, 6.4, 16, 13, 9.6),
        Block.box(4.1, 6.53, 5, 11.87, 12.55, 11));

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
