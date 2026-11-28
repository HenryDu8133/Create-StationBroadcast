package com.trainbroadcast.block;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.jetbrains.annotations.Nullable;

/**
 * 吊挂式号角喇叭：用吊杆挂在天花板下，号角朝水平方向发声。
 * 行为与壁挂音柱完全一致，只是模型和安装方式不同。
 */
public class HornSpeakerBlock extends SpeakerBlock {

    // 吊盘 + 吊杆 + U 形托架 + 下俯 22.5° 的号角，形状与 horn_speaker.json 保持一致。
    private static final VoxelShape SHAPE_NORTH = Shapes.or(
        Block.box(6.8, 15.5, 9.8, 9.2, 16, 12.2),
        Block.box(7.6, 13, 10.6, 8.4, 15.5, 11.4),
        Block.box(6.4, 9.6, 9.8, 9.6, 13, 12),
        Block.box(5, 6.53, 4.1, 11, 12.55, 11.87));
    private static final VoxelShape SHAPE_SOUTH = Shapes.or(
        Block.box(6.8, 15.5, 3.8, 9.2, 16, 6.2),
        Block.box(7.6, 13, 4.6, 8.4, 15.5, 5.4),
        Block.box(6.4, 9.6, 4, 9.6, 13, 6.2),
        Block.box(5, 6.53, 4.13, 11, 12.55, 11.9));
    private static final VoxelShape SHAPE_EAST = Shapes.or(
        Block.box(3.8, 15.5, 6.8, 6.2, 16, 9.2),
        Block.box(4.6, 13, 7.6, 5.4, 15.5, 8.4),
        Block.box(4, 9.6, 6.4, 6.2, 13, 9.6),
        Block.box(4.13, 6.53, 5, 11.9, 12.55, 11));
    private static final VoxelShape SHAPE_WEST = Shapes.or(
        Block.box(9.8, 15.5, 6.8, 12.2, 16, 9.2),
        Block.box(10.6, 13, 7.6, 11.4, 15.5, 8.4),
        Block.box(9.8, 9.6, 6.4, 12, 13, 9.6),
        Block.box(4.1, 6.53, 5, 11.87, 12.55, 11));

    public HornSpeakerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends SpeakerBlock> codec() {
        return simpleCodec(HornSpeakerBlock::new);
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

    /** 只能挂在天花板下方，朝向取玩家面向的反方向。 */
    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        if (context.getClickedFace() != Direction.DOWN)
            return null;
        return defaultBlockState()
            .setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        return !level.getBlockState(pos.above()).isAir();
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                     LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        if (direction == Direction.UP && !state.canSurvive(level, pos))
            return Blocks.AIR.defaultBlockState();
        return super.updateShape(state, direction, neighborState, level, pos, neighborPos);
    }
}
