package com.trainbroadcast;

import com.trainbroadcast.block.SpeakerBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SpeakerRegistry {

    private static final Map<String, Set<SpeakerBlockEntity>> BY_STATION = new HashMap<>();
    private static final Set<SpeakerBlockEntity> ALL = new HashSet<>();
    private static final Set<SpeakerBlockEntity> PLAYING =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static ServerLevel playingLevel;
    private static long playingTick = Long.MIN_VALUE;
    private static List<SpeakerBlockEntity> playingSnapshot = List.of();

    public static void register(SpeakerBlockEntity be) {
        ALL.add(be);
        index(be);
    }

    public static void unregister(SpeakerBlockEntity be) {
        ALL.remove(be);
        PLAYING.remove(be);
        for (Set<SpeakerBlockEntity> set : BY_STATION.values())
            set.remove(be);
    }

    public static void markPlaying(SpeakerBlockEntity be) {
        PLAYING.add(be);
    }

    public static void markIdle(SpeakerBlockEntity be) {
        PLAYING.remove(be);
    }

    public static List<SpeakerBlockEntity> getPlaying(ServerLevel level) {
        if (level == null)
            return List.of();
        long now = level.getGameTime();
        if (level == playingLevel && now == playingTick)
            return playingSnapshot;
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (SpeakerBlockEntity be : PLAYING) {
            if (!be.isRemoved() && be.getLevel() == level && be.isPlayingAudio())
                result.add(be);
        }
        playingLevel = level;
        playingTick = now;
        playingSnapshot = result.isEmpty() ? List.of() : List.copyOf(result);
        return playingSnapshot;
    }

    public static List<SpeakerBlockEntity> getPlaying(MinecraftServer server) {
        if (server == null)
            return List.of();
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (SpeakerBlockEntity be : PLAYING) {
            if (be.isRemoved() || !be.isPlayingAudio())
                continue;
            if (be.getLevel() instanceof ServerLevel level && level.getServer() == server)
                result.add(be);
        }
        return result;
    }

    public static void refresh(SpeakerBlockEntity be) {
        for (Set<SpeakerBlockEntity> set : BY_STATION.values())
            set.remove(be);
        index(be);
    }

    private static void index(SpeakerBlockEntity be) {
        for (String station : be.getBoundStations())
            BY_STATION.computeIfAbsent(station, k -> new HashSet<>()).add(be);
    }

    public static List<SpeakerBlockEntity> getSpeakersFor(String stationName) {
        Set<SpeakerBlockEntity> set = BY_STATION.get(stationName);
        if (set == null || set.isEmpty())
            return List.of();
        List<SpeakerBlockEntity> result = new ArrayList<>(set.size());
        for (SpeakerBlockEntity be : set) {
            if (!be.isRemoved() && be.getLevel() != null && !be.getLevel().isClientSide)
                result.add(be);
        }
        return result;
    }

    public static List<SpeakerBlockEntity> getHallSpeakersFor(String stationName) {
        if (stationName == null || stationName.isBlank())
            return List.of();
        String lower = stationName.toLowerCase(java.util.Locale.ROOT);
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (Map.Entry<String, Set<SpeakerBlockEntity>> entry : BY_STATION.entrySet()) {
            String hostId = StationDirectory.hallStationId(entry.getKey());
            if (hostId.isEmpty() || !lower.contains(hostId.toLowerCase(java.util.Locale.ROOT)))
                continue;
            for (SpeakerBlockEntity be : entry.getValue()) {
                if (!be.isRemoved() && be.getLevel() != null && !be.getLevel().isClientSide
                        && !result.contains(be))
                    result.add(be);
            }
        }
        return result;
    }

    public static List<SpeakerBlockEntity> getConfiguredSpeakers(MinecraftServer server) {
        if (server == null)
            return List.of();
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (SpeakerBlockEntity be : ALL) {
            if (be.isRemoved() || be.getBoundStations().isEmpty())
                continue;
            if (be.getLevel() instanceof ServerLevel level && level.getServer() == server)
                result.add(be);
        }
        result.sort((a, b) -> {
            ServerLevel levelA = (ServerLevel) a.getLevel();
            ServerLevel levelB = (ServerLevel) b.getLevel();
            int dimension = levelA.dimension().location().toString()
                .compareTo(levelB.dimension().location().toString());
            return dimension != 0 ? dimension
                : Long.compare(a.getBlockPos().asLong(), b.getBlockPos().asLong());
        });
        return result;
    }

    public static List<SpeakerBlockEntity> getLoadedSpeakers(MinecraftServer server) {
        if (server == null)
            return List.of();
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (SpeakerBlockEntity be : ALL) {
            if (be.isRemoved())
                continue;
            if (be.getLevel() instanceof ServerLevel level && level.getServer() == server)
                result.add(be);
        }
        result.sort((a, b) -> {
            ServerLevel levelA = (ServerLevel) a.getLevel();
            ServerLevel levelB = (ServerLevel) b.getLevel();
            int dimension = levelA.dimension().location().toString()
                .compareTo(levelB.dimension().location().toString());
            return dimension != 0 ? dimension
                : Long.compare(a.getBlockPos().asLong(), b.getBlockPos().asLong());
        });
        return result;
    }

    public static SpeakerBlockEntity findLoaded(MinecraftServer server, ResourceLocation dimension, BlockPos pos) {
        for (SpeakerBlockEntity be : ALL) {
            if (be.isRemoved() || !be.getBlockPos().equals(pos))
                continue;
            if (be.getLevel() instanceof ServerLevel level
                    && level.getServer() == server
                    && level.dimension().location().equals(dimension))
                return be;
        }
        return null;
    }

    public static List<SpeakerBlockEntity> getAllLoaded(ServerLevel level) {
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (SpeakerBlockEntity be : ALL) {
            if (!be.isRemoved() && be.getLevel() == level) {
                result.add(be);
            }
        }
        return result;
    }

    public static void clear() {
        ALL.clear();
        PLAYING.clear();
        BY_STATION.clear();
        playingLevel = null;
        playingTick = Long.MIN_VALUE;
        playingSnapshot = List.of();
    }

    private SpeakerRegistry() {
    }
}
