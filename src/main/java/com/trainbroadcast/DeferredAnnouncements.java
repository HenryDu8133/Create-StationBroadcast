package com.trainbroadcast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.server.level.ServerLevel;

/**
 * 无人区域播报的「待补播」登记。
 *
 * <p>站点音箱所在的区块可能因为附近没有玩家而没有加载，此时服务端既扫不到这些
 * 音箱，也无法把播放状态存进方块实体。为了让“播放途中有人进入该区域还能接着听”，
 * 每次自动播报都会在这里登记一条带起始时间的记录；等音箱的区块被加载（有人靠近）
 * 时，{@link SpeakerBlockEntity} 会按记录里的原始起始时间接上播放，玩家听到的
 * 就是当前进度而不是从头开始。
 *
 * <p>记录在预计时长结束后自动失效，避免很久以后进入的人听到早已播完的内容。
 */
public final class DeferredAnnouncements {

    /** 同时保留的最大记录数，防止长期运行后无限增长。 */
    private static final int MAX_RECORDS = 64;

    /**
     * @param startMs     播报开始时间（{@link System#currentTimeMillis()}）
     * @param expireMs    该时间之后不再补播
     * @param hallAllowed 这次播报是否允许大厅音箱接播（只有进近播报允许）
     */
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

    /**
     * 音箱刚加载时调用：若它正处于某场播报的时间窗口内，就按原进度接上播放。
     *
     * <p>同一只会匹配多条记录时取优先级最高的一条（同一优先级取最新的一条），
     * 与“高优先级播报可以打断低优先级”的派发规则保持一致。
     */
    public static synchronized void adopt(SpeakerBlockEntity speaker) {
        if (speaker == null || speaker.isMuted() || speaker.isPlayingAudio())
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
        speaker.setActivePlayback(best.session(), best.tokens(), best.title(), best.station(),
            best.audioSources(), best.startMs(), baseVolume * speaker.getVolume(), best.priority());
    }

    /** 该音箱是否属于这条记录的播报区域（大厅按主机编号匹配，其余按站点名匹配）。 */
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
