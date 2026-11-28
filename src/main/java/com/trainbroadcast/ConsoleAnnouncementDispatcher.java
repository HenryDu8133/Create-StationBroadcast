package com.trainbroadcast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 控制台手动播报的公共派发逻辑：把一组 token 推给指定站点的音箱，
 * 并向音箱覆盖范围内的在线玩家下发空间音频包。
 */
public final class ConsoleAnnouncementDispatcher {

    private static final org.slf4j.Logger LOGGER =
        com.mojang.logging.LogUtils.getLogger();

    private static final AtomicLong NEXT_SESSION = new AtomicLong(2_000_000_000L);

    /** @return 实际触发的音箱数量；0 表示没有可用音箱或音频缺失。 */
    public static int play(ServerPlayer operator, List<String> stations, List<String> tokens, String title) {
        return play(operator, stations, tokens, title, 0, false);
    }

    /**
     * @param includeHall 是否包含大厅音箱（大厅音箱只播放进近提示）
     * @return 实际触发的音箱数量；0 表示没有可用音箱或音频缺失。
     */
    public static int play(ServerPlayer operator, List<String> stations, List<String> tokens, String title,
                           boolean includeHall) {
        return play(operator, stations, tokens, title, 0, includeHall);
    }

    /**
     * @param priority    播报优先级（0~3），更高优先级可以打断正在播放的低优先级播报
     * @param includeHall 是否包含大厅音箱（大厅音箱只播放进近提示）
     * @return 实际触发的音箱数量；0 表示没有可用音箱或音频缺失。
     */
    public static int play(ServerPlayer operator, List<String> stations, List<String> tokens, String title,
                           int priority, boolean includeHall) {
        if (operator == null || tokens == null || tokens.isEmpty() || stations.isEmpty())
            return 0;
        // 对齐到音频索引里的实际文件名（车次名带空格/引号等也能命中）
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);

        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        if (audioSources.isEmpty()) {
            LOGGER.debug("TrainBroadcast 手动播报失败: 音频未命中 stations={} tokens={}", stations, tokens);
            com.trainbroadcast.network.UiToastPacket.show(operator,
                "远端音频索引里没有找到对应音频，请先同步音频库", true);
            return 0;
        }
        return playWithSources(operator, stations, tokens, title, audioSources, priority, includeHall);
    }

    /**
     * 用已经解析好的音频地址派发（文本转语音等客户端本地没有的音频用这个入口）。
     */
    public static int playWithSources(ServerPlayer operator, List<String> stations, List<String> tokens,
                                      String title,
                                      Map<String, PlayAnnouncementPacket.AudioSource> audioSources) {
        return playWithSources(operator, stations, tokens, title, audioSources, 0, false);
    }

    /**
     * 用已经解析好的音频地址派发。
     *
     * @param includeHall 是否包含大厅音箱（大厅音箱只播放进近提示）
     */
    public static int playWithSources(ServerPlayer operator, List<String> stations, List<String> tokens,
                                      String title,
                                      Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                      boolean includeHall) {
        return playWithSources(operator, stations, tokens, title, audioSources, 0, includeHall);
    }

    /**
     * 用已经解析好的音频地址派发。
     *
     * @param priority    播报优先级（0~3），更高优先级可以打断正在播放的低优先级播报
     * @param includeHall 是否包含大厅音箱（大厅音箱只播放进近提示）
     */
    public static int playWithSources(ServerPlayer operator, List<String> stations, List<String> tokens,
                                      String title,
                                      Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                      int priority, boolean includeHall) {
        if (operator == null || tokens == null || tokens.isEmpty() || stations.isEmpty()
                || audioSources == null || audioSources.isEmpty())
            return 0;
        if (!(operator.level() instanceof ServerLevel))
            return 0;

        List<SpeakerBlockEntity> speakers = new ArrayList<>();
        List<String> regions = new ArrayList<>(stations);
        if (includeHall && regions.stream().noneMatch(StationDirectory::isHallRegion))
            regions.add(StationDirectory.HALL_REGION);
        // 未点名大厅时，同时绑定站点与大厅的音箱也不参与（大厅只播进近提示）
        boolean hallRequested = regions.stream().anyMatch(StationDirectory::isHallRegion);
        for (String station : regions) {
            if (StationDirectory.isHallRegion(station)) {
                // 大厅已按主机编号分区：用本次覆盖的站点换算出对应的大厅音箱
                addHallSpeakers(speakers, stations);
                continue;
            }
            for (SpeakerBlockEntity speaker : SpeakerRegistry.getSpeakersFor(station)) {
                if (!hallRequested && speaker.isHallSpeaker())
                    continue;
                if (!speakers.contains(speaker))
                    speakers.add(speaker);
            }
        }
        if (speakers.isEmpty()) {
            LOGGER.debug("TrainBroadcast 手动播报失败: 没有在线音箱 stations={} 已绑定={}",
                stations, SpeakerRegistry.getAllLoaded((ServerLevel) operator.level()).stream()
                    .map(SpeakerBlockEntity::getBoundStations).toList());
            com.trainbroadcast.network.UiToastPacket.show(operator,
                "当前站点没有在线音箱，无法播放", true);
            return 0;
        }
        // 正在播放相同或更高优先级内容时不打断它，只跳过该音箱；已停用的音箱同样跳过
        int effectivePriority = com.trainbroadcast.TrainBroadcast.MANUAL_PRIORITY_BASE + Math.max(0, priority);
        List<SpeakerBlockEntity> allowed = new ArrayList<>(speakers.size());
        int muted = 0;
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isMuted()) {
                muted++;
                continue;
            }
            if (speaker.isPlayingAudio() && speaker.getActivePriority() >= effectivePriority)
                continue;
            allowed.add(speaker);
        }
        if (allowed.isEmpty()) {
            com.trainbroadcast.network.UiToastPacket.show(operator,
                muted == speakers.size()
                    ? "目标区域的音箱均已停用，本次已跳过"
                    : "目标区域正在播放相同或更高优先级的广播，本次已跳过", true);
            return 0;
        }
        return dispatch(operator, stations, tokens, title, audioSources, allowed, effectivePriority).speakers();
    }

    /** 一次派发的结果：实际触发的音箱数量和本次会话 id。 */
    public record DispatchResult(int speakers, long session) {
        public static final DispatchResult NONE = new DispatchResult(0, -1);
    }

    /**
     * 空闲自动播放：没有操作者，只要求目标区域的音箱当前空闲。
     *
     * <p>使用最低优先级 0（低于所有真实播报的 1~3），因此列车播报可以随时打断它。
     */
    public static DispatchResult autoPlay(MinecraftServer server, List<String> stations, List<String> tokens,
                                         String title) {
        if (server == null || stations == null || stations.isEmpty()
                || tokens == null || tokens.isEmpty())
            return DispatchResult.NONE;
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);

        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        if (audioSources.isEmpty())
            return DispatchResult.NONE;

        List<SpeakerBlockEntity> speakers = resolveSpeakers(stations);
        if (speakers.isEmpty())
            return DispatchResult.NONE;
        List<SpeakerBlockEntity> allowed = new ArrayList<>(speakers.size());
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isMuted() || speaker.isPlayingAudio())
                continue;
            allowed.add(speaker);
        }
        if (allowed.isEmpty())
            return DispatchResult.NONE;
        return playToSpeakers(server, stations, tokens, title, audioSources, allowed, 0);
    }

    private static List<SpeakerBlockEntity> resolveSpeakers(List<String> stations) {
        List<SpeakerBlockEntity> speakers = new ArrayList<>();
        for (String station : stations) {
            if (StationDirectory.isHallRegion(station)) {
                addHallSpeakers(speakers, stations);
                continue;
            }
            for (SpeakerBlockEntity speaker : SpeakerRegistry.getSpeakersFor(station)) {
                if (!speakers.contains(speaker))
                    speakers.add(speaker);
            }
        }
        return speakers;
    }

    /** 把覆盖站点对应的大厅音箱加入结果（大厅按主机编号分区）。 */
    private static void addHallSpeakers(List<SpeakerBlockEntity> out, List<String> coverage) {
        for (String station : coverage) {
            if (StationDirectory.isHallRegion(station))
                continue;
            for (SpeakerBlockEntity hall : SpeakerRegistry.getHallSpeakersFor(station)) {
                if (!out.contains(hall))
                    out.add(hall);
            }
        }
    }

    private static DispatchResult dispatch(ServerPlayer operator, List<String> stations, List<String> tokens,
                                           String title,
                                           Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                           List<SpeakerBlockEntity> speakers, int priority) {
        return playToSpeakers(operator.server, stations, tokens, title, audioSources, speakers, priority);
    }

    private static DispatchResult playToSpeakers(MinecraftServer server, List<String> stations, List<String> tokens,
                                                 String title,
                                                 Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                                 List<SpeakerBlockEntity> speakers, int priority) {
        if (speakers.isEmpty())
            return DispatchResult.NONE;
        ServerLevel level = speakers.get(0).getLevel() instanceof ServerLevel serverLevel ? serverLevel : null;
        float master = level == null ? 1.0F : BroadcastHostRegistry.masterVolumeFor(level, stations.get(0));
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * master;
        long session = NEXT_SESSION.incrementAndGet();
        long startTime = System.currentTimeMillis();
        for (SpeakerBlockEntity speaker : speakers) {
            speaker.triggerPlaying();
            speaker.setActivePlayback(session, tokens, title, stations.get(0), audioSources, startTime,
                baseVolume * speaker.getVolume(), priority);
        }

        // 每位听众每场播报只用离自己最近的那只音箱开一个声源：
        // 重叠区域不会出现两份相同音频，走路换音箱时客户端只移动声源、不重播。
        java.util.Set<java.util.UUID> listeners = new java.util.HashSet<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            SpeakerBlockEntity nearest = null;
            double bestDistance = Double.MAX_VALUE;
            for (SpeakerBlockEntity speaker : speakers) {
                if (speaker.getLevel() != player.level())
                    continue;
                if (speaker.hearingFactor(player.getX(), player.getY(), player.getZ()) <= 0.0F)
                    continue;
                double distance = speaker.distanceSq(player.getX(), player.getY(), player.getZ());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    nearest = speaker;
                }
            }
            if (nearest == null)
                continue;
            BlockPos pos = nearest.getBlockPos();
            float volume = baseVolume * nearest.getVolume();
            PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                session, tokens, title, stations.get(0), volume,
                TrainBroadcastConfig.PITCH.get().floatValue(), priority,
                true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 0.0F, audioSources, pos));
            listeners.add(player.getUUID());
        }

        String summary = title + "（" + speakers.size() + " 个音箱 / " + listeners.size() + " 位听众）";
        for (String station : stations)
            BroadcastLog.add(station, summary);
        return new DispatchResult(speakers.size(), session);
    }

    private ConsoleAnnouncementDispatcher() {
    }
}
