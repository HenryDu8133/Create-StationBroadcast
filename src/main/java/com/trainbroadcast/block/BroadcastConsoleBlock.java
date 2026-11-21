package com.trainbroadcast.block;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.mojang.serialization.MapCodec;
import com.trainbroadcast.BroadcastHostProfileManager;
import com.trainbroadcast.CreateStationResolver;
import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.StationDirectory;
import com.trainbroadcast.RemoteNameMapManager;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;
import com.trainbroadcast.network.BroadcastConsoleOpenPacket;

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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 广播控制台：一台 1 格大小的调度显示器，用于监控本站列车与手动广播。
 *
 * <p>它通过站点编号与广播主机对齐，扬声器绑定、总音量、预设音频全部自动读取主机配置，
 * 控制台自身只保存站点编号与中文名。
 */
public class BroadcastConsoleBlock extends HorizontalDirectionalBlock implements EntityBlock {

    public BroadcastConsoleBlock(Properties properties) {
        super(properties);
        registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BroadcastConsoleBlock> codec() {
        return simpleCodec(BroadcastConsoleBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                                               BlockHitResult hitResult) {
        openConsole(level, pos, player);
        return InteractionResult.SUCCESS;
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                              Player player, net.minecraft.world.InteractionHand hand,
                                              BlockHitResult hitResult) {
        if (stack.is(ModBlocks.BROADCAST_CONSOLE_ITEM.get()))
            return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        openConsole(level, pos, player);
        return ItemInteractionResult.SUCCESS;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new BroadcastConsoleBlockEntity(pos, state);
    }

    private static void openConsole(Level level, BlockPos pos, Player player) {
        if (level.isClientSide || !(player instanceof ServerPlayer serverPlayer))
            return;
        sendOpen(serverPlayer, pos);
    }

    /** 组装并下发控制台界面数据（打开界面与保存绑定后都会调用）。 */
    public static void sendOpen(ServerPlayer player, BlockPos pos) {
        String stationId = "";
        String chineseName = "";
        if (player.level().getBlockEntity(pos) instanceof BroadcastConsoleBlockEntity console) {
            stationId = console.getStationId() == null ? "" : console.getStationId().trim();
            chineseName = console.getChineseName() == null ? "" : console.getChineseName().trim();
        }

        BroadcastHostProfileManager.HostProfile profile =
            stationId.isEmpty() ? null : BroadcastHostProfileManager.INSTANCE.getProfile(stationId);
        if (chineseName.isEmpty() && profile != null && profile.chineseName != null)
            chineseName = profile.chineseName;
        String remoteBase = profile != null && profile.sourceUrl != null && !profile.sourceUrl.isBlank()
            ? profile.sourceUrl : RemoteAudioIndexManager.sourceUrl();
        RemoteNameMapManager.requestRefresh(remoteBase);

        List<String> covered = coveredStations(player.server, stationId);
        if (covered.isEmpty() && profile != null && profile.selectedStations != null)
            covered = List.copyOf(profile.selectedStations);

        PacketDistributor.sendToPlayer(player, new BroadcastConsoleOpenPacket(
            pos, stationId, chineseName, covered, StationDirectory.lineDisplayNames(),
            presetTokens(), beepTokens(), speakerCount(player, covered)));
    }

    /** 该站点编号管理下的所有 Create 车站名（忽略大小写包含匹配）。 */
    public static List<String> coveredStations(net.minecraft.server.MinecraftServer server, String stationId) {
        if (server == null || stationId == null || stationId.isBlank())
            return List.of();
        String filter = stationId.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String station : CreateStationResolver.collectStationNames(server)) {
            if (station != null && station.toLowerCase(Locale.ROOT).contains(filter))
                result.add(station);
        }
        result.sort(String.CASE_INSENSITIVE_ORDER);
        return List.copyOf(result);
    }

    private static List<String> presetTokens() {
        for (Map.Entry<String, List<String>> entry : RemoteAudioIndexManager.categorizedTokens().entrySet()) {
            if ("presets".equalsIgnoreCase(entry.getKey()) || "preset".equalsIgnoreCase(entry.getKey()))
                return entry.getValue().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        return List.of();
    }

    private static List<String> beepTokens() {
        for (Map.Entry<String, List<String>> entry : RemoteAudioIndexManager.categorizedTokens().entrySet()) {
            if ("beep".equalsIgnoreCase(entry.getKey()))
                return entry.getValue().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        return List.of();
    }

    private static int speakerCount(ServerPlayer player, List<String> coveredStations) {
        if (coveredStations.isEmpty())
            return 0;
        int count = 0;
        for (com.trainbroadcast.block.SpeakerBlockEntity speaker : SpeakerRegistry.getLoadedSpeakers(player.server)) {
            boolean matched = false;
            for (String bound : speaker.getBoundStations()) {
                for (String station : coveredStations) {
                    if (bound != null && bound.equalsIgnoreCase(station)) {
                        matched = true;
                        break;
                    }
                }
                if (matched)
                    break;
            }
            if (matched)
                count++;
        }
        return count;
    }
}
