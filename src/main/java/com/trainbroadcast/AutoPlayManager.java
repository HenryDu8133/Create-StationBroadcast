package com.trainbroadcast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import net.minecraft.server.MinecraftServer;

import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * 空闲自动播放调度器（服务端）。
 *
 * <p>按站点读取 host_profiles.json 里的自动播放列表，每秒检查一次：
 * 当当前条目目标区域的音箱全部空闲并持续满设定秒数后，以最低优先级播放该条目；
 * 播放结束后顺序前进，遇到真实播报被打断时下一轮重播同一条。
 *
 * <p>同站点多个控制台共享同一份配置，这里按站点调度，因此不会重复播放。
 */
public final class AutoPlayManager {

    private static final int CHECK_INTERVAL_TICKS = 20;

    private enum Phase {
        IDLE,
        PLAYING
    }

    private static final class StationPlayback {
        Phase phase = Phase.IDLE;
        int nextIndex;
        /** 已空闲的真实时长（毫秒），不受服务器 TPS 影响。 */
        long idleMs;
        boolean interrupted;
        long session = -1;
    }

    private static final Map<String, StationPlayback> STATES = new HashMap<>();
    private static int tickCounter;
    /** 上一次检查的真实时刻，用于按墙钟累计空闲时间。 */
    private static long lastCheckMs;

    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server == null)
            return;
        if (++tickCounter < CHECK_INTERVAL_TICKS)
            return;
        tickCounter = 0;

        long nowMs = System.currentTimeMillis();
        long elapsedMs = lastCheckMs <= 0L ? 0L : Math.min(5_000L, nowMs - lastCheckMs);
        lastCheckMs = nowMs;

        Set<String> stations = new LinkedHashSet<>();
        for (BroadcastConsoleBlockEntity console : BroadcastConsoleRegistry.allLoaded(server)) {
            String stationId = console.getStationId();
            if (stationId != null && !stationId.isBlank())
                stations.add(stationId.trim());
        }
        if (stations.isEmpty()) {
            STATES.clear();
            return;
        }
        STATES.keySet().removeIf(stationId -> !stations.contains(stationId));

        for (String stationId : stations) {
            BroadcastHostProfileManager.HostProfile profile =
                BroadcastHostProfileManager.INSTANCE.getProfile(stationId);
            if (profile == null || !profile.autoPlayEnabled)
                continue;
            List<BroadcastHostProfileManager.AutoPlayEntry> entries = playableEntries(profile.autoPlayEntries);
            if (entries.isEmpty())
                continue;
            StationPlayback state = STATES.computeIfAbsent(stationId, key -> new StationPlayback());
            tickStation(server, stationId, profile, entries, state, elapsedMs);
        }
    }

    private static void tickStation(MinecraftServer server, String stationId,
                                    BroadcastHostProfileManager.HostProfile profile,
                                    List<BroadcastHostProfileManager.AutoPlayEntry> entries,
                                    StationPlayback state, long elapsedMs) {
        if (state.nextIndex < 0 || state.nextIndex >= entries.size())
            state.nextIndex = 0;
        long intervalMs = BroadcastHostProfileManager.clampAutoPlayInterval(profile.autoPlayIntervalSeconds) * 1000L;

        if (state.phase == Phase.PLAYING) {
            HostProfileEntry entry = entryAt(entries, state.nextIndex);
            List<SpeakerBlockEntity> speakers = speakersFor(entry.regions());
            if (speakers.isEmpty()) {
                // 区域音箱暂未加载：保持当前条目，等区域恢复后重播
                resetToIdle(state, false);
                return;
            }
            boolean playing = false;
            boolean interrupted = false;
            for (SpeakerBlockEntity speaker : speakers) {
                if (!speaker.isPlayingAudio())
                    continue;
                playing = true;
                if (speaker.getActiveSession() != state.session)
                    interrupted = true;
            }
            if (playing) {
                if (interrupted)
                    state.interrupted = true;
                return;
            }
            // 本轮播放结束：被打断则重播同一条，正常结束则前进到下一条
            if (!state.interrupted)
                state.nextIndex = (state.nextIndex + 1) % entries.size();
            resetToIdle(state, false);
            return;
        }

        HostProfileEntry entry = entryAt(entries, state.nextIndex);
        List<SpeakerBlockEntity> speakers = speakersFor(entry.regions());
        if (speakers.isEmpty()) {
            state.idleMs = 0;
            return;
        }
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isPlayingAudio()) {
                state.idleMs = 0;
                return;
            }
        }
        state.idleMs += elapsedMs;
        if (state.idleMs < intervalMs)
            return;

        List<String> tokens = new ArrayList<>(2);
        if (!entry.promptToken().isEmpty())
            tokens.add(entry.promptToken());
        tokens.add(entry.token());
        ConsoleAnnouncementDispatcher.DispatchResult result = ConsoleAnnouncementDispatcher.autoPlay(
            server, entry.regions(), tokens, "空闲播放 · " + entry.token());
        state.idleMs = 0;
        if (result.speakers() > 0) {
            state.phase = Phase.PLAYING;
            state.session = result.session();
            state.interrupted = false;
        } else {
            // 音频缺失或区域刚好被占用：跳过这条，避免卡死在同一条上
            state.nextIndex = (state.nextIndex + 1) % entries.size();
        }
    }

    private static void resetToIdle(StationPlayback state, boolean interrupted) {
        state.phase = Phase.IDLE;
        state.session = -1;
        state.idleMs = 0;
        state.interrupted = interrupted;
    }

    private static HostProfileEntry entryAt(List<BroadcastHostProfileManager.AutoPlayEntry> entries, int index) {
        BroadcastHostProfileManager.AutoPlayEntry entry = entries.get(index);
        return new HostProfileEntry(entry.token,
            entry.promptToken == null ? "" : entry.promptToken.trim(),
            List.copyOf(entry.regions == null ? List.of() : entry.regions));
    }

    private static List<BroadcastHostProfileManager.AutoPlayEntry> playableEntries(
            List<BroadcastHostProfileManager.AutoPlayEntry> all) {
        List<BroadcastHostProfileManager.AutoPlayEntry> result = new ArrayList<>();
        if (all == null)
            return result;
        for (BroadcastHostProfileManager.AutoPlayEntry entry : all) {
            if (entry == null || !entry.enabled)
                continue;
            if (entry.token == null || entry.token.isBlank())
                continue;
            if (entry.regions == null || entry.regions.isEmpty())
                continue;
            result.add(entry);
        }
        return result;
    }

    private static List<SpeakerBlockEntity> speakersFor(List<String> regions) {
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (String region : regions) {
            for (SpeakerBlockEntity speaker : SpeakerRegistry.getSpeakersFor(region)) {
                if (!result.contains(speaker))
                    result.add(speaker);
            }
        }
        return result;
    }

    /** 保存设置后重置该站点的调度进度，让新配置立即生效。 */
    public static void reset(String stationId) {
        if (stationId == null)
            return;
        String key = stationId.trim();
        if (!key.isEmpty())
            STATES.remove(key);
    }

    public static void clear() {
        STATES.clear();
        tickCounter = 0;
        lastCheckMs = 0L;
    }

    /** 只取调度需要的字段，避免整份配置在每 tick 中被反复引用。 */
    private record HostProfileEntry(String token, String promptToken, List<String> regions) {
    }

    private AutoPlayManager() {
    }
}
