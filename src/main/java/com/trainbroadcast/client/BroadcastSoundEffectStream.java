package com.trainbroadcast.client;

import java.io.IOException;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
final class BroadcastSoundEffectStream implements FloatSampleSource {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private static final float WET = 0.16F;
    private static final float DRY = 0.88F;
    private static final float COMB_FEEDBACK = 0.78F;
    private static final float COMB_DAMPING = 0.28F;
    private static final float ALLPASS_FEEDBACK = 0.5F;
    private static final float SATURATION_DRIVE = 1.1F;
    private static final float TAIL_SECONDS = 0.6F;

    private static final int[] COMB_DELAYS = {1116, 1188, 1277, 1356};
    private static final int[] ALLPASS_DELAYS = {556, 441};

    private final FloatSampleSource upstream;
    private final AudioFormat format;
    private final int channels;
    private final int sampleRate;

    private final ChannelState[] states;
    private int frameChannel;

    private boolean tailMode;
    private boolean finished;
    private long tailRemaining;

    BroadcastSoundEffectStream(FloatSampleSource upstream) {
        this.upstream = upstream;
        this.format = upstream.getFormat();
        this.channels = Math.max(1, this.format.getChannels());
        float rate = this.format.getSampleRate();
        this.sampleRate = rate <= 0.0F ? 44_100 : Math.round(rate);
        this.states = new ChannelState[this.channels];
        for (int i = 0; i < this.channels; i++)
            this.states[i] = new ChannelState(this.sampleRate);
    }

    @Override
    public AudioFormat getFormat() {
        return this.format;
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        if (this.finished)
            return false;

        if (!this.tailMode) {
            boolean more = this.upstream.readChunk(sample -> out.accept(process(sample)));
            if (more)
                return true;
            this.tailMode = true;
            this.tailRemaining = Math.round(TAIL_SECONDS * this.sampleRate);
        }

        if (this.tailRemaining <= 0) {
            this.finished = true;
            return false;
        }
        int frames = (int) Math.min(this.tailRemaining, 1024L);
        for (int f = 0; f < frames; f++)
            for (int c = 0; c < this.channels; c++)
                out.accept(processChannel(c, 0.0F));
        this.tailRemaining -= frames;
        return true;
    }

    private float process(float sample) {
        int channel = this.frameChannel;
        this.frameChannel = (channel + 1) % this.channels;
        return processChannel(channel, sample);
    }

    private float processChannel(int channel, float input) {
        ChannelState state = this.states[channel];
        float x = state.bandPass(input);
        x = softClip(x * SATURATION_DRIVE);
        float wet = state.reverb(x);
        float out = DRY * x + WET * wet;
        if (out > 1.0F) return 1.0F;
        if (out < -1.0F) return -1.0F;
        return out;
    }

    private static float softClip(float x) {
        if (x > 3.0F) x = 3.0F;
        else if (x < -3.0F) x = -3.0F;
        float x2 = x * x;
        return x * (27.0F + x2) / (27.0F + 9.0F * x2);
    }

    @Override
    public void close() throws IOException {
        if (!this.finished) {
            LOGGER.debug("TrainBroadcast sound-effect stream closed before finishing (channel released/stopped)");
        }
        this.upstream.close();
    }

    private static final class ChannelState {

        private final float hpCoeff;
        private final float lpCoeff;
        private float hpStore;
        private float lpStore;

        private final Comb[] combs = new Comb[COMB_DELAYS.length];
        private final Allpass[] allpasses = new Allpass[ALLPASS_DELAYS.length];

        ChannelState(int sampleRate) {
            double scale = sampleRate / 44_100.0;
            this.hpCoeff = 1.0F - (float) Math.exp(-2.0 * Math.PI * 300.0 / sampleRate);
            this.lpCoeff = 1.0F - (float) Math.exp(-2.0 * Math.PI * 5000.0 / sampleRate);
            for (int i = 0; i < COMB_DELAYS.length; i++)
                this.combs[i] = new Comb(Math.max(1, (int) Math.round(COMB_DELAYS[i] * scale)));
            for (int i = 0; i < ALLPASS_DELAYS.length; i++)
                this.allpasses[i] = new Allpass(Math.max(1, (int) Math.round(ALLPASS_DELAYS[i] * scale)));
        }

        float bandPass(float x) {
            this.hpStore += this.hpCoeff * (x - this.hpStore);
            float highPassed = x - this.hpStore;
            this.lpStore += this.lpCoeff * (highPassed - this.lpStore);
            return this.lpStore;
        }

        float reverb(float x) {
            float sum = 0.0F;
            for (Comb comb : this.combs)
                sum += comb.process(x);
            sum *= 1.0F / this.combs.length;
            for (Allpass allpass : this.allpasses)
                sum = allpass.process(sum);
            return sum;
        }
    }

    private static final class Comb {

        private final float[] buffer;
        private final float feedback;
        private int index;
        private float dampStore;

        Comb(int delaySamples) {
            this.buffer = new float[delaySamples];
            this.feedback = COMB_FEEDBACK;
        }

        float process(float input) {
            float delayed = this.buffer[this.index];
            this.dampStore = delayed * (1.0F - COMB_DAMPING) + this.dampStore * COMB_DAMPING;
            this.buffer[this.index] = input + this.dampStore * this.feedback;
            if (++this.index >= this.buffer.length)
                this.index = 0;
            return delayed;
        }
    }

    private static final class Allpass {

        private final float[] buffer;
        private int index;

        Allpass(int delaySamples) {
            this.buffer = new float[delaySamples];
        }

        float process(float input) {
            float delayed = this.buffer[this.index];
            float output = delayed - input;
            this.buffer[this.index] = input + delayed * ALLPASS_FEEDBACK;
            if (++this.index >= this.buffer.length)
                this.index = 0;
            return output;
        }
    }
}
