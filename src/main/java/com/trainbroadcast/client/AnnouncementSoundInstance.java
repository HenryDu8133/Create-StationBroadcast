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

@OnlyIn(Dist.CLIENT)
final class AnnouncementSoundInstance extends AbstractSoundInstance implements TickableSoundInstance {

    private static final Logger LOGGER = LogUtils.getLogger();

    static final ResourceLocation SOUND_LOCATION =
        ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "announcement");

    interface ClipSource {
        InputStream open() throws IOException;
    }

    private final List<ClipSource> openers;
    private final float skipSeconds;
    /** 音箱覆盖半径（格）；<=0 表示不做距离渐变，覆盖区内维持最大音量。 */
    private final float rangeRadius;

    private volatile ConcatAudioStream stream;
    private volatile boolean opened;
    private volatile boolean stopped;
    private final boolean positional;
    /** 目标基础音量（音箱配置音量），由 setVolume 更新；实际音量再乘以距离增益。 */
    private volatile float baseVolume;

    AnnouncementSoundInstance(List<ClipSource> openers, float volume, float pitch, boolean positional,
                              double x, double y, double z, float skipSeconds, float rangeRadius) {
        super(SOUND_LOCATION, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.openers = new ArrayList<>(openers);
        this.skipSeconds = Math.max(0.0F, skipSeconds);
        this.positional = positional;
        this.rangeRadius = rangeRadius;
        this.baseVolume = Math.max(0.0F, Math.min(2.0F, volume));
        this.pitch = pitch;
        this.looping = false;
        this.delay = 0;
        if (positional) {
            this.relative = false;
            // 距离衰减由本类的 distanceGain() 统一处理，禁用 Minecraft 原生衰减避免双重衰减。
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.x = x;
            this.y = y;
            this.z = z;
        } else {
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.x = 0.0;
            this.y = 0.0;
            this.z = 0.0;
        }
        // 按当前玩家位置估算初始音量，保证音频一开始就以正确的距离增益发声，随后由 tick() 跟随距离变化。
        this.volume = Math.max(0.0F, this.baseVolume * this.distanceGain());
    }

    @Override
    public CompletableFuture<AudioStream> getStream(SoundBufferLibrary buffers, Sound sound, boolean looping) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                LOGGER.debug("TrainBroadcast open concatenated clip stream segments={} positional={} skip={}s volume={} pitch={}",
                    this.openers.size(), this.positional, this.skipSeconds, this.volume, this.pitch);
                ConcatAudioStream s = new ConcatAudioStream(this.openers, this.skipSeconds);
                if (this.stopped) {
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

    void closeStream() {
        this.stopped = true;
        ConcatAudioStream s = this.stream;
        this.stream = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    boolean isOpened() {
        return this.opened;
    }

    boolean isDone() {
        return this.stopped;
    }

    boolean isStreamEof() {
        ConcatAudioStream s = this.stream;
        return s != null && s.isEof();
    }

    int currentSegment() {
        ConcatAudioStream s = this.stream;
        return s == null ? 0 : s.currentSegment();
    }

    int segmentCount() {
        ConcatAudioStream s = this.stream;
        return s == null ? 0 : s.segmentCount();
    }

    boolean isStreamClosed() {
        ConcatAudioStream s = this.stream;
        return s != null && s.isClosed();
    }

    float level(float lagSeconds) {
        ConcatAudioStream s = this.stream;
        return s == null ? 0.0F : s.level(lagSeconds);
    }

    void moveTo(double x, double y, double z) {
        if (!this.positional)
            return;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    void setVolume(float volume) {
        this.baseVolume = Math.max(0.0F, Math.min(2.0F, volume));
    }

    /**
     * 依据玩家到音箱的当前距离计算音量增益：音箱处为 1，到覆盖半径处线性衰减为 0。
     * 非定位音源或未配置半径时返回 1（音量完全由基础音量决定）。
     */
    private float distanceGain() {
        if (!this.positional || this.rangeRadius <= 0.0F)
            return 1.0F;
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc == null || mc.player == null)
            return 1.0F;
        double distance = Math.sqrt(mc.player.position().distanceToSqr(this.x, this.y, this.z));
        float gain = 1.0F - (float) (distance / this.rangeRadius);
        if (gain <= 0.0F)
            return 0.0F;
        return Math.min(1.0F, gain);
    }

    @Override
    public void tick() {
        this.volume = Math.max(0.0F, this.baseVolume * distanceGain());
    }

    @Override
    public boolean isStopped() {
        return this.stopped;
    }

    @Override
    public boolean canStartSilent() {
        return true;
    }
}
