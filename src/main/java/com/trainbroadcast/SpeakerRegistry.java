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
    /** 维度 + 坐标 → 音箱，用于快速定位（避免每次全量扫描）。 */
    private static final Map<String, SpeakerBlockEntity> BY_POSITION = new HashMap<>();
    private static final Set<SpeakerBlockEntity> PLAYING =
        java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 正在播报的音箱 → 其 activeSession，便于在会话切换/停止时精确清理索引。 */
    private static final Map<SpeakerBlockEntity, Long> PLAYING_SESSION_OF = new HashMap<>();
    /** activeSession → 正在播报的音箱，避免“播报结束”时全量扫描。 */
    private static final Map<Long, Set<SpeakerBlockEntity>> PLAYING_BY_SESSION = new HashMap<>();
    /** 正在播报的音箱 → 其所在空间格子 key，用于按玩家位置邻近查询。 */
    private static final Map<SpeakerBlockEntity, String> PLAYING_CELL_OF = new HashMap<>();
    /** 维度 + 空间格子 → 正在播报的音箱。 */
    private static final Map<String, Set<SpeakerBlockEntity>> PLAYING_BY_CELL = new HashMap<>();
    /** 空间格子边长 = 2^4 = 16 格（与区块对齐）。 */
    private static final int CELL_SHIFT = 4;

    private static ServerLevel playingLevel;
    private static long playingTick = Long.MIN_VALUE;
    private static List<SpeakerBlockEntity> playingSnapshot = List.of();

    public static void register(SpeakerBlockEntity be) {
        ALL.add(be);
        index(be);
        indexPosition(be);
    }

    public static void unregister(SpeakerBlockEntity be) {
        ALL.remove(be);
        markIdle(be);
        removeFromStationIndex(be);
        if (be.getLevel() instanceof ServerLevel level)
            BY_POSITION.remove(positionKey(level.dimension().location(), be.getBlockPos()), be);
    }

    public static void markPlaying(SpeakerBlockEntity be, long session) {
        PLAYING.add(be);
        Long previous = PLAYING_SESSION_OF.put(be, session);
        if (previous != null && previous != session)
            unindexSession(previous, be);
        PLAYING_BY_SESSION.computeIfAbsent(session, k -> new HashSet<>()).add(be);
        unindexCell(be);
        indexCell(be);
    }

    public static void markIdle(SpeakerBlockEntity be) {
        PLAYING.remove(be);
        Long previous = PLAYING_SESSION_OF.remove(be);
        if (previous != null)
            unindexSession(previous, be);
        unindexCell(be);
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

    /**
     * 返回某玩家周围可能听到的音箱：只遍历覆盖 {@code radius} 的范围内的空间格子，
     * 结果始终是全量列表的子集，因此不会改变听觉判定结果。
     * 当需要遍历的格子数已不少于全量时，直接回退为全量，保证不会比原实现更慢。
     */
    public static List<SpeakerBlockEntity> getPlayingNear(ServerLevel level, double centerX, double centerZ,
                                                         double radius) {
        List<SpeakerBlockEntity> all = getPlaying(level);
        if (all.isEmpty() || radius <= 0.0)
            return all;
        int minCx = (int) Math.floor(centerX - radius) >> CELL_SHIFT;
        int maxCx = (int) Math.floor(centerX + radius) >> CELL_SHIFT;
        int minCz = (int) Math.floor(centerZ - radius) >> CELL_SHIFT;
        int maxCz = (int) Math.floor(centerZ + radius) >> CELL_SHIFT;
        long cells = (long) (maxCx - minCx + 1) * (maxCz - minCz + 1);
        if (cells >= all.size())
            return all;
        ResourceLocation dimension = level.dimension().location();
        List<SpeakerBlockEntity> result = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                Set<SpeakerBlockEntity> set = PLAYING_BY_CELL.get(cellKey(dimension, cx, cz));
                if (set == null)
                    continue;
                for (SpeakerBlockEntity be : set) {
                    if (!be.isRemoved() && be.getLevel() == level && be.isPlayingAudio())
                        result.add(be);
                }
            }
        }
        return result;
    }

    /** 返回某个 activeSession 当前正在播报的音箱（避免“播报结束”时全量扫描）。 */
    public static List<SpeakerBlockEntity> getPlayingForSession(long session) {
        Set<SpeakerBlockEntity> set = PLAYING_BY_SESSION.get(session);
        if (set == null || set.isEmpty())
            return List.of();
        List<SpeakerBlockEntity> result = new ArrayList<>(set.size());
        for (SpeakerBlockEntity be : set) {
            if (!be.isRemoved() && be.getActiveSession() == session)
                result.add(be);
        }
        return result;
    }

    /**
     * 按配置上限裁剪单次播报的目标音箱列表；0 表示不限制。
     * 仅在音箱数量极大时用于限制一次性触发的音箱数量，默认不改变任何行为。
     */
    public static List<SpeakerBlockEntity> limitTargets(List<SpeakerBlockEntity> speakers) {
        int cap = TrainBroadcastConfig.SPEAKER_MAX_PER_ANNOUNCEMENT.get();
        if (cap <= 0 || speakers.size() <= cap)
            return speakers;
        return new ArrayList<>(speakers.subList(0, cap));
    }

    private static void unindexSession(long session, SpeakerBlockEntity be) {
        Set<SpeakerBlockEntity> set = PLAYING_BY_SESSION.get(session);
        if (set == null)
            return;
        set.remove(be);
        if (set.isEmpty())
            PLAYING_BY_SESSION.remove(session);
    }

    private static void indexCell(SpeakerBlockEntity be) {
        String key = cellKey(be);
        if (key == null)
            return;
        PLAYING_CELL_OF.put(be, key);
        PLAYING_BY_CELL.computeIfAbsent(key, k -> new HashSet<>()).add(be);
    }

    private static void unindexCell(SpeakerBlockEntity be) {
        String key = PLAYING_CELL_OF.remove(be);
        if (key == null)
            return;
        Set<SpeakerBlockEntity> set = PLAYING_BY_CELL.get(key);
        if (set == null)
            return;
        set.remove(be);
        if (set.isEmpty())
            PLAYING_BY_CELL.remove(key);
    }

    private static String cellKey(SpeakerBlockEntity be) {
        if (!(be.getLevel() instanceof ServerLevel level))
            return null;
        BlockPos pos = be.getBlockPos();
        return cellKey(level.dimension().location(), pos.getX() >> CELL_SHIFT, pos.getZ() >> CELL_SHIFT);
    }

    private static String cellKey(ResourceLocation dimension, int cellX, int cellZ) {
        return dimension + "|" + cellX + "|" + cellZ;
    }

    public static void refresh(SpeakerBlockEntity be) {
        removeFromStationIndex(be);
        index(be);
        indexPosition(be);
    }

    private static void removeFromStationIndex(SpeakerBlockEntity be) {
        java.util.Iterator<Map.Entry<String, Set<SpeakerBlockEntity>>> it = BY_STATION.entrySet().iterator();
        while (it.hasNext()) {
            Set<SpeakerBlockEntity> set = it.next().getValue();
            set.remove(be);
            if (set.isEmpty())
                it.remove();
        }
    }

    private static void indexPosition(SpeakerBlockEntity be) {
        if (be.getLevel() instanceof ServerLevel level)
            BY_POSITION.put(positionKey(level.dimension().location(), be.getBlockPos()), be);
    }

    private static String positionKey(ResourceLocation dimension, BlockPos pos) {
        return dimension + "|" + pos.asLong();
    }

    private static void index(SpeakerBlockEntity be) {
        for (String station : be.getBoundStations())
            BY_STATION.computeIfAbsent(stationKey(station), k -> new HashSet<>()).add(be);
    }

    /** 站点名索引键：忽略大小写，避免音箱绑定名与 Create 站点名大小写不一致时漏找。 */
    private static String stationKey(String station) {
        return station == null ? "" : station.toLowerCase(java.util.Locale.ROOT);
    }

    public static List<SpeakerBlockEntity> getSpeakersFor(String stationName) {
        if (stationName == null || stationName.isBlank())
            return List.of();
        Set<SpeakerBlockEntity> set = BY_STATION.get(stationKey(stationName));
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
        Set<SpeakerBlockEntity> result = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, Set<SpeakerBlockEntity>> entry : BY_STATION.entrySet()) {
            String hostId = StationDirectory.hallStationId(entry.getKey());
            if (hostId.isEmpty() || !lower.contains(hostId.toLowerCase(java.util.Locale.ROOT)))
                continue;
            for (SpeakerBlockEntity be : entry.getValue()) {
                if (!be.isRemoved() && be.getLevel() != null && !be.getLevel().isClientSide)
                    result.add(be);
            }
        }
        return new ArrayList<>(result);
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
        if (server == null || dimension == null || pos == null)
            return null;
        SpeakerBlockEntity indexed = BY_POSITION.get(positionKey(dimension, pos));
        if (matches(indexed, server, dimension, pos))
            return indexed;
        for (SpeakerBlockEntity be : ALL) {
            if (matches(be, server, dimension, pos))
                return be;
        }
        return null;
    }

    private static boolean matches(SpeakerBlockEntity be, MinecraftServer server,
                                   ResourceLocation dimension, BlockPos pos) {
        if (be == null || be.isRemoved() || !be.getBlockPos().equals(pos))
            return false;
        return be.getLevel() instanceof ServerLevel level
            && level.getServer() == server
            && level.dimension().location().equals(dimension);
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
        PLAYING_SESSION_OF.clear();
        PLAYING_BY_SESSION.clear();
        PLAYING_CELL_OF.clear();
        PLAYING_BY_CELL.clear();
        BY_STATION.clear();
        BY_POSITION.clear();
        playingLevel = null;
        playingTick = Long.MIN_VALUE;
        playingSnapshot = List.of();
    }

    private SpeakerRegistry() {
    }
}
