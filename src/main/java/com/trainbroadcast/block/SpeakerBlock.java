package com.trainbroadcast.block;

import java.util.List;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.item.SpeakerItem;
import com.trainbroadcast.network.SpeakerConfigOpenPacket;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import net.neoforged.neoforge.network.PacketDistributor;

import org.jetbrains.annotations.Nullable;

/**
 * Wall-mounted speaker box. {@code FACING} points away from the wall the box is
 * hung on, {@code ENABLED} is the "playing" state shown by the red LED.
 */
public class SpeakerBlock extends HorizontalDirectionalBlock implements EntityBlock {

    public static final BooleanProperty ENABLED = BooleanProperty.create("enabled");

    // Slim wall-mounted soundbar, with the shape kept in sync with speaker.json.
    private static final VoxelShape SHAPE_NORTH = Block.box(5, 0, 14, 11, 16, 16);
    private static final VoxelShape SHAPE_SOUTH = Block.box(5, 0, 0, 11, 16, 2);
    private static final VoxelShape SHAPE_EAST  = Block.box(0, 0, 5, 2, 16, 11);
    private static final VoxelShape SHAPE_WEST  = Block.box(14, 0, 5, 16, 16, 11);

    public SpeakerBlock(Properties properties) {
        super(properties);
        registerDefaultState(this.stateDefinition.any()
            .setValue(FACING, Direction.NORTH)
            .setValue(ENABLED, false));
    }

    @Override
    protected MapCodec<? extends SpeakerBlock> codec() {
        return simpleCodec(SpeakerBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, ENABLED);
    }

    /** Only side faces can carry the box; the clicked face is the wall. */
    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction clicked = context.getClickedFace();
        if (clicked.getAxis().isVertical())
            return null;
        return defaultBlockState().setValue(FACING, clicked);
    }

    @Override
    protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        Direction facing = state.getValue(FACING);
        BlockPos behind = pos.relative(facing.getOpposite());
        return !level.getBlockState(behind).isAir();
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                     LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        if (direction == state.getValue(FACING).getOpposite() && !state.canSurvive(level, pos))
            return Blocks.AIR.defaultBlockState();
        return super.updateShape(state, direction, neighborState, level, pos, neighborPos);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return switch (state.getValue(FACING)) {
            case SOUTH -> SHAPE_SOUTH;
            case EAST  -> SHAPE_EAST;
            case WEST  -> SHAPE_WEST;
            default    -> SHAPE_NORTH;
        };
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.getBlockEntity(pos) instanceof SpeakerBlockEntity be)
            be.setBoundStations(SpeakerItem.getBoundStations(stack));
    }

    /**
     * Right-clicking the speaker with anything other than the speaker item opens
     * the configuration screen (bound stations + coverage corners). Holding the
     * speaker item keeps the previous behaviour: place another speaker, or -
     * while sneaking - start coverage-area selection.
     */
    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                              Player player, InteractionHand hand, BlockHitResult hitResult) {
        if (stack.is(ModBlocks.SPEAKER_ITEM.get()))
            return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        if (level.isClientSide)
            return ItemInteractionResult.SUCCESS;
        if (player instanceof ServerPlayer serverPlayer
                && level.getBlockEntity(pos) instanceof SpeakerBlockEntity be) {
            PacketDistributor.sendToPlayer(serverPlayer, new SpeakerConfigOpenPacket(
                pos, be.getCustomName(), List.copyOf(be.getBoundStations()),
                be.getMinCorner(), be.getMaxCorner(), be.getVolume()));
        }
        return ItemInteractionResult.SUCCESS;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new SpeakerBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide)
            return null;
        return type == ModBlocks.SPEAKER_BE.get()
            ? (lvl, pos, st, be) -> ((SpeakerBlockEntity) be).serverTick()
            : null;
    }
}
