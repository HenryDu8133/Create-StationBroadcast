package com.trainbroadcast.block;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import org.jetbrains.annotations.Nullable;

/**
 * 对讲音箱：同一个方块既能贴在天花板下（略嵌入建筑），也能装在侧墙上。
 *
 * <p>{@code MOUNT} 记录安装方式，{@code FACING} 仍表示声音朝外的方向：
 * 吸顶时朝下（FACING 仅用于听觉区域），壁挂时背靠墙面。
 */
public class IntercomSpeakerBlock extends SpeakerBlock {

    public enum Mount implements StringRepresentable {
        WALL("wall"),
        CEILING("ceiling");

        private final String name;

        Mount(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }
    }

    public static final EnumProperty<Mount> MOUNT = EnumProperty.create("mount", Mount.class);

    // 吸顶：面板 10.6x10.6，箱体向天花板内嵌入 2 像素，仅露出约 2 像素。
    private static final VoxelShape SHAPE_CEILING = Block.box(2.7, 14, 2.7, 13.3, 16, 13.3);
    private static final VoxelShape SHAPE_NORTH = Block.box(2.7, 2.7, 11.2, 13.3, 13.3, 16);
    private static final VoxelShape SHAPE_SOUTH = Block.box(2.7, 2.7, 0, 13.3, 13.3, 4.8);
    private static final VoxelShape SHAPE_EAST = Block.box(0, 2.7, 2.7, 4.8, 13.3, 13.3);
    private static final VoxelShape SHAPE_WEST = Block.box(11.2, 2.7, 2.7, 16, 13.3, 13.3);

    public IntercomSpeakerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends SpeakerBlock> codec() {
        return simpleCodec(IntercomSpeakerBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(MOUNT);
    }

    /** 点天花板底面 → 吸顶；点侧面 → 壁挂；点地面无法放置。 */
    @Nullable
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction clicked = context.getClickedFace();
        if (clicked == Direction.DOWN)
            return defaultBlockState()
                .setValue(MOUNT, Mount.CEILING)
                .setValue(FACING, context.getHorizontalDirection().getOpposite());
        if (clicked.getAxis().isHorizontal())
            return defaultBlockState()
                .setValue(MOUNT, Mount.WALL)
                .setValue(FACING, clicked);
        return null;
    }

    @Override
    protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        if (state.getValue(MOUNT) == Mount.CEILING)
            return !level.getBlockState(pos.above()).isAir();
        return super.canSurvive(state, level, pos);
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                     LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        boolean support = state.getValue(MOUNT) == Mount.CEILING
            ? direction == Direction.UP
            : direction == state.getValue(FACING).getOpposite();
        if (support && !state.canSurvive(level, pos))
            return Blocks.AIR.defaultBlockState();
        if (state.getValue(MOUNT) == Mount.CEILING)
            return state;
        return super.updateShape(state, direction, neighborState, level, pos, neighborPos);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        if (state.getValue(MOUNT) == Mount.CEILING)
            return SHAPE_CEILING;
        return switch (state.getValue(FACING)) {
            case SOUTH -> SHAPE_SOUTH;
            case EAST -> SHAPE_EAST;
            case WEST -> SHAPE_WEST;
            default -> SHAPE_NORTH;
        };
    }
}
