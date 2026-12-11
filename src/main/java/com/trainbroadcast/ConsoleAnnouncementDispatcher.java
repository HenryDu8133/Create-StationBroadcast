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
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.PacketDistributor;

public final class ConsoleAnnouncementDispatcher {

    private static final org.slf4j.Logger LOGGER =
        com.mojang.logging.LogUtils.getLogger();

    private static final AtomicLong NEXT_SESSION = new AtomicLong(2_000_000_000L);

    public static int play(ServerPlayer operator, List<String> stations, List<String> tokens, String title) {
        return play(operator, stations, tokens, title, 0, false);
    }

    public static int play(ServerPlayer operator, List<String> stations, List<String> tokens, String title,
                           boolean includeHall) {
        return play(operator, stations, tokens, title, 0, includeHall);
    }

    public static int play(ServerPlayer operator, List<String> stations, List<String> tokens, String title,
                           int priority, boolean includeHall) {
        if (operator == null || tokens == null || tokens.isEmpty() || stations.isEmpty())
            return 0;
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);

        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        if (audioSources.isEmpty()) {
            LOGGER.debug("TrainBroadcast manual announce failed: no audio matched stations={} tokens={}", stations, tokens);
            com.trainbroadcast.network.UiToastPacket.show(operator,
                Component.translatable("create_stationbroadcast.status.no_audio"), true);
            return 0;
        }
        return playWithSources(operator, stations, tokens, title, audioSources, priority, includeHall);
    }

    public static int playWithSources(ServerPlayer operator, List<String> stations, List<String> tokens,
                                      String title,
                                      Map<String, PlayAnnouncementPacket.AudioSource> audioSources) {
        return playWithSources(operator, stations, tokens, title, audioSources, 0, false);
    }

    public static int playWithSources(ServerPlayer operator, List<String> stations, List<String> tokens,
                                      String title,
                                      Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                      boolean includeHall) {
        return playWithSources(operator, stations, tokens, title, audioSources, 0, includeHall);
    }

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
        boolean hallRequested = regions.stream().anyMatch(StationDirectory::isHallRegion);
        for (String station : regions) {
            if (StationDirectory.isHallRegion(station)) {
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
            LOGGER.debug("TrainBroadcast manual announce failed: no online speakers stations={} bound={}",
                stations, SpeakerRegistry.getAllLoaded((ServerLevel) operator.level()).stream()
                    .map(SpeakerBlockEntity::getBoundStations).toList());
            com.trainbroadcast.network.UiToastPacket.show(operator,
                Component.translatable("create_stationbroadcast.status.no_speakers"), true);
            return 0;
        }
        int effectivePriority = com.trainbroadcast.TrainBroadcast.MANUAL_PRIORITY_BASE + Math.max(0, priority);
        float master = 1.0F;
        if (speakers.get(0).getLevel() instanceof ServerLevel level)
            master = BroadcastHostRegistry.masterVolumeFor(level, stations.get(0));
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * master;
        long queueSession = NEXT_SESSION.incrementAndGet();

        List<SpeakerBlockEntity> allowed = new ArrayList<>(speakers.size());
        int muted = 0;
        boolean equalBusy = false;
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isMuted()) {
                muted++;
                continue;
            }
            int busyPriority = speaker.isPlayingAudio()
                ? speaker.getActivePriority() : speaker.getPendingPlaybackPriority();
            if (busyPriority == effectivePriority) {
                equalBusy = true;
                break;
            }
        }
        if (equalBusy) {
            int queued = 0;
            for (SpeakerBlockEntity speaker : speakers) {
                if (speaker.isMuted())
                    continue;
                int busyPriority = speaker.isPlayingAudio()
                    ? speaker.getActivePriority() : speaker.getPendingPlaybackPriority();
                if (busyPriority > effectivePriority)
                    continue;
                if (speaker.enqueuePlayback(queueSession, tokens, title, stations.get(0), audioSources,
                        baseVolume * speaker.getVolume(), effectivePriority))
                    queued++;
            }
            if (queued > 0)
                return queued;
            com.trainbroadcast.network.UiToastPacket.show(operator,
                Component.translatable("create_stationbroadcast.status.queue_full"), true);
            return 0;
        }

        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isMuted())
                continue;
            int busyPriority = speaker.isPlayingAudio()
                ? speaker.getActivePriority() : speaker.getPendingPlaybackPriority();
            if (busyPriority > effectivePriority)
                continue;
            allowed.add(speaker);
        }
        if (allowed.isEmpty()) {
            com.trainbroadcast.network.UiToastPacket.show(operator,
                muted == speakers.size()
                    ? Component.translatable("create_stationbroadcast.status.speakers_disabled")
                    : Component.translatable("create_stationbroadcast.status.blocked_higher_priority"), true);
            return 0;
        }
        return dispatch(operator, stations, tokens, title, audioSources, allowed, effectivePriority).speakers();
    }

    public record DispatchResult(int speakers, long session) {
        public static final DispatchResult NONE = new DispatchResult(0, -1);
    }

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
        speakers = SpeakerRegistry.limitTargets(speakers);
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
                true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 0.0F,
                (float) SpeakerBlockEntity.rangeRadius(), audioSources, pos));
            listeners.add(player.getUUID());
        }

        Component summary = Component.translatable("create_stationbroadcast.log.manual",
            title, speakers.size(), listeners.size());
        for (String station : stations)
            BroadcastLog.add(station, summary);
        return new DispatchResult(speakers.size(), session);
    }

    private ConsoleAnnouncementDispatcher() {
    }
}
