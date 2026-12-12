package com.trainbroadcast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;
import com.trainbroadcast.network.BgmStopPacket;
import com.trainbroadcast.network.BgmSyncPacket;
import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 站内背景音乐（BGM）服务端调度器。
 * <p>BGM 只在大厅音箱播放，走独立于播报的音频通道；服务端负责把某个站点当前的
 * BGM 配置（曲目列表、播放顺序、单曲倍率、大厅音箱位置与音量）推送给附近玩家，
 * 客户端据此循环播放并在播报期间自动压低音量。</p>
 * <p>为避免每秒重复下发大包，只有玩家可感知状态发生变化时才推送完整包；
 * 玩家离开大厅范围时下发一个轻量的停止包。</p>
 */
public final class BgmManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int CHECK_INTERVAL_TICKS = 20;

    private static final Map<UUID, PlayerBgm> PLAYER_STATE = new HashMap<>();
    /** 当前标记为“正在播放 BGM”的大厅音箱，每拍与活动站点做差集同步。 */
    private static final Set<SpeakerBlockEntity> BGM_PLAYING = new HashSet<>();
    /** 各站点 BGM 持续流的起始时刻：流不受玩家进出影响，持续往前走。 */
    private static final Map<String, Long> STREAM_START = new HashMap<>();
    /** 用于检测站点 BGM 内容变化（曲目/模式），变化时重置该站的流起点。 */
    private static final Map<String, String> STREAM_KEY = new HashMap<>();
    private static int tickCounter;

    private record PlayerBgm(String stationId, String signature) {}

    private record StationBgm(String stationId, int mode, int duckPercent,
                              List<BgmSyncPacket.Entry> entries,
                              Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                              List<SpeakerBlockEntity> hallSpeakers, long startMs) {}

    public static void onServerTick(ServerTickEvent.Post event) {
        try {
            MinecraftServer server = event.getServer();
            if (server == null)
                return;
            if (++tickCounter < CHECK_INTERVAL_TICKS)
                return;
            tickCounter = 0;

            Map<String, StationBgm> active = collectActiveStations(server);
            applySpeakerBgmFlags(active);
            pruneStreams(active);
            if (active.isEmpty()) {
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    if (PLAYER_STATE.remove(player.getUUID()) != null)
                        PacketDistributor.sendToPlayer(player, new BgmStopPacket());
                }
                return;
            }
            for (ServerPlayer player : server.getPlayerList().getPlayers())
                updatePlayer(player, active);
        } catch (Throwable t) {
            LOGGER.error("TrainBroadcast BGM tick failed, skipping this tick", t);
        }
    }

    private static Map<String, StationBgm> collectActiveStations(MinecraftServer server) {
        Map<String, StationBgm> active = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        for (BroadcastConsoleBlockEntity console : BroadcastConsoleRegistry.allLoaded(server)) {
            String stationId = console.getStationId();
            if (stationId == null || stationId.isBlank())
                continue;
            stationId = stationId.trim();
            if (active.containsKey(stationId))
                continue;
            BroadcastHostProfileManager.HostProfile profile =
                BroadcastHostProfileManager.INSTANCE.getProfile(stationId);
            if (profile == null || !profile.bgmEnabled)
                continue;
            List<BgmSyncPacket.Entry> entries = playableEntries(profile.bgmEntries);
            if (entries.isEmpty())
                continue;
            List<SpeakerBlockEntity> hallSpeakers = SpeakerRegistry.getHallSpeakersFor(stationId);
            if (hallSpeakers.isEmpty())
                continue;
            active.put(stationId, new StationBgm(stationId, profile.bgmMode, profile.bgmDuckPercent,
                entries, resolveAudioSources(entries), hallSpeakers, streamStart(stationId, profile.bgmMode, entries, now)));
        }
        return active;
    }

    /**
     * 返回该站点 BGM 持续流的起始时刻。曲目列表或播放模式变化时重置，否则沿用既有起点，
     * 使流在玩家进出区域时保持连续。
     */
    private static long streamStart(String stationId, int mode, List<BgmSyncPacket.Entry> entries, long now) {
        StringBuilder key = new StringBuilder(64);
        key.append(mode);
        for (BgmSyncPacket.Entry entry : entries)
            key.append('|').append(entry.token()).append(':').append(entry.volumePercent());
        String signature = key.toString();
        Long start = STREAM_START.get(stationId);
        if (start == null || !signature.equals(STREAM_KEY.get(stationId))) {
            start = now;
            STREAM_START.put(stationId, start);
            STREAM_KEY.put(stationId, signature);
        }
        return start;
    }

    /** 丢弃已不再存在的站点流状态，避免 BGM 关闭后旧起点残留。 */
    private static void pruneStreams(Map<String, StationBgm> active) {
        STREAM_START.keySet().removeIf(stationId -> !active.containsKey(stationId));
        STREAM_KEY.keySet().removeIf(stationId -> !active.containsKey(stationId));
    }

    /** 把“正在播放 BGM”的标记同步到各站点大厅音箱，供调音台/拓扑/主机等状态显示使用。 */
    private static void applySpeakerBgmFlags(Map<String, StationBgm> active) {
        Set<SpeakerBlockEntity> next = new HashSet<>();
        for (StationBgm station : active.values())
            next.addAll(station.hallSpeakers());
        for (SpeakerBlockEntity speaker : BGM_PLAYING)
            if (!next.contains(speaker))
                speaker.setBgmPlaying(false);
        for (SpeakerBlockEntity speaker : next)
            speaker.setBgmPlaying(true);
        BGM_PLAYING.clear();
        BGM_PLAYING.addAll(next);
    }

    private static void updatePlayer(ServerPlayer player, Map<String, StationBgm> active) {
        if (!(player.level() instanceof ServerLevel level))
            return;
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();

        StationBgm bestStation = null;
        SpeakerBlockEntity bestSpeaker = null;
        double bestDistance = Double.MAX_VALUE;
        for (StationBgm station : active.values()) {
            for (SpeakerBlockEntity speaker : station.hallSpeakers()) {
                if (speaker.getLevel() != level || speaker.isMuted())
                    continue;
                if (speaker.hearingFactor(px, py, pz) <= 0.0F)
                    continue;
                double distance = speaker.distanceSq(px, py, pz);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    bestSpeaker = speaker;
                    bestStation = station;
                }
            }
        }

        UUID id = player.getUUID();
        if (bestStation == null || bestSpeaker == null) {
            if (PLAYER_STATE.remove(id) != null)
                PacketDistributor.sendToPlayer(player, new BgmStopPacket());
            return;
        }

        BlockPos pos = bestSpeaker.getBlockPos();
        String signature = signature(bestStation, bestSpeaker, pos);
        PlayerBgm previous = PLAYER_STATE.get(id);
        if (previous != null && previous.signature().equals(signature))
            return;

        PLAYER_STATE.put(id, new PlayerBgm(bestStation.stationId(), signature));
        float elapsedSeconds = Math.max(0.0F, (System.currentTimeMillis() - bestStation.startMs()) / 1000.0F);
        PacketDistributor.sendToPlayer(player, new BgmSyncPacket(
            bestStation.stationId(), bestStation.mode(), bestStation.duckPercent(),
            bestSpeaker.getVolume(),
            pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
            (float) SpeakerBlockEntity.rangeRadius(), elapsedSeconds,
            bestStation.entries(), bestStation.audioSources()));
    }

    private static String signature(StationBgm station, SpeakerBlockEntity speaker, BlockPos pos) {
        StringBuilder builder = new StringBuilder(128);
        builder.append(station.stationId()).append('|')
            .append(station.mode()).append('|')
            .append(station.duckPercent()).append('|')
            .append(speaker.getVolume()).append('|')
            .append(pos.asLong());
        for (BgmSyncPacket.Entry entry : station.entries())
            builder.append('|').append(entry.token()).append(':').append(entry.volumePercent());
        return builder.toString();
    }

    private static List<BgmSyncPacket.Entry> playableEntries(List<BroadcastHostProfileManager.BgmEntry> all) {
        List<BgmSyncPacket.Entry> result = new ArrayList<>();
        if (all == null)
            return result;
        for (BroadcastHostProfileManager.BgmEntry entry : all) {
            if (entry == null || !entry.enabled)
                continue;
            if (entry.token == null || entry.token.isBlank())
                continue;
            result.add(new BgmSyncPacket.Entry(entry.token,
                BroadcastHostProfileManager.clampBgmVolumePercent(entry.volumePercent)));
        }
        return result;
    }

    private static Map<String, PlayAnnouncementPacket.AudioSource> resolveAudioSources(
            List<BgmSyncPacket.Entry> entries) {
        List<String> tokens = new ArrayList<>(entries.size());
        for (BgmSyncPacket.Entry entry : entries)
            tokens.add(entry.token());
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);
        Map<String, PlayAnnouncementPacket.AudioSource> sources = new LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            sources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        return sources;
    }

    public static void forget(UUID playerId) {
        if (playerId != null)
            PLAYER_STATE.remove(playerId);
    }

    public static void clear() {
        PLAYER_STATE.clear();
        for (SpeakerBlockEntity speaker : BGM_PLAYING)
            speaker.setBgmPlaying(false);
        BGM_PLAYING.clear();
        STREAM_START.clear();
        STREAM_KEY.clear();
        tickCounter = 0;
    }

    private BgmManager() {
    }
}
