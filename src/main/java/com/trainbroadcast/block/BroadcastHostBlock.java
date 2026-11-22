package com.trainbroadcast.block;

import com.mojang.serialization.MapCodec;
import com.mojang.logging.LogUtils;
import com.trainbroadcast.BroadcastHostProfileManager;
import com.trainbroadcast.CreateStationResolver;
import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.RemoteNameMapManager;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.network.BroadcastHostOpenPacket;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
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
import net.minecraft.world.level.BlockGetter;

import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

public class BroadcastHostBlock extends HorizontalDirectionalBlock implements EntityBlock {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 碰撞/轮廓箱贴合模型顶面（6px），不再高出模型 2px。 */
    protected static final VoxelShape SHAPE = Block.box(0.0D, 0.0D, 0.0D, 16.0D, 6.0D, 16.0D);

    /** 是否有任意音箱正在播放，用于正面指示灯/电平表（自动同步到客户端）。 */
    public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

    public BroadcastHostBlock(Properties properties) {
        super(properties);
        registerDefaultState(this.stateDefinition.any()
            .setValue(FACING, Direction.NORTH)
            .setValue(ACTIVE, false));
    }

    @Override
    protected MapCodec<? extends BroadcastHostBlock> codec() {
        return simpleCodec(BroadcastHostBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, ACTIVE);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                                               BlockHitResult hitResult) {
        openHost(level, pos, player);
        return InteractionResult.SUCCESS;
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                              Player player, net.minecraft.world.InteractionHand hand,
                                              BlockHitResult hitResult) {
        if (stack.is(ModBlocks.BROADCAST_HOST_ITEM.get()))
            return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        openHost(level, pos, player);
        return ItemInteractionResult.SUCCESS;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new com.trainbroadcast.block.entity.BroadcastHostBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide)
            return null;
        return type == ModBlocks.BROADCAST_HOST_BE.get()
            ? (lvl, pos, st, be) -> ((com.trainbroadcast.block.entity.BroadcastHostBlockEntity) be).serverTick()
            : null;
    }

    private static void openHost(Level level, BlockPos pos, Player player) {
        if (level.isClientSide || !(player instanceof ServerPlayer serverPlayer))
            return;
            
        String hostStationId = "";
        String hostChineseName = "";
        String sourceUrl = RemoteAudioIndexManager.sourceUrl();
        java.util.List<String> selectedStations = java.util.List.of();
        String selectedPresetToken = "";
        float masterVolume = 1.0F;
        java.util.Map<String, String> stationTokens = java.util.Map.of();
        if (level.getBlockEntity(pos) instanceof com.trainbroadcast.block.entity.BroadcastHostBlockEntity be) {
            BroadcastHostProfileManager.AppliedProfile applied =
                BroadcastHostProfileManager.INSTANCE.refreshHostFromProfile(serverPlayer.server, be);
            hostStationId = applied.stationId;
            hostChineseName = applied.chineseName;
            if (!applied.sourceUrl.isBlank())
                sourceUrl = applied.sourceUrl;
            selectedStations = applied.selectedStations;
            selectedPresetToken = applied.selectedPresetToken;
            masterVolume = be.getMasterVolume();
            stationTokens = be.getStationTokens();
        }
        LOGGER.debug("Opening broadcast host at {} stationId='{}' chineseName='{}' sourceUrl='{}' selectedStations={} preset='{}'",
            pos, hostStationId, hostChineseName, sourceUrl, selectedStations.size(), selectedPresetToken);
        RemoteNameMapManager.requestRefresh(sourceUrl);
        
        var entries = SpeakerRegistry.getLoadedSpeakers(serverPlayer.server).stream()
            .map(be -> new BroadcastHostOpenPacket.SpeakerEntry(
                be.getLevel().dimension().location(), be.getBlockPos(),
                be.getCustomName(),
                java.util.List.copyOf(be.getBoundStations()),
                be.isPlayingAudio(),
                be.getVolume(),
                be.isHallSpeaker()))
            .toList();
        var createStations = CreateStationResolver.collectStationNames(serverPlayer.server);
        var consoles = com.trainbroadcast.BroadcastConsoleRegistry.allLoaded(serverPlayer.server).stream()
            .map(be -> new BroadcastHostOpenPacket.ConsoleEntry(
                be.getLevel().dimension().location(), be.getBlockPos(),
                be.getStationId(), be.getChineseName()))
            .toList();
        PacketDistributor.sendToPlayer(serverPlayer, new BroadcastHostOpenPacket(
            pos, entries, consoles, createStations, sourceUrl, serverPlayer.hasPermissions(2),
            hostStationId, hostChineseName, selectedStations, selectedPresetToken, masterVolume, stationTokens));
            
        // 自动发送服务端缓存的音频索引，无需等待 HTTP 请求，也让非 OP 玩家能看到 preset 列表
        PacketDistributor.sendToPlayer(serverPlayer, new com.trainbroadcast.network.BroadcastHostAudioIndexDataPacket(
            pos, true, sourceUrl, RemoteAudioIndexManager.version(),
            RemoteAudioIndexManager.categorizedTokens(), "已加载缓存的音频清单"));

    }
}
