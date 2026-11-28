package com.trainbroadcast.client;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.TrainBroadcast;

import org.slf4j.Logger;

import net.minecraft.Util;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * One announcement token clip, streamed through the vanilla {@code SoundEngine}
 * instead of being written to an exclusive {@code SourceDataLine}.
 *
 * <p>Only {@link SoundInstance#getStream} is overridden - NeoForge ships that as
 * a default method on the interface, so no Mixin is required (same trick the
 * reference mod uses). Because the sound now goes through the sound engine we
 * get for free:
 * <ul>
 *   <li>respect for the player's volume sliders (category {@code VOICE}),</li>
 *   <li>3D positional attenuation when a speaker position is supplied,</li>
 *   <li>sharing of the OpenAL channel pool with every other game sound.</li>
 * </ul>
 *
 * <p>The registered {@code trainbroadcast:announcement} sound is only a
 * placeholder ({@code stream: true}) - its file is never opened, the bytes come
 * from {@link #opener} instead.
 */
@OnlyIn(Dist.CLIENT)
final class AnnouncementSoundInstance extends AbstractSoundInstance implements TickableSoundInstance {

    private static final Logger LOGGER = LogUtils.getLogger();

    static final ResourceLocation SOUND_LOCATION =
        ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "announcement");

    /** Checked-exception-friendly opener for the clip payload. */
    interface ClipSource {
        InputStream open() throws IOException;
    }

    private final List<ClipSource> openers;
    private final float skipSeconds;

    private volatile ConcatAudioStream stream;
    private volatile boolean opened;
    private volatile boolean stopped;
    private final boolean positional;
    /** 服务端下发的目标音量，实际音量在 tick 中平滑逼近它。 */
    private volatile float targetVolume;

    AnnouncementSoundInstance(List<ClipSource> openers, float volume, float pitch, boolean positional,
                              double x, double y, double z, float skipSeconds) {
        super(SOUND_LOCATION, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.openers = new ArrayList<>(openers);
        this.skipSeconds = Math.max(0.0F, skipSeconds);
        this.positional = positional;
        this.volume = volume;
        this.targetVolume = volume;
        this.pitch = pitch;
        this.looping = false;
        this.delay = 0;
        if (positional) {
            this.relative = false;
            // 和原版唱片机一致：声音从音箱位置发出，由声音引擎做线性距离衰减
            this.attenuation = SoundInstance.Attenuation.LINEAR;
            this.x = x;
            this.y = y;
            this.z = z;
        } else {
            // Play "at the listener" so a station-wide announcement is audible
            // everywhere at full volume regardless of where the player stands.
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.x = 0.0;
            this.y = 0.0;
            this.z = 0.0;
        }
    }

    @Override
    public CompletableFuture<AudioStream> getStream(SoundBufferLibrary buffers, Sound sound, boolean looping) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                LOGGER.debug("TrainBroadcast open concatenated clip stream segments={} positional={} skip={}s volume={} pitch={}",
                    this.openers.size(), this.positional, this.skipSeconds, this.volume, this.pitch);
                ConcatAudioStream s = new ConcatAudioStream(this.openers, this.skipSeconds);
                if (this.stopped) {
                    // 打开期间已经被抢占/停止：直接关掉，避免留下网络流
                    s.close();
                    throw new IOException("announcement stream was stopped while opening");
                }
                this.stream = s;
                this.opened = true;
                return new BroadcastSoundEffectStream(s);
            } catch (Exception e) {
                this.stopped = true;
                LOGGER.debug("TrainBroadcast failed to open announcement stream", e);
                throw e instanceof CompletionException ce ? ce : new CompletionException(e);
            }
        }, Util.ioPool());
    }

    /** 主动释放音频流（HTTP 连接 / 预读线程），可重复调用。 */
    void closeStream() {
        this.stopped = true;
        ConcatAudioStream s = this.stream;
        this.stream = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // 关闭失败无需处理
            }
        }
    }

    /** True once the stream was successfully handed to the sound engine. */
    boolean isOpened() {
        return this.opened;
    }

    /** True once the clip finished (or failed). */
    boolean isDone() {
        return this.stopped;
    }

    boolean isStreamEof() {
        ConcatAudioStream s = this.stream;
        return s != null && s.isEof();
    }

    /** 当前播放到第几段（相对于本场播报的 token 列表）。 */
    int currentSegment() {
        ConcatAudioStream s = this.stream;
        return s == null ? 0 : s.currentSegment();
    }

    /** 本场播报一共有多少段（含没有音频的段）。 */
    int segmentCount() {
        ConcatAudioStream s = this.stream;
        return s == null ? 0 : s.segmentCount();
    }

    /** 底层拼接流是否已被关闭（用于诊断“播到一半被掐掉”）。 */
    boolean isStreamClosed() {
        ConcatAudioStream s = this.stream;
        return s != null && s.isClosed();
    }

    /** 实时电平（0~1）；{@code lagSeconds} 用来抵消声音缓冲造成的超前。 */
    float level(float lagSeconds) {
        ConcatAudioStream s = this.stream;
        return s == null ? 0.0F : s.level(lagSeconds);
    }

    /** 玩家换到另一个音箱范围时，把声源挪到新音箱上，保持同一场播报不中断。 */
    void moveTo(double x, double y, double z) {
        if (!this.positional)
            return;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    /** 播放中调整音量时实时生效（SoundEngine 每 tick 重新读取音量）。 */
    void setVolume(float volume) {
        this.targetVolume = Math.max(0.0F, Math.min(2.0F, volume));
    }

    @Override
    public void tick() {
        // 服务端每 5 tick 才推送一次目标音量；这里做短平滑，
        // 让玩家走近/走远时音量连续变化，而不是一档一档地跳。
        float target = this.targetVolume;
        if (Math.abs(target - this.volume) < 0.005F)
            this.volume = target;
        else
            this.volume += (target - this.volume) * 0.35F;
    }

    @Override
    public boolean isStopped() {
        return this.stopped;
    }

    /**
     * Stay "playable" even when attenuation reduces the volume to zero, so the
     * clip is still drained and the sequencer advances on time instead of
     * tripping its watchdog.
     */
    @Override
    public boolean canStartSilent() {
        return true;
    }
}
