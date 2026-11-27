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

    /** 晚点原因的候选 token，只有音频库里存在对应 ch-/ja- 音频时才会出现在界面上。 */
    private static final List<String> DELAY_REASON_TOKENS = List.of(
        "default_delay", "delaytrain", "prev", "prio", "signal",
        "track", "staff", "ops", "special", "oos");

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

        PacketDistributor.sendToPlayer(player, new BroadcastConsoleOpenPacket(
            pos, stationId, chineseName, covered, StationDirectory.lineDisplayNames(),
            presetTokens(), beepTokens(), delayReasons(), platforms(covered),
            speakerCount(player, covered), autoPlayEnabled, autoPlayInterval, autoPlayEntries));
    }

    /** 音频库里确实存在 ch-/ja- 音频的晚点原因。 */
    private static List<String> delayReasons() {
        List<String> result = new ArrayList<>();
        for (String reason : DELAY_REASON_TOKENS) {
            if (!RemoteAudioIndexManager.clipsForTokens(List.of("ch-" + reason, "ja-" + reason)).isEmpty())
                result.add(reason);
        }
        return List.copyOf(result);
    }

    /** 本站已配置的站台号：取覆盖站点编号的最后数字，按数值升序。 */
    private static List<String> platforms(List<String> coveredStations) {
        java.util.TreeSet<Integer> values = new java.util.TreeSet<>();
        for (String station : coveredStations) {
            String platform = StationDirectory.platformFor(station);
            if (platform.isEmpty())
                continue;
            try {
                values.add(Integer.parseInt(platform));
            } catch (NumberFormatException ignored) {
                // 非数字站台号忽略
            }
        }
        return values.stream().map(String::valueOf).toList();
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
        Map<String, List<String>> categorized = RemoteAudioIndexManager.categorizedTokens();
        List<String> beeps = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : categorized.entrySet()) {
            if ("beep".equalsIgnoreCase(entry.getKey()) || "beeps".equalsIgnoreCase(entry.getKey()))
                beeps.addAll(entry.getValue());
        }
        // 服务端没有单独标 beep 分类时，从全部 token 里按音效命名自动识别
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

    /** 裸音效名（fc1 / ksts / doorwarn 等）视为提示音；带 ja-/ch- 前缀的属于人声。 */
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
