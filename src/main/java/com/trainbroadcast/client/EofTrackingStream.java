package com.trainbroadcast.client;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
final class EofTrackingStream implements FloatSampleSource {

    private final FloatSampleSource delegate;
    private final AtomicBoolean eof = new AtomicBoolean();

    EofTrackingStream(FloatSampleSource delegate) {
        this.delegate = delegate;
    }

    boolean isEof() {
        return this.eof.get();
    }

    @Override
    public AudioFormat getFormat() {
        return this.delegate.getFormat();
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        boolean more = this.delegate.readChunk(out);
        if (!more) this.eof.set(true);
        return more;
    }

    @Override
    public void close() throws IOException {
        this.delegate.close();
    }

    AudioStream asAudioStream() {
        return this;
    }
}
