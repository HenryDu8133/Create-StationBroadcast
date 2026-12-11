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

@OnlyIn(Dist.CLIENT)
public final class AnnouncementSequencer {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int EOF_TAIL_GRACE_TICKS = 30;
    private static final int MAX_EOF_WAIT_TICKS = 20 * 10;

    private static final int MAX_SOURCES = 8;

    private static final Map<Long, Job> JOBS = new LinkedHashMap<>();
    private static long groupSession = -1L;
    private static int groupPriority = -1;

    private AnnouncementSequencer() {}

    public static synchronized void play(long session, BlockPos speakerPos, List<String> tokens, String title,
                                         String station,
                                         Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                         float volume, float pitch, int priority,
                                         boolean positional, double x, double y, double z,
                                         float elapsedSeconds, float rangeRadius) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        if (tokens == null || tokens.isEmpty() || speakerPos == null) return;

        if (groupSession != -1 && session != groupSession) {
            if (priority < groupPriority) {
                LOGGER.debug("TrainBroadcast ignoring low-priority announcement session={} priority={} current session={} priority={}",
                    session, priority, groupSession, groupPriority);
                return;
            }
            LOGGER.debug("TrainBroadcast announcement preempted by equal/higher priority old session={} priority={} new session={} priority={}",
                groupSession, groupPriority, session, priority);
            stopAll(mc, "replaced");
        }
        if (groupSession == -1) {
            groupSession = session;
            groupPriority = priority;
        }

        Job existing = JOBS.get(session);
        if (existing != null && !existing.isFinished()) {
            existing.follow(speakerPos, x, y, z, volume, title, station);
            return;
        }
        if (JOBS.size() >= MAX_SOURCES) {
            LOGGER.debug("TrainBroadcast concurrent announcement limit {} reached, ignoring session={}", MAX_SOURCES, session);
            return;
        }

        Job fresh = new Job(mc, session, speakerPos, tokens, title, station, audioSources,
            volume, pitch, priority, positional, x, y, z, rangeRadius);
        fresh.start(elapsedSeconds);
        JOBS.put(session, fresh);
        LOGGER.debug("TrainBroadcast announcing session={} speaker={} sources={}", session, speakerPos, JOBS.size());
    }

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
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(
                new com.trainbroadcast.network.AnnouncementFinishedPacket(groupSession));
            groupSession = -1L;
            groupPriority = -1;
        }
    }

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

    public static synchronized boolean isAudible() {
        for (Job job : JOBS.values())
            if (!job.isFinished() && job.isAudible())
                return true;
        return false;
    }

    public static synchronized float currentLevel(float lagSeconds) {
        float level = 0.0F;
        for (Job job : JOBS.values()) {
            if (job.isFinished() || job.instance == null)
                continue;
            level = Math.max(level, job.instance.level(lagSeconds));
        }
        return level;
    }

    public static synchronized long currentSession() {
        return groupSession;
    }

    public static synchronized void updateVolume(long session, BlockPos speakerPos, float volume) {
        Job job = JOBS.get(session);
        if (job == null)
            return;
        if (speakerPos != null && !BlockPos.ZERO.equals(speakerPos)
                && !speakerPos.equals(job.speakerPos()))
            return;
        job.volume = volume;
        if (job.instance != null)
            job.instance.setVolume(volume);
    }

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
            return;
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

    public static synchronized String getCurrentTitle() {
        Job job = primaryJob();
        return job == null ? "" : job.title;
    }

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
        private final int priority;
        private final boolean positional;
        private final double x;
        private final double y;
        private final double z;
        private final float rangeRadius;
        private final float[] durations;

        private int startIndex;
        private int eofTailTicks = -1;
        private int eofWaitTicks;
        private boolean finished;
        private boolean suspended;
        private AnnouncementSoundInstance instance;

        Job(Minecraft mc, long session, BlockPos speakerPos, List<String> tokens, String title, String station,
            Map<String, PlayAnnouncementPacket.AudioSource> audioSources, float volume, float pitch, int priority,
            boolean positional, double x, double y, double z, float rangeRadius) {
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
            this.rangeRadius = rangeRadius;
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

        void start(float elapsedSeconds) {
            float remaining = Math.max(0.0F, elapsedSeconds);
            if (remaining < 0.75F)
                remaining = 0.0F;
            int start = 0;
            while (start < this.tokens.size()) {
                float d = this.durations[start];
                if (d <= 0.0F) {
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

            if (remaining > 0.0F && openers.get(start) == null)
                remaining = 0.0F;

            AnnouncementSoundInstance created = new AnnouncementSoundInstance(
                openers, this.volume, this.pitch, this.positional,
                this.x, this.y, this.z, remaining, this.rangeRadius);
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
                LOGGER.debug("TrainBroadcast sound ended early session={} speaker={} played={}/{} streamEof={}",
                    this.session, this.speakerPos, current.currentSegment() + 1, current.segmentCount(),
                    current.isStreamEof());
                this.finished = true;
                return;
            }
            if (current.isStreamClosed() && !current.isStreamEof()) {
                LOGGER.debug("TrainBroadcast audio stream closed externally session={} speaker={} played={}/{}",
                    this.session, this.speakerPos, current.currentSegment() + 1, current.segmentCount());
                this.finished = true;
                return;
            }
            if (!current.isOpened())
                return;
            if (current.isStreamEof()) {
                if (this.mc.getSoundManager().isActive(current)) {
                    if (++this.eofWaitTicks > MAX_EOF_WAIT_TICKS) {
                        LOGGER.debug("TrainBroadcast timed out waiting for the sound engine to drain, ending session={} speaker={}",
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
            LOGGER.debug("TrainBroadcast stopping announcement session={} speaker={} reason={} played={}/{} streamEof={}",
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
