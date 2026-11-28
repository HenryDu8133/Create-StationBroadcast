package com.trainbroadcast.client;

import java.io.IOException;
import java.util.Arrays;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
final class FormatConvertingStream implements FloatSampleSource {

    private final FloatSampleSource delegate;
    private final AudioFormat target;
    private final int srcChannels;
    private final int dstChannels;
    private final double step;

    private float[] samples = new float[8192];
    private int count;
    private double pos;
    private boolean eof;
    private boolean drained;

    private FormatConvertingStream(FloatSampleSource delegate, AudioFormat target) {
        this.delegate = delegate;
        this.target = target;
        AudioFormat src = delegate.getFormat();
        this.srcChannels = Math.max(1, src.getChannels());
        this.dstChannels = Math.max(1, target.getChannels());
        double srcRate = src.getSampleRate() > 0.0F ? src.getSampleRate() : 44_100.0;
        double dstRate = target.getSampleRate() > 0.0F ? target.getSampleRate() : 44_100.0;
        this.step = srcRate / dstRate;
    }

    static FloatSampleSource wrap(FloatSampleSource source, AudioFormat target) {
        if (source == null) return null;
        if (target == null) return source;
        return source.getFormat().matches(target) ? source : new FormatConvertingStream(source, target);
    }

    @Override
    public AudioFormat getFormat() {
        return this.target;
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        if (this.drained) return false;
        boolean produced = false;

        while (true) {
            int frames = this.count / this.srcChannels;
            if (!this.eof && frames - this.pos < 2.0) {
                if (!fill()) return produced;
                continue;
            }

            while (this.pos + 1.0 < frames) {
                emit(out, (int) this.pos, this.pos - (int) this.pos);
                this.pos += this.step;
                produced = true;
            }

            if (this.eof) {
                if (this.pos < frames) {
                    emit(out, (int) this.pos, 0.0);
                    this.pos += this.step;
                    produced = true;
                }
                this.drained = true;
                return produced;
            }

            if (this.pos >= 1024.0) compact();
            if (produced) return true;
        }
    }

    private boolean fill() throws IOException {
        if (this.pos >= 1024.0) compact();
        int before = this.count;
        boolean more = this.delegate.readChunk(value -> {
            if (this.count >= this.samples.length)
                this.samples = Arrays.copyOf(this.samples, this.samples.length * 2);
            this.samples[this.count++] = value;
        });
        if (!more) this.eof = true;
        return this.count > before || this.eof;
    }

    private void compact() {
        int dropFrames = (int) this.pos;
        if (dropFrames <= 0) return;
        int dropSamples = dropFrames * this.srcChannels;
        if (dropSamples >= this.count) {
            this.count = 0;
        } else {
            System.arraycopy(this.samples, dropSamples, this.samples, 0, this.count - dropSamples);
            this.count -= dropSamples;
        }
        this.pos -= dropFrames;
    }

    private void emit(FloatConsumer out, int frame, double fraction) {
        int lastFrame = this.count / this.srcChannels - 1;
        int next = Math.min(frame + 1, lastFrame);
        for (int channel = 0; channel < this.dstChannels; channel++) {
            float a = sample(frame, channel);
            float b = sample(next, channel);
            out.accept(a + (b - a) * (float) fraction);
        }
    }

    private float sample(int frame, int channel) {
        int base = frame * this.srcChannels;
        if (this.srcChannels == this.dstChannels)
            return this.samples[base + channel];
        if (this.srcChannels == 1)
            return this.samples[base];
        if (this.dstChannels == 1) {
            float sum = 0.0F;
            for (int i = 0; i < this.srcChannels; i++)
                sum += this.samples[base + i];
            return sum / this.srcChannels;
        }
        return this.samples[base + Math.min(channel, this.srcChannels - 1)];
    }

    @Override
    public void close() throws IOException {
        this.delegate.close();
    }
}
