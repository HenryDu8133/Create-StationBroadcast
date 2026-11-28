package com.trainbroadcast.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.network.PlayAnnouncementPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 客户端播报播放器。
 *
 * <p>一场播报由一串 token 组成（例如 {@code ksts ja-1 ja-zt ja-CE ...}）。
 * 所有 token 的音频在客户端被拼成**一条连续的 PCM 流**交给声音引擎，段与段之间
 * 不重建声音实例，因此没有逐句停顿/重复起音。
 *
 * <p>同一场播报（session 相同）在客户端始终只有一条音频流：服务端为每位听众挑
 * 离自己最近的一只音箱，玩家走到另一片区域时这里只把声源位置移过去，音频继续播放。
 * 因此既不会重播，也不会在重叠区域听到两份错位的声音。
 *
 * <p>没有音频来源的 token 直接跳过（不会中断整场播报）；服务端仍会异步补下载，
 * 下次播放即可命中本地缓存。
 */
@OnlyIn(Dist.CLIENT)
public final class AnnouncementSequencer {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 流读到结尾后留给 OpenAL 播放队列的缓冲时间。 */
    private static final int EOF_TAIL_GRACE_TICKS = 30;
    /**
     * 读到流结尾后最长等待声音引擎排空的时长（tick）。
     * 原版流式声道最多会提前排队 4 秒音频，必须等它真正播完才能结束播报。
     */
    private static final int MAX_EOF_WAIT_TICKS = 20 * 10;

    /** 同一玩家最多同时播放几场不同的播报，避免极端情况下同时解码过多音频流。 */
    private static final int MAX_SOURCES = 8;

    /** 当前在播的每一场播报：key = session。同一场播报始终只有一条音频流，换音箱只移动声源。 */
    private static final Map<Long, Job> JOBS = new LinkedHashMap<>();
    /** 当前这一组播报的 session / 优先级；-1 表示没有在播。 */
    private static long groupSession = -1L;
    private static int groupPriority = -1;

    private AnnouncementSequencer() {}

    /**
     * 在指定音箱上开始（或对齐）一场播报。
     *
     * @param session        服务端播报 id；相同 id 视为同一场
     * @param speakerPos     音箱坐标，作为该声源的唯一标识
     * @param elapsedSeconds 服务端已经播到的位置（中途进入范围时用于对齐）
     */
    public static synchronized void play(long session, BlockPos speakerPos, List<String> tokens, String title,
                                         String station,
                                         Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                         float volume, float pitch, int priority,
                                         boolean positional, double x, double y, double z,
                                         float elapsedSeconds) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        if (tokens == null || tokens.isEmpty() || speakerPos == null) return;

        if (groupSession != -1 && session != groupSession) {
            if (priority <= groupPriority) {
                LOGGER.debug("TrainBroadcast 忽略优先级不足的播报 session={} priority={} 当前 session={} priority={}",
                    session, priority, groupSession, groupPriority);
                return;
            }
            LOGGER.debug("TrainBroadcast 播报被更高优先级抢占 旧 session={} priority={} 新 session={} priority={}",
                groupSession, groupPriority, session, priority);
            stopAll(mc, "replaced");
        }
        if (groupSession == -1) {
            groupSession = session;
            groupPriority = priority;
        }

        Job existing = JOBS.get(session);
        if (existing != null && !existing.isFinished()) {
            // 同一场播报：不重开音频流，只把声源移到新音箱（走路换区域时声音保持连续）
            existing.follow(speakerPos, x, y, z, volume, title, station);
            return;
        }
        if (JOBS.size() >= MAX_SOURCES) {
            LOGGER.debug("TrainBroadcast 同时播放的播报已达上限 {}，忽略 session={}", MAX_SOURCES, session);
            return;
        }

        Job fresh = new Job(mc, session, speakerPos, tokens, title, station, audioSources,
            volume, pitch, priority, positional, x, y, z);
        fresh.start(elapsedSeconds);
        JOBS.put(session, fresh);
        LOGGER.debug("TrainBroadcast 开始播报 session={} 音箱={} 声源数={}", session, speakerPos, JOBS.size());
    }

    /** 由客户端 tick 事件驱动。 */
    public static synchronized void tick() {
        if (JOBS.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;

        boolean removed = false;
        Iterator<Map.Entry<Long, Job>> it = JOBS.entrySet().iterator();
        while (it.hasNext()) {
            Job job = it.next().getValue();
            if (job.isFinished()) {
                job.stopClip("finished");
                it.remove();
                removed = true;
            } else {
                job.tick();
            }
        }
        if (removed && JOBS.isEmpty() && groupSession != -1) {
            // 整组播报结束：通知一次服务端
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(
                new com.trainbroadcast.network.AnnouncementFinishedPacket(groupSession));
            groupSession = -1L;
            groupPriority = -1;
        }
    }

    /** 取消当前播报（断开连接 / 卸载世界时）。 */
    public static synchronized void stop() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) stopAll(mc, "disconnect");
        else {
            JOBS.clear();
            groupSession = -1L;
            groupPriority = -1;
        }
    }

    public static synchronized boolean isPlaying() {
        for (Job job : JOBS.values())
            if (!job.isFinished())
                return true;
        return false;
    }

    /** 客户端是否已经真正开始出声（任意一只音箱的音频流已打开）。 */
    public static synchronized boolean isAudible() {
        for (Job job : JOBS.values())
            if (!job.isFinished() && job.isAudible())
                return true;
        return false;
    }

    /** 当前播报的实时电平（0~1）；没有播放时返回 0。 */
    public static synchronized float currentLevel(float lagSeconds) {
        float level = 0.0F;
        for (Job job : JOBS.values()) {
            if (job.isFinished() || job.instance == null)
                continue;
            level = Math.max(level, job.instance.level(lagSeconds));
        }
        return level;
    }

    /** 当前播报 id，没有播放时返回 -1。 */
    public static synchronized long currentSession() {
        return groupSession;
    }

    /** 播放中收到某只音箱的音量调整。 */
    public static synchronized void updateVolume(long session, BlockPos speakerPos, float volume) {
        Job job = JOBS.get(session);
        if (job == null)
            return;
        // 声源可能已经移动到别的音箱，忽略旧音箱的迟到音量包
        if (speakerPos != null && !BlockPos.ZERO.equals(speakerPos)
                && !speakerPos.equals(job.speakerPos()))
            return;
        job.volume = volume;
        if (job.instance != null)
            job.instance.setVolume(volume);
    }

    /**
     * 服务端认为听众离开了某只音箱：只静音，不销毁音频流。
     *
     * <p>这样玩家走出范围再回来时可以无缝接上（进度不会倒退、也不会重播）；
     * 真正停止整场广播（控制台“停止”、优先级抢占）仍走 {@link BlockPos#ZERO}。
     */
    public static synchronized void stopSession(long session, BlockPos speakerPos) {
        Job job = JOBS.get(session);
        if (job == null)
            return;
        if (speakerPos == null || BlockPos.ZERO.equals(speakerPos)) {
            JOBS.remove(session);
            job.stopClip("session-stop");
            if (JOBS.isEmpty()) {
                groupSession = -1L;
                groupPriority = -1;
            }
            return;
        }
        if (!speakerPos.equals(job.speakerPos()))
            return; // 旧音箱的迟到停止指令
        job.suspend();
    }

    public static synchronized float getProgress() {
        Job job = primaryJob();
        if (job == null || job.tokens.isEmpty()) return 0.0F;
        int played = job.startIndex + job.currentSegment();
        return Math.min(1.0F, Math.max(0.0F, (float) played / job.tokens.size()));
    }

    public static synchronized String getCurrentToken() {
        Job job = primaryJob();
        if (job == null) return "";
        int index = job.startIndex + job.currentSegment();
        if (index >= 0 && index < job.tokens.size())
            return job.tokens.get(index);
        return "";
    }

    /** 当前播报的类型名（如“进站预告”“晚点信息”），主机面板用来显示播放内容。 */
    public static synchronized String getCurrentTitle() {
        Job job = primaryJob();
        return job == null ? "" : job.title;
    }

    /** 当前播报归属的站点名；用于让不同管理范围的主机只显示自己的播放状态。 */
    public static synchronized String getCurrentStation() {
        Job job = primaryJob();
        return job == null ? "" : job.station;
    }

    private static Job primaryJob() {
        for (Job job : JOBS.values())
            if (!job.isFinished())
                return job;
        return null;
    }

    private static void stopAll(Minecraft mc, String reason) {
        for (Job job : JOBS.values())
            job.stopClip(reason);
        JOBS.clear();
        groupSession = -1L;
        groupPriority = -1;
    }

    // ------------------------------------------------------------------
    // 一只音箱上的播报
    // ------------------------------------------------------------------

    private static final class Job {

        private final Minecraft mc;
        private final long session;
        private BlockPos speakerPos;
        private final List<String> tokens;
        private final Map<String, PlayAnnouncementPacket.AudioSource> audioSources;
        private String title;
        private String station;
        private float volume;
        private final float pitch;
        /** 本场播报的优先级（0~3），客户端据此拒绝低优先级播报的打断。 */
        private final int priority;
        private final boolean positional;
        private final double x;
        private final double y;
        private final double z;
        private final float[] durations;

        private int startIndex;
        private int eofTailTicks = -1;
        /** 读到流结尾后，等待声音引擎把排队缓冲播完的 tick 数。 */
        private int eofWaitTicks;
        private boolean finished;
        /** 走出可听范围后暂时静音，但音频流继续推进。 */
        private boolean suspended;
        private AnnouncementSoundInstance instance;

        Job(Minecraft mc, long session, BlockPos speakerPos, List<String> tokens, String title, String station,
            Map<String, PlayAnnouncementPacket.AudioSource> audioSources, float volume, float pitch, int priority,
            boolean positional, double x, double y, double z) {
            this.mc = mc;
            this.session = session;
            this.speakerPos = speakerPos;
            this.tokens = List.copyOf(tokens);
            this.title = title == null ? "" : title;
            this.station = station == null ? "" : station;
            this.audioSources = Map.copyOf(audioSources);
            this.volume = volume;
            this.pitch = pitch;
            this.priority = priority;
            this.positional = positional;
            this.x = x;
            this.y = y;
            this.z = z;
            this.durations = new float[tokens.size()];
            for (int i = 0; i < tokens.size(); i++)
                this.durations[i] = AudioManager.cachedDurationSeconds(tokens.get(i));
        }

        boolean isFinished() {
            return this.finished;
        }

        boolean isAudible() {
            AnnouncementSoundInstance current = this.instance;
            return current != null && current.isOpened();
        }

        int currentSegment() {
            return this.instance == null ? 0 : this.instance.currentSegment();
        }

        /** 按 elapsed 秒定位到对应的 token，并把整场所有 token 拼成一条流开始播放。 */
        void start(float elapsedSeconds) {
            float remaining = Math.max(0.0F, elapsedSeconds);
            // 刚触发的新播报偶尔会带上零点几秒的时间差；按这个微小偏差跳过音频开头，
            // 会让提示音/第一句听起来“不是从头开始”，因此直接从头播放。
            if (remaining < 0.75F)
                remaining = 0.0F;
            int start = 0;
            while (start < this.tokens.size()) {
                float d = this.durations[start];
                if (d <= 0.0F) {
                    // 时长未知（流式文件头不可信）：不要清零后从该段开头重播，
                    // 把剩余时间交给拼接流按真实音频连续跳过（可跨片段）。
                    break;
                }
                if (remaining < d) break;
                remaining -= d;
                start++;
            }
            this.startIndex = start;
            if (start >= this.tokens.size()) {
                this.finished = true;
                return;
            }

            List<AnnouncementSoundInstance.ClipSource> openers = new ArrayList<>(this.tokens.size());
            for (int i = 0; i < this.tokens.size(); i++) {
                if (i < start) {
                    openers.add(null);
                    continue;
                }
                String token = this.tokens.get(i);
                AnnouncementSoundInstance.ClipSource opener = openerFor(token);
                if (opener == null) {
                    LOGGER.debug("TrainBroadcast skip token without playable source: {}", token);
                    AudioDownloader.ensureAvailableAsync(token);
                }
                openers.add(opener);
            }

            // 起始 token 本身没有音频：没有可跳过的内容，直接从下一个可播片段接上
            if (remaining > 0.0F && openers.get(start) == null)
                remaining = 0.0F;

            AnnouncementSoundInstance created = new AnnouncementSoundInstance(
                openers, this.volume, this.pitch, this.positional,
                this.x, this.y, this.z, remaining);
            this.instance = created;
            this.mc.getSoundManager().play(created);
        }

        void tick() {
            AnnouncementSoundInstance current = this.instance;
            if (current == null) {
                this.finished = true;
                return;
            }
            if (current.isDone()) {
                LOGGER.debug("TrainBroadcast 音源提前结束 session={} 音箱={} 已播段={}/{} 流结尾={}",
                    this.session, this.speakerPos, current.currentSegment() + 1, current.segmentCount(),
                    current.isStreamEof());
                this.finished = true;
                return;
            }
            if (current.isStreamClosed() && !current.isStreamEof()) {
                LOGGER.debug("TrainBroadcast 音频流被外部关闭 session={} 音箱={} 已播段={}/{}",
                    this.session, this.speakerPos, current.currentSegment() + 1, current.segmentCount());
                this.finished = true;
                return;
            }
            if (!current.isOpened())
                return;
            if (current.isStreamEof()) {
                // 读到流结尾 ≠ 已经播完：原版流式声道会提前排队最多 4 秒音频。
                // 必须等声音引擎真正释放这个声音（不再活跃）后再等一小段余量，
                // 否则 stopClip 会把还没播的结尾直接切掉。
                if (this.mc.getSoundManager().isActive(current)) {
                    if (++this.eofWaitTicks > MAX_EOF_WAIT_TICKS) {
                        LOGGER.debug("TrainBroadcast 等待声音引擎排空超时，结束本场播报 session={} 音箱={}",
                            this.session, this.speakerPos);
                        this.finished = true;
                    }
                } else if (++this.eofTailTicks >= EOF_TAIL_GRACE_TICKS) {
                    this.finished = true;
                }
            } else {
                this.eofTailTicks = -1;
                this.eofWaitTicks = 0;
            }
        }

        BlockPos speakerPos() {
            return this.speakerPos;
        }

        /**
         * 换到另一只音箱：只移动声源位置并更新音量/标题，音频流本身继续播放，
         * 因此不会重播、也不会产生两份错位的声音。
         */
        void follow(BlockPos pos, double nx, double ny, double nz, float newVolume,
                    String newTitle, String newStation) {
            this.speakerPos = pos;
            this.suspended = false;
            this.volume = newVolume;
            this.title = newTitle == null ? "" : newTitle;
            this.station = newStation == null ? "" : newStation;
            AnnouncementSoundInstance current = this.instance;
            if (current != null) {
                current.moveTo(nx, ny, nz);
                current.setVolume(newVolume);
            }
        }

        /**
         * 暂时离开可听范围：静音但继续推进音频，回来时能接着听而不是重播。
         */
        void suspend() {
            if (this.suspended)
                return;
            this.suspended = true;
            this.volume = 0.0F;
            AnnouncementSoundInstance current = this.instance;
            if (current != null)
                current.setVolume(0.0F);
        }

        void stopClip(String reason) {
            AnnouncementSoundInstance current = this.instance;
            this.instance = null;
            if (current == null)
                return;
            LOGGER.debug("TrainBroadcast 停止播报 session={} 音箱={} 原因={} 已播段={}/{} 流结尾={}",
                this.session, this.speakerPos, reason, current.currentSegment() + 1, current.segmentCount(),
                current.isStreamEof());
            this.mc.getSoundManager().stop(current);
            current.closeStream();
        }

        private AnnouncementSoundInstance.ClipSource openerFor(String token) {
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

        private PlayAnnouncementPacket.AudioSource audioSource(String token) {
            PlayAnnouncementPacket.AudioSource exact = this.audioSources.get(token);
            if (exact != null)
                return exact;
            String normalized = token.toLowerCase(Locale.ROOT);
            for (Map.Entry<String, PlayAnnouncementPacket.AudioSource> entry : this.audioSources.entrySet())
                if (entry.getKey().toLowerCase(Locale.ROOT).equals(normalized))
                    return entry.getValue();
            return null;
        }
    }
}
