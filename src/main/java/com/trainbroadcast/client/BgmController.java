package com.trainbroadcast.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.network.BgmSyncPacket;
import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.client.Minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 站内背景音乐（BGM）客户端播放器。
 * <p>BGM 走独立于播报的音频通道：服务端仅在大厅音箱状态变化时下发 {@link BgmSyncPacket}，
 * 客户端据此循环播放播放列表，并在进站预告/延误等播报响起时自动压低音量、结束后平滑恢复。</p>
 * <p>播放顺序由服务端下发的模式决定：顺序循环 / 随机 / 单曲循环。</p>
 */
@OnlyIn(Dist.CLIENT)
public final class BgmController {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int EOF_TAIL_GRACE_TICKS = 20;
    private static final int MAX_EOF_WAIT_TICKS = 20 * 10;
    /** 单曲无法开流时最多等待的 tick 数（约 30 秒），超时后跳到下一首。 */
    private static final int MAX_STALL_TICKS = 20 * 30;
    /** 广播响起/结束时，每 tick 音量变化步长，用于平滑过渡。 */
    private static final float DUCK_STEP = 0.08F;

    private static final int MODE_SHUFFLE = 1;
    private static final int MODE_SINGLE = 2;

    private static String stationId = "";
    private static String entriesKey = "";
    private static int mode;
    private static int duckPercent = 100;
    private static float speakerVolume = 1.0F;
    private static double posX;
    private static double posY;
    private static double posZ;
    private static float rangeRadius;

    private static List<Entry> entries = List.of();
    private static Map<String, PlayAnnouncementPacket.AudioSource> audioSources = Map.of();

    private static int[] order = new int[0];
    private static int orderPos = -1;
    private static int playIndex = -1;
    /** 当前播放列表已循环的圈数，用于按站点确定性重排（随机模式）并与服务端流进度对齐。 */
    private static int cycle;
    /** 接入站内持续流时，当前曲目需要跳过的秒数；仅对下一首生效。 */
    private static float startOffsetSeconds;

    private static AnnouncementSoundInstance instance;
    private static int eofTailTicks = -1;
    private static int eofWaitTicks;
    private static int stallTicks;
    private static float duckFactor = 1.0F;

    private record Entry(String token, int volumePercent) {}

    private BgmController() {}

    public static synchronized void apply(BgmSyncPacket packet) {
        if (packet == null)
            return;
        List<Entry> incoming = new ArrayList<>(packet.entries().size());
        for (BgmSyncPacket.Entry entry : packet.entries())
            incoming.add(new Entry(entry.token(), entry.volumePercent()));

        String key = joinTokens(incoming);
        boolean restart = !packet.stationId().equals(stationId) || !key.equals(entriesKey);
        boolean modeChanged = packet.mode() != mode;

        stationId = packet.stationId();
        mode = packet.mode();
        duckPercent = Math.max(0, Math.min(100, packet.duckPercent()));
        speakerVolume = packet.speakerVolume();
        posX = packet.x();
        posY = packet.y();
        posZ = packet.z();
        rangeRadius = packet.rangeRadius();
        entries = List.copyOf(incoming);
        entriesKey = key;
        audioSources = packet.audioSources();

        if (entries.isEmpty()) {
            stopCurrent();
            playIndex = -1;
            order = new int[0];
            orderPos = -1;
            return;
        }

        if (restart) {
            stopCurrent();
            cycle = 0;
            rebuildOrder();
            seekTo(packet.elapsedSeconds());
            stallTicks = 0;
        } else if (modeChanged) {
            rebuildOrder();
            orderPos = -1;
            if (playIndex >= entries.size())
                playIndex = 0;
        }

        // 最近大厅音箱变化时，把正在播放的声音移动到新音箱位置，
        // 否则新增/更换大厅音箱后当前曲目仍从旧音箱发声，新音箱听起来没有播放。
        if (instance != null)
            instance.moveTo(posX, posY, posZ);
    }

    public static synchronized void stop() {
        stopCurrent();
        stationId = "";
        entriesKey = "";
        entries = List.of();
        audioSources = Map.of();
        order = new int[0];
        orderPos = -1;
        playIndex = -1;
        cycle = 0;
        startOffsetSeconds = 0.0F;
        eofTailTicks = -1;
        eofWaitTicks = 0;
        stallTicks = 0;
        duckFactor = 1.0F;
    }

    /** 本地玩家当前正在收听的 BGM 所属站点编号；未播放时返回空串。 */
    public static synchronized String currentStation() {
        return instance == null ? "" : stationId;
    }

    /** 本地玩家当前正在收听的 BGM 曲目 token；未播放时返回空串。 */
    public static synchronized String currentTrackToken() {
        if (instance == null || playIndex < 0 || playIndex >= entries.size())
            return "";
        return entries.get(playIndex).token();
    }

    public static synchronized void tick() {
        if (entries.isEmpty())
            return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null)
            return;

        updateDuckFactor();

        if (instance == null) {
            if (playIndex < 0)
                return;
            if (!startTrack(mc, playIndex)) {
                if (++stallTicks > MAX_STALL_TICKS) {
                    stallTicks = 0;
                    advance();
                }
            } else {
                stallTicks = 0;
            }
            return;
        }

        AnnouncementSoundInstance current = instance;
        if (current.isDone()) {
            advance();
            return;
        }
        if (current.isStreamClosed() && !current.isStreamEof()) {
            advance();
            return;
        }
        if (!current.isOpened())
            return;
        if (current.isStreamEof()) {
            if (mc.getSoundManager().isActive(current)) {
                if (++eofWaitTicks > MAX_EOF_WAIT_TICKS)
                    advance();
            } else if (++eofTailTicks >= EOF_TAIL_GRACE_TICKS) {
                advance();
            }
            return;
        }
        eofTailTicks = -1;
        eofWaitTicks = 0;
        applyVolume(current);
    }

    private static void updateDuckFactor() {
        float target = AnnouncementSequencer.isAudible() ? duckPercent / 100.0F : 1.0F;
        if (duckFactor < target)
            duckFactor = Math.min(target, duckFactor + DUCK_STEP);
        else if (duckFactor > target)
            duckFactor = Math.max(target, duckFactor - DUCK_STEP);
    }

    private static void advance() {
        stopCurrent();
        if (order.length == 0) {
            playIndex = -1;
            return;
        }
        orderPos++;
        if (orderPos >= order.length) {
            cycle++;
            if (mode == MODE_SHUFFLE)
                rebuildOrder();
            orderPos = 0;
        }
        playIndex = order[orderPos];
        stallTicks = 0;
    }

    /**
     * 接入站内持续流：根据流已播放的秒数定位到当前曲目与偏移，避免每次进入区域都从头重放。
     * 曲目时长未知时回退到列表开头。
     */
    private static void seekTo(float elapsed) {
        startOffsetSeconds = 0.0F;
        if (order.length == 0) {
            orderPos = -1;
            playIndex = -1;
            return;
        }
        float total = 0.0F;
        for (int index : order) {
            float duration = trackDuration(index);
            if (duration <= 0.0F) {
                orderPos = 0;
                playIndex = order[0];
                return;
            }
            total += duration;
        }
        if (elapsed <= 0.0F || total <= 0.0F) {
            orderPos = 0;
            playIndex = order[0];
            return;
        }
        long cycles = (long) (elapsed / total);
        float position = elapsed - (float) cycles * total;
        cycle = (int) (cycles & 0x7FFFFFFFL);
        if (cycles > 0)
            rebuildOrder();
        for (int i = 0; i < order.length; i++) {
            float duration = trackDuration(order[i]);
            if (position < duration) {
                orderPos = i;
                playIndex = order[i];
                startOffsetSeconds = position;
                return;
            }
            position -= duration;
        }
        orderPos = 0;
        playIndex = order[0];
    }

    private static float trackDuration(int entryIndex) {
        if (entryIndex < 0 || entryIndex >= entries.size())
            return 0.0F;
        return AudioManager.cachedDurationSeconds(entries.get(entryIndex).token());
    }

    private static boolean startTrack(Minecraft mc, int entryIndex) {
        if (entryIndex < 0 || entryIndex >= entries.size())
            return false;
        Entry entry = entries.get(entryIndex);
        AnnouncementSoundInstance.ClipSource opener = openerFor(entry.token());
        if (opener == null) {
            AudioDownloader.ensureAvailableAsync(entry.token());
            return false;
        }
        AnnouncementSoundInstance created = new AnnouncementSoundInstance(
            List.of(opener), baseVolume(entry), 1.0F, true, posX, posY, posZ, startOffsetSeconds, rangeRadius);
        startOffsetSeconds = 0.0F;
        instance = created;
        mc.getSoundManager().play(created);
        LOGGER.debug("TrainBroadcast BGM start station={} token={}", stationId, entry.token());
        return true;
    }

    private static void stopCurrent() {
        AnnouncementSoundInstance current = instance;
        instance = null;
        startOffsetSeconds = 0.0F;
        eofTailTicks = -1;
        eofWaitTicks = 0;
        if (current == null)
            return;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null)
            mc.getSoundManager().stop(current);
        current.closeStream();
    }

    private static void applyVolume(AnnouncementSoundInstance current) {
        if (playIndex < 0 || playIndex >= entries.size())
            return;
        current.setVolume(baseVolume(entries.get(playIndex)));
    }

    private static float baseVolume(Entry entry) {
        float gain = Math.max(0.0F, entry.volumePercent() / 100.0F);
        return gain * Math.max(0.0F, speakerVolume) * duckFactor;
    }

    private static void rebuildOrder() {
        int size = entries.size();
        order = new int[size];
        for (int i = 0; i < size; i++)
            order[i] = i;
        if (mode == MODE_SHUFFLE)
            shuffle(order, streamSeed());
        else if (mode == MODE_SINGLE)
            order = new int[]{0};
    }

    /** 随机播放用站点与圈数派生种子，保证同一站内各客户端顺序一致。 */
    private static long streamSeed() {
        return (long) stationId.hashCode() * 1_000_003L + cycle;
    }

    private static void shuffle(int[] values, long seed) {
        Random random = new Random(seed);
        for (int i = values.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int tmp = values[i];
            values[i] = values[j];
            values[j] = tmp;
        }
    }

    private static String joinTokens(List<Entry> list) {
        StringBuilder builder = new StringBuilder();
        for (Entry entry : list)
            builder.append(entry.token()).append('\u0001').append(entry.volumePercent()).append('\u0002');
        return builder.toString();
    }

    private static AnnouncementSoundInstance.ClipSource openerFor(String token) {
        PlayAnnouncementPacket.AudioSource remote = audioSource(token);
        Path local = AudioManager.resolveToken(token);
        if (local != null && (remote == null || !AudioDownloader.isCachedFile(local, token)
                || AudioDownloader.cachedHashMatches(token, remote.hash()))) {
            return () -> Files.newInputStream(local);
        }
        if (remote != null)
            return () -> AudioDownloader.openStreaming(token, remote.url(), remote.hash());
        if (AudioDownloader.isRemoteEnabled())
            return () -> AudioDownloader.openStreaming(token);
        return null;
    }

    private static PlayAnnouncementPacket.AudioSource audioSource(String token) {
        PlayAnnouncementPacket.AudioSource exact = audioSources.get(token);
        if (exact != null)
            return exact;
        String normalized = token.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, PlayAnnouncementPacket.AudioSource> entry : audioSources.entrySet())
            if (entry.getKey().toLowerCase(Locale.ROOT).equals(normalized))
                return entry.getValue();
        return null;
    }
}
