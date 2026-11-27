package com.trainbroadcast.block;

import com.mojang.serialization.MapCodec;
import com.trainbroadcast.ModBlocks;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.jetbrains.annotations.Nullable;

/**
 * Ceiling-mounted round speaker. Same channels / volume / playback behaviour as
 * the wall speaker, but it hangs from the block above.
 *
 * <p>{@code FACING} still drives the listening area (20 blocks to each side,
 * 10 blocks in front) and is chosen from the direction the placer is looking.
 */
public class CeilingSpeakerBlock extends SpeakerBlock {

    private static final VoxelShape SHAPE = Block.box(1.5, 14.2, 1.5, 14.5, 16, 14.5);

    public CeilingSpeakerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends SpeakerBlock> codec() {
        return simpleCodec(CeilingSpeakerBlock::new);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    /** Only placed against the underside of a block. */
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

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new SpeakerBlockEntity(ModBlocks.CEILING_SPEAKER_BE.get(), pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide)
            return null;
        return type == ModBlocks.CEILING_SPEAKER_BE.get()
            ? (lvl, pos, st, be) -> ((SpeakerBlockEntity) be).serverTick()
            : null;
    }
}
