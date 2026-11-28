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

    private volatile ConcatAudioStream stream;
    private volatile boolean opened;
    private volatile boolean stopped;
    private final boolean positional;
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
            this.attenuation = SoundInstance.Attenuation.LINEAR;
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
        this.targetVolume = Math.max(0.0F, Math.min(2.0F, volume));
    }

    @Override
    public void tick() {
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

    @Override
    public boolean canStartSilent() {
        return true;
    }
}
