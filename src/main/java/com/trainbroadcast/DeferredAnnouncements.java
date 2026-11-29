package com.trainbroadcast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.server.level.ServerLevel;

public final class DeferredAnnouncements {

    private static final int MAX_RECORDS = 64;

    public record Record(long session, String station, String title, List<String> tokens,
                         Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                         int priority, long startMs, long expireMs, boolean hallAllowed) {

        boolean expired(long now) {
            return now >= expireMs;
        }
    }

    private static final List<Record> RECORDS = new ArrayList<>();

    public static synchronized void add(long session, String station, String title, List<String> tokens,
                                        Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                        int priority, long startMs, long expireMs, boolean hallAllowed) {
        if (station == null || station.isBlank() || tokens == null || tokens.isEmpty()
                || audioSources == null || audioSources.isEmpty())
            return;
        long now = System.currentTimeMillis();
        RECORDS.removeIf(record -> record.expired(now));
        while (RECORDS.size() >= MAX_RECORDS)
            RECORDS.remove(0);
        RECORDS.add(new Record(session, station, title == null ? "" : title, List.copyOf(tokens),
            Map.copyOf(audioSources), priority, startMs, expireMs, hallAllowed));
    }

    public static synchronized void adopt(SpeakerBlockEntity speaker) {
        if (speaker == null || speaker.isMuted() || speaker.isPlayingAudio())
            return;
        if (speaker.getPendingPlaybackCount() > 0)
            return;
        if (!(speaker.getLevel() instanceof ServerLevel level))
            return;
        long now = System.currentTimeMillis();
        Record best = null;
        for (Record record : RECORDS) {
            if (record.expired(now) || !matches(record, speaker))
                continue;
            if (best == null || record.priority() > best.priority()
                    || (record.priority() == best.priority() && record.startMs() > best.startMs()))
                best = record;
        }
        if (best == null)
            return;

        float master = BroadcastHostRegistry.masterVolumeFor(level, best.station());
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * master;
        speaker.triggerPlaying();
        // 用补播开始时间重新计时，避免沿用旧 startMs 导致时长被判定为已过期
        speaker.setActivePlayback(best.session(), best.tokens(), best.title(), best.station(),
            best.audioSources(), now, baseVolume * speaker.getVolume(), best.priority());
    }

    private static boolean matches(Record record, SpeakerBlockEntity speaker) {
        if (speaker.isHallSpeaker()) {
            if (!record.hallAllowed())
                return false;
            String station = record.station().toLowerCase(Locale.ROOT);
            for (String bound : speaker.getBoundStations()) {
                String hallId = StationDirectory.hallStationId(bound);
                if (!hallId.isEmpty() && station.contains(hallId.toLowerCase(Locale.ROOT)))
                    return true;
            }
            return false;
        }
        for (String bound : speaker.getBoundStations()) {
            if (bound.equalsIgnoreCase(record.station()))
                return true;
        }
        return false;
    }

    public static synchronized void clear() {
        RECORDS.clear();
    }

    private DeferredAnnouncements() {
    }
}
