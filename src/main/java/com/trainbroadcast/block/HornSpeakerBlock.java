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

    // 吊盘 + 号角体，形状与 horn_speaker.json 保持一致。
    private static final VoxelShape SHAPE_Z = Shapes.or(
        Block.box(5.5, 15.5, 6, 10.5, 16, 11),
        Block.box(6.2, 12.4, 7.2, 9.8, 15.5, 10),
        Block.box(4.4, 8.2, 3.4, 11.6, 13.6, 12.4));
    private static final VoxelShape SHAPE_X = Shapes.or(
        Block.box(6, 15.5, 5.5, 11, 16, 10.5),
        Block.box(7.2, 12.4, 6.2, 10, 15.5, 9.8),
        Block.box(3.4, 8.2, 4.4, 12.4, 13.6, 11.6));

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
            case EAST, WEST -> SHAPE_X;
            default -> SHAPE_Z;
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
