package com.trainbroadcast.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Locale;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.network.PlayAnnouncementPacket;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Client-side "type-setting" playback queue.
 *
 * <p>An announcement is an ordered list of tokens; each token is resolved to a
 * clip which is streamed through the vanilla sound engine as its own
 * {@link AnnouncementSoundInstance}. When one clip ends the next one starts, so
 * the fragment-stitching workflow is preserved while the actual playback moves
 * off the raw {@code SourceDataLine} backend.
 *
 * <p>Each clip also carries the server session id and elapsed time, so a client
 * that only learns about a broadcast halfway through (walked into a speaker's
 * coverage box, just joined, packet jitter) can drop into the right position
 * rather than restarting from the top.
 */
@OnlyIn(Dist.CLIENT)
public final class AnnouncementSequencer {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Drift tolerated before a late sync packet re-seeks the playhead. */
    private static final float DRIFT_TOLERANCE_SECONDS = 0.75F;
    /** If a clip never reaches the sound engine within this long, skip it. */
    private static final int START_GRACE_TICKS = 400;
    /** Fallback advance in case the clip's duration could not be probed. */
    private static final float UNKNOWN_CLIP_SECONDS = 20.0F;
    /** Give queued OpenAL buffers time to finish after the stream reaches EOF. */
    private static final int EOF_TAIL_GRACE_TICKS = 30;

    private static Job job;

    private AnnouncementSequencer() {}

    /**
     * Start (or re-align) an announcement.
     *
     * @param session        server-side broadcast id; a new id restarts playback
     * @param elapsedSeconds how far into the announcement the server already is
     */
    public static synchronized void play(long session, List<String> tokens,
                                         Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                         float volume, float pitch,
                                         boolean positional, double x, double y, double z,
                                         float elapsedSeconds,
                                         net.minecraft.core.BlockPos minCorner,
                                         net.minecraft.core.BlockPos maxCorner) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null) return;
        if (tokens == null || tokens.isEmpty()) return;

        Job running = job;
        if (running != null && running.session == session) {
            running.receivedAtMs = Util.getMillis();
            running.elapsedAtReceive = elapsedSeconds;
            if (running.isFinished()) return;
            if (Math.abs(running.ownElapsedSeconds() - running.serverElapsedSeconds()) <= DRIFT_TOLERANCE_SECONDS) {
                return; // already in sync, don't restart the clip under the player
            }
            running.alignTo(elapsedSeconds);
            return;
        }

        stop(mc);
        Job fresh = new Job(mc, session, tokens, audioSources, volume, pitch, positional, x, y, z,
            minCorner, maxCorner);
        fresh.receivedAtMs = Util.getMillis();
        fresh.elapsedAtReceive = elapsedSeconds;
        fresh.alignTo(elapsedSeconds);
        job = fresh;
    }

    /** Driven from {@code ClientTickEvent.Post}. */
    public static synchronized void tick() {
        Job current = job;
        if (current == null) return;
        // 玩家走出音箱覆盖范围：立刻中断播放（与服务器状态无关，避免声音残留）
        if (current.outOfRange()) {
            current.stopClip();
            job = null;
            return;
        }
        if (current.isFinished()) {
            // 自然播放结束，通知服务端清理"正在播放"状态
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(
                new com.trainbroadcast.network.AnnouncementFinishedPacket(current.session));
            job = null;
            return;
        }
        current.tick();
    }

    /** Cancels any in-flight announcement (e.g. on disconnect / world unload). */
    public static synchronized void stop() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) stop(mc);
        job = null;
    }

    public static synchronized boolean isPlaying() {
        return job != null && !job.isFinished();
    }

    /** 当前正在播放的播报 id，没有播放时返回 -1。 */
    public static synchronized long currentSession() {
        return job == null ? -1L : job.session;
    }

    public static synchronized float getProgress() {
        if (job == null || job.isFinished()) return 0.0F;
        float total = 0.0F;
        boolean hasUnknown = false;
        for (float d : job.durations) {
            if (d > 0.0F) {
                total += d;
            } else {
                hasUnknown = true;
            }
        }
        if (total <= 0.0F && hasUnknown) return -1.0F; // Unknown duration
        return Math.min(1.0F, Math.max(0.0F, job.ownElapsedSeconds() / total));
    }

    public static synchronized String getCurrentToken() {
        if (job == null || job.isFinished()) return "";
        if (job.index >= 0 && job.index < job.tokens.size()) {
            return job.tokens.get(job.index);
        }
        return "";
    }

    private static void stop(Minecraft mc) {
        if (job != null) job.stopClip();
    }

    // ------------------------------------------------------------------
    // One announcement in flight
    // ------------------------------------------------------------------

    private static final class Job {

        private final Minecraft mc;
        private final long session;
        private final List<String> tokens;
        private final Map<String, PlayAnnouncementPacket.AudioSource> audioSources;
        private final float volume;
        private final float pitch;
        private final boolean positional;
        private final double x;
        private final double y;
        private final double z;
        private final net.minecraft.core.BlockPos minCorner;
        private final net.minecraft.core.BlockPos maxCorner;
        private final float[] durations;

        private long receivedAtMs;
        private float elapsedAtReceive;

        private int index;
        private float clipSkipSeconds;
        private int ticksInClip;
        private int eofTailTicks = -1;
        private AnnouncementSoundInstance instance;

        Job(Minecraft mc, long session, List<String> tokens,
            Map<String, PlayAnnouncementPacket.AudioSource> audioSources, float volume, float pitch,
            boolean positional, double x, double y, double z,
            net.minecraft.core.BlockPos minCorner, net.minecraft.core.BlockPos maxCorner) {
            this.mc = mc;
            this.session = session;
            this.tokens = tokens;
            this.audioSources = Map.copyOf(audioSources);
            this.volume = volume;
            this.pitch = pitch;
            this.positional = positional;
            this.x = x;
            this.y = y;
            this.z = z;
            this.minCorner = minCorner;
            this.maxCorner = maxCorner;
            this.durations = new float[tokens.size()];
            for (int i = 0; i < tokens.size(); i++) {
                this.durations[i] = AudioManager.durationSeconds(tokens.get(i));
            }
        }

        /** 玩家走出音箱覆盖范围后应立刻停止播放。 */
        boolean outOfRange() {
            if (!this.positional || this.minCorner == null || this.maxCorner == null)
                return false;
            if (this.mc.player == null)
                return true;
            var p = this.mc.player.blockPosition();
            return p.getX() < this.minCorner.getX() || p.getX() > this.maxCorner.getX()
                || p.getY() < this.minCorner.getY() || p.getY() > this.maxCorner.getY()
                || p.getZ() < this.minCorner.getZ() || p.getZ() > this.maxCorner.getZ();
        }

        boolean isFinished() {
            return this.index >= this.tokens.size();
        }

        float serverElapsedSeconds() {
            return this.elapsedAtReceive + (Util.getMillis() - this.receivedAtMs) / 1000.0F;
        }

        float ownElapsedSeconds() {
            float base = 0.0F;
            for (int i = 0; i < this.index && i < this.durations.length; i++) {
                base += Math.max(0.0F, this.durations[i]);
            }
            base += this.clipSkipSeconds;
            if (this.instance != null) base += Math.max(0, this.ticksInClip) / 20.0F;
            return base;
        }

        /** Seek the playhead to {@code seconds} into the announcement. */
        void alignTo(float seconds) {
            float target = Math.max(0.0F, seconds);
            float acc = 0.0F;
            int idx = 0;
            float skip = target;
            boolean resolved = false;
            for (int i = 0; i < this.tokens.size(); i++) {
                float d = this.durations[i];
                if (d <= 0.0F) {
                    // Unknown duration: we cannot compute a trustworthy offset,
                    // so fall back to starting this clip from its beginning.
                    idx = i;
                    skip = 0.0F;
                    resolved = true;
                    break;
                }
                if (acc + d > target) {
                    idx = i;
                    skip = target - acc;
                    resolved = true;
                    break;
                }
                acc += d;
                idx = i + 1;
            }
            if (!resolved) {
                this.index = this.tokens.size();
                return;
            }
            stopClip();
            this.index = Math.min(idx, this.tokens.size());
            this.clipSkipSeconds = Math.max(0.0F, skip);
            this.ticksInClip = 0;
            this.eofTailTicks = -1;
        }

        void tick() {
            if (this.isFinished()) return;

            AnnouncementSoundInstance current = this.instance;
            if (current == null) {
                startClip();
                return;
            }

            this.ticksInClip++;
            if (current.isDone()) {
                advance();
                return;
            }
            if (current.isOpened()) {
                float duration = this.durations[this.index] > 0.0F
                    ? this.durations[this.index] : UNKNOWN_CLIP_SECONDS;
                if (current.isStreamEof()) {
                    if (this.eofTailTicks < 0) {
                        if (this.durations[this.index] > 0.0F) {
                            float remaining = Math.max(0.0F, duration - this.ticksInClip / 20.0F);
                            this.eofTailTicks = Math.max(EOF_TAIL_GRACE_TICKS, (int) Math.ceil(remaining * 20.0F) + 4);
                        } else {
                            this.eofTailTicks = EOF_TAIL_GRACE_TICKS;
                        }
                        LOGGER.info("TrainBroadcast token={} stream reached EOF, waiting {} ticks for queued audio tail",
                            this.tokens.get(this.index), this.eofTailTicks);
                    } else if (--this.eofTailTicks <= 0) {
                        advance();
                        return;
                    }
                } else {
                    this.eofTailTicks = -1;
                }
                if (this.durations[this.index] > 0.0F && this.ticksInClip > (int) ((duration + 8.0F) * 20.0F)) {
                    advance(); // channel died without reporting EOF (device lost, …)
                }
            } else if (this.ticksInClip > START_GRACE_TICKS) {
                advance(); // never reached the sound engine (master volume 0, no channel, …)
            }
        }

        private void advance() {
            stopClip();
            this.index++;
            this.clipSkipSeconds = 0.0F;
            this.ticksInClip = 0;
            this.eofTailTicks = -1;
        }

        private void startClip() {
            // Skip over tokens that have no local copy and no remote repository.
            while (this.index < this.tokens.size() && !hasSource(this.tokens.get(this.index))) {
                LOGGER.warn("TrainBroadcast skip token without playable source: {}", this.tokens.get(this.index));
                AudioDownloader.ensureAvailableAsync(this.tokens.get(this.index));
                this.index++;
            }
            if (this.index >= this.tokens.size()) return;

            String token = this.tokens.get(this.index);
            AnnouncementSoundInstance.ClipSource source = openerFor(token);
            if (source == null) {
                LOGGER.warn("TrainBroadcast could not create clip opener for token {}", token);
                this.index++;
                return;
            }

            AnnouncementSoundInstance created = new AnnouncementSoundInstance(
                source, this.volume, this.pitch, this.positional,
                this.x, this.y, this.z, this.clipSkipSeconds);
            this.clipSkipSeconds = 0.0F;
            this.ticksInClip = 0;
            this.eofTailTicks = -1;
            this.instance = created;
            LOGGER.info("TrainBroadcast start token={} positional={} session={} index={}/{}",
                token, this.positional, this.session, this.index + 1, this.tokens.size());
            this.mc.getSoundManager().play(created);
        }

        void stopClip() {
            if (this.instance != null) {
                this.mc.getSoundManager().stop(this.instance);
                this.instance = null;
            }
        }

        private boolean hasSource(String token) {
            PlayAnnouncementPacket.AudioSource remote = audioSource(token);
            Path local = AudioManager.resolveToken(token);
            if (local != null && (remote == null || !AudioDownloader.isCachedFile(local, token)
                    || AudioDownloader.cachedHashMatches(token, remote.hash())))
                return true;
            return remote != null || AudioDownloader.isRemoteEnabled();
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
            if (AudioDownloader.isRemoteEnabled()) {
                return () -> AudioDownloader.openStreaming(token);
            }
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
