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
        Block.box(6, 6.2, 11.8, 10, 10.2, 16),
        Block.box(4.4, 5.2, 3.7, 11.6, 10.8, 11.8));
    private static final VoxelShape SHAPE_SOUTH = Shapes.or(
        Block.box(6, 6.2, 0, 10, 10.2, 4.2),
        Block.box(4.4, 5.2, 4.2, 11.6, 10.8, 12.3));
    private static final VoxelShape SHAPE_EAST = Shapes.or(
        Block.box(11.8, 6.2, 6, 16, 10.2, 10),
        Block.box(3.7, 5.2, 4.4, 11.8, 10.8, 11.6));
    private static final VoxelShape SHAPE_WEST = Shapes.or(
        Block.box(0, 6.2, 6, 4.2, 10.2, 10),
        Block.box(4.2, 5.2, 4.4, 12.3, 10.8, 11.6));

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
