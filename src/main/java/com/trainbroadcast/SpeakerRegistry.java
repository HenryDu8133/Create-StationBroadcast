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

/**
 * Server-side index of loaded speakers keyed by bound station name, so the
 * announcement detector can look up which speakers should relay a given
 * station's announcement without scanning every block entity each tick.
 */
public final class SpeakerRegistry {

    private static final Map<String, Set<SpeakerBlockEntity>> BY_STATION = new HashMap<>();
    private static final Set<SpeakerBlockEntity> ALL = new HashSet<>();
    /**
     * 正在播放的音箱。玩家收听检测 / 主机指示灯只需要看这一小撮，
     * 不用每 5 tick 把全部已加载音箱扫一遍（大型铁路地图上音箱数量会很多）。
     */
    private static final Set<SpeakerBlockEntity> PLAYING =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 同一个游戏刻内复用同一份“正在播放”列表，避免每位玩家各扫一遍。 */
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

    /** 开始播放 / 结束播放时维护“正在播放”索引（由音箱方块实体调用）。 */
    public static void markPlaying(SpeakerBlockEntity be) {
        PLAYING.add(be);
    }

    public static void markIdle(SpeakerBlockEntity be) {
        PLAYING.remove(be);
    }

    /** 指定维度中正在播放的音箱（含时间到期但尚未清理的会被 isPlayingAudio 过滤掉）。 */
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

    /** 本服务器所有维度中正在播放的音箱。 */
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

    /** Re-indexes a speaker after its binding list changes. */
    public static void refresh(SpeakerBlockEntity be) {
        for (Set<SpeakerBlockEntity> set : BY_STATION.values())
            set.remove(be);
        index(be);
    }

    private static void index(SpeakerBlockEntity be) {
        for (String station : be.getBoundStations())
            BY_STATION.computeIfAbsent(station, k -> new HashSet<>()).add(be);
    }

    /** Live, server-side speakers bound to the given station name. */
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

    /**
     * 「大厅」按主机编号分区后的音箱：只返回分区编号出现在给定站点名里的大厅音箱。
     *
     * <p>例如站点名 {@code CK-01 深圳站} 只会命中 {@code 大厅@CK-01}，不会再串到别站大厅。
     */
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

    /** All configured speakers currently loaded in any dimension of this server. */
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

    /** All loaded speakers currently present on this server, including unbound ones. */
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

    /** Finds a registered speaker without loading its chunk. */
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

    /** 服务器停止时清空全部索引，避免跨存档残留旧方块实体引用。 */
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
