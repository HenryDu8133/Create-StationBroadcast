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

    // 背板 + 吊臂 + 号角体，形状与 wall_horn_speaker.json 保持一致。
    private static final VoxelShape SHAPE_NORTH = Shapes.or(
        Block.box(5, 5.5, 11.8, 11, 10.5, 16),
        Block.box(4.4, 5.3, 3.4, 11.6, 10.7, 12.4));
    private static final VoxelShape SHAPE_SOUTH = Shapes.or(
        Block.box(5, 5.5, 0, 11, 10.5, 4.2),
        Block.box(4.4, 5.3, 3.6, 11.6, 10.7, 12.6));
    private static final VoxelShape SHAPE_EAST = Shapes.or(
        Block.box(11.8, 5.5, 5, 16, 10.5, 11),
        Block.box(3.4, 5.3, 4.4, 12.4, 10.7, 11.6));
    private static final VoxelShape SHAPE_WEST = Shapes.or(
        Block.box(0, 5.5, 5, 4.2, 10.5, 11),
        Block.box(3.6, 5.3, 4.4, 12.6, 10.7, 11.6));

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
