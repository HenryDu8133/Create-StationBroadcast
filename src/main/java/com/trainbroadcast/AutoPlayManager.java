package com.trainbroadcast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class AutoPlayManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int CHECK_INTERVAL_TICKS = 20;

    private enum Phase {
        IDLE,
        PLAYING
    }

    private static final class StationPlayback {
        Phase phase = Phase.IDLE;
        int nextIndex;
        long idleMs;
        boolean interrupted;
        long session = -1;
    }

    private static final Map<String, StationPlayback> STATES = new HashMap<>();
    private static int tickCounter;
    private static long lastCheckMs;

    public static void onServerTick(ServerTickEvent.Post event) {
        try {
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
        } catch (Throwable t) {
            LOGGER.error("TrainBroadcast auto-play tick failed, skipping this tick", t);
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
            server, entry.regions(), tokens,
            Component.translatable("create_stationbroadcast.status.idle_play", entry.token()).getString());
        state.idleMs = 0;
        if (result.speakers() > 0) {
            state.phase = Phase.PLAYING;
            state.session = result.session();
            state.interrupted = false;
        } else {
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
        Set<SpeakerBlockEntity> result = new LinkedHashSet<>();
        for (String region : regions) {
            result.addAll(SpeakerRegistry.getSpeakersFor(region));
        }
        return new ArrayList<>(result);
    }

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

    private record HostProfileEntry(String token, String promptToken, List<String> regions) {
    }

    private AutoPlayManager() {
    }
}
