package com.trainbroadcast.client;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Thin wrapper that remembers whether the underlying stream reached its end.
 * Vanilla's {@code SoundEngine} gives no callback when a streamed sound runs
 * out (the channel just stops), so the announcement sequencer needs this flag
 * to know when to advance to the next token clip.
 */
@OnlyIn(Dist.CLIENT)
final class EofTrackingStream implements FloatSampleSource {

    private final FloatSampleSource delegate;
    private final AtomicBoolean eof = new AtomicBoolean();
    /** 最近一个数据块的 RMS 电平，用于界面电平表实时显示。 */
    private volatile double rms;

    EofTrackingStream(FloatSampleSource delegate) {
        this.delegate = delegate;
    }

    /** True once {@link #readChunk} reported end-of-stream. */
    boolean isEof() {
        return this.eof.get();
    }

    /** 把 RMS 映射到 0~1（约 -60dB ~ 0dB），供电平表使用。 */
    float level() {
        double value = this.rms;
        if (value <= 1.0E-4)
            return 0.0F;
        double db = 20.0 * Math.log10(value);
        return (float) Math.max(0.0, Math.min(1.0, (db + 60.0) / 60.0));
    }

    @Override
    public AudioFormat getFormat() {
        return this.delegate.getFormat();
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        double[] acc = new double[2];
        boolean more = this.delegate.readChunk(sample -> {
            acc[0] += sample * sample;
            acc[1]++;
            out.accept(sample);
        });
        if (acc[1] > 0.0)
            this.rms = Math.sqrt(acc[0] / acc[1]);
        if (!more) this.eof.set(true);
        return more;
    }

    @Override
    public void close() throws IOException {
        this.delegate.close();
    }

    /** Convenience so callers can hand the stream straight to the sound engine. */
    AudioStream asAudioStream() {
        return this;
    }
}
