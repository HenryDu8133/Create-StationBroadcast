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

    // 吊盘 + 吊杆 + 下俯 22.5° 的小箱体，形状与 horn_speaker.json 保持一致。
    private static final VoxelShape SHAPE_Z = Shapes.or(
        Block.box(6.5, 15.6, 6.5, 9.5, 16, 9.5),
        Block.box(7.6, 12.6, 8.1, 8.4, 15.6, 8.9),
        Block.box(5, 7.15, 5.45, 11, 13.26, 11.76));
    private static final VoxelShape SHAPE_X = Shapes.or(
        Block.box(6.5, 15.6, 6.5, 9.5, 16, 9.5),
        Block.box(8.1, 12.6, 7.6, 8.9, 15.6, 8.4),
        Block.box(5.45, 7.15, 5, 11.76, 13.26, 11));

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
