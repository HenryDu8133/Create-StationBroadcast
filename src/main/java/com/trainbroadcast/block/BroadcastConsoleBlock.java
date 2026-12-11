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

public class BroadcastConsoleBlock extends HorizontalDirectionalBlock implements EntityBlock {

    private static final List<String> DELAY_REASON_TOKENS = List.of(
        "default_delay", "delaytrain", "prev", "prio", "signal",
        "track", "staff", "ops", "special", "oos",
        "stalled", "extended_stop", "derailed");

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

        boolean autoPlayEnabled = profile != null && profile.autoPlayEnabled;
        int autoPlayInterval = profile == null
            ? BroadcastHostProfileManager.DEFAULT_AUTO_PLAY_INTERVAL_SECONDS
            : BroadcastHostProfileManager.clampAutoPlayInterval(profile.autoPlayIntervalSeconds);
        List<BroadcastConsoleOpenPacket.AutoPlayEntry> autoPlayEntries = new ArrayList<>();
        if (profile != null && profile.autoPlayEntries != null) {
            for (BroadcastHostProfileManager.AutoPlayEntry entry : profile.autoPlayEntries) {
                if (entry == null || entry.token == null || entry.token.isBlank())
                    continue;
                autoPlayEntries.add(new BroadcastConsoleOpenPacket.AutoPlayEntry(
                    entry.token, entry.promptToken, entry.regions, entry.enabled));
            }
        }

        boolean bgmEnabled = profile != null && profile.bgmEnabled;
        int bgmMode = profile == null
            ? BroadcastHostProfileManager.BGM_MODE_SEQUENTIAL
            : BroadcastHostProfileManager.clampBgmMode(profile.bgmMode);
        int bgmDuckPercent = profile == null
            ? BroadcastHostProfileManager.DEFAULT_BGM_DUCK_PERCENT
            : BroadcastHostProfileManager.clampBgmDuckPercent(profile.bgmDuckPercent);
        List<BroadcastConsoleOpenPacket.BgmEntry> bgmEntries = new ArrayList<>();
        if (profile != null && profile.bgmEntries != null) {
            for (BroadcastHostProfileManager.BgmEntry entry : profile.bgmEntries) {
                if (entry == null || entry.token == null || entry.token.isBlank())
                    continue;
                bgmEntries.add(new BroadcastConsoleOpenPacket.BgmEntry(
                    entry.token,
                    BroadcastHostProfileManager.clampBgmVolumePercent(entry.volumePercent),
                    entry.enabled));
            }
        }

        PacketDistributor.sendToPlayer(player, new BroadcastConsoleOpenPacket(
            pos, stationId, chineseName, covered, StationDirectory.lineDisplayNames(),
            presetTokens(), beepTokens(), delayReasons(), platforms(covered),
            speakerCount(player, covered), autoPlayEnabled, autoPlayInterval, autoPlayEntries,
            bgmEnabled, bgmMode, bgmDuckPercent, bgmEntries, musicTokens()));
    }

    private static List<String> delayReasons() {
        List<String> result = new ArrayList<>();
        for (String reason : DELAY_REASON_TOKENS) {
            if (!RemoteAudioIndexManager.clipsForTokens(List.of("ch-" + reason, "ja-" + reason)).isEmpty())
                result.add(reason);
        }
        return List.copyOf(result);
    }

    private static List<String> platforms(List<String> coveredStations) {
        java.util.TreeSet<Integer> values = new java.util.TreeSet<>();
        for (String station : coveredStations) {
            String platform = StationDirectory.platformFor(station);
            if (platform.isEmpty())
                continue;
            try {
                values.add(Integer.parseInt(platform));
            } catch (NumberFormatException ignored) {
            }
        }
        return values.stream().map(String::valueOf).toList();
    }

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

    private static List<String> musicTokens() {
        for (Map.Entry<String, List<String>> entry : RemoteAudioIndexManager.categorizedTokens().entrySet()) {
            if ("music".equalsIgnoreCase(entry.getKey()))
                return entry.getValue().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        return List.of();
    }

    private static List<String> beepTokens() {
        Map<String, List<String>> categorized = RemoteAudioIndexManager.categorizedTokens();
        List<String> beeps = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : categorized.entrySet()) {
            if ("beep".equalsIgnoreCase(entry.getKey()) || "beeps".equalsIgnoreCase(entry.getKey()))
                beeps.addAll(entry.getValue());
        }
        if (beeps.isEmpty()) {
            for (List<String> tokens : categorized.values()) {
                for (String token : tokens) {
                    if (looksLikeBeepToken(token))
                        beeps.add(token);
                }
            }
        }
        return beeps.stream().distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private static boolean looksLikeBeepToken(String token) {
        if (token == null)
            return false;
        String lower = token.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || lower.startsWith("ja-") || lower.startsWith("ch-"))
            return false;
        return lower.matches("^(fc\\d*|ksts|chime|bell|beep|ding|door)([-_].*)?$");
    }

    private static int speakerCount(ServerPlayer player, List<String> coveredStations) {
        if (coveredStations.isEmpty())
            return 0;
        java.util.Set<com.trainbroadcast.block.SpeakerBlockEntity> matched = new java.util.HashSet<>();
        for (com.trainbroadcast.block.SpeakerBlockEntity speaker : SpeakerRegistry.getLoadedSpeakers(player.server)) {
            for (String bound : speaker.getBoundStations()) {
                for (String station : coveredStations) {
                    if (bound != null && bound.equalsIgnoreCase(station)) {
                        matched.add(speaker);
                        break;
                    }
                }
            }
        }
        // 大厅音箱绑定的是大厅区域（大厅@站点编号），并不等于覆盖站点名，需一并计入，
        // 与 ConsoleAnnouncementDispatcher/AnnouncementDetector 的大厅音箱解析保持一致。
        for (String station : coveredStations)
            matched.addAll(SpeakerRegistry.getHallSpeakersFor(station));
        return matched.size();
    }
}
