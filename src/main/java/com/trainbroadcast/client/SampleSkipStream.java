package com.trainbroadcast.client;

import java.io.IOException;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
final class SampleSkipStream implements FloatSampleSource {

    private final FloatSampleSource delegate;
    private float remaining;

    SampleSkipStream(FloatSampleSource delegate, double samples) {
        this.delegate = delegate;
        this.remaining = (float) Math.max(0.0, samples);
    }

    @Override
    public AudioFormat getFormat() {
        return this.delegate.getFormat();
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        if (this.remaining <= 0.0F) return this.delegate.readChunk(out);

        while (this.remaining > 0.0F) {
            boolean more = this.delegate.readChunk(f -> {
                if (this.remaining > 0.0F) {
                    this.remaining -= 1.0F;
                } else {
                    out.accept(f);
                }
            });
            if (!more) return false;
        }
        return true;
    }

    @Override
    public void close() throws IOException {
        this.delegate.close();
    }
}
