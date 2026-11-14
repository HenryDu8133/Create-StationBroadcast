package com.trainbroadcast.client;

import java.io.IOException;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Adapts a {@link javax.sound.sampled.AudioInputStream} holding 16-bit signed
 * little-endian PCM into the vanilla {@link FloatSampleSource} contract, which
 * is what {@code SoundEngine} consumes for streamed sounds.
 *
 * <p>The fastutil {@code FloatConsumer} walks the source byte by byte, so the
 * whole read-ahead / 16-bit conversion / OpenAL queueing pipeline is exactly the
 * same code path vanilla uses for Ogg Vorbis.
 */
@OnlyIn(Dist.CLIENT)
final class PcmAudioStream implements FloatSampleSource {

    private static final int BUFFER_BYTES = 8192;

    private final AudioInputStream in;
    private final AudioFormat format;
    private final byte[] buffer = new byte[BUFFER_BYTES];

    PcmAudioStream(AudioInputStream in) {
        this.in = in;
        this.format = in.getFormat();
    }

    @Override
    public AudioFormat getFormat() {
        return this.format;
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        // Always request an even number of bytes: the format is guaranteed to be
        // 16-bit PCM, so dropping a half sample would desync the whole remainder.
        int n;
        do {
            n = this.in.read(this.buffer, 0, this.buffer.length & ~1);
        } while (n == 0);

        if (n < 0) return false;
        for (int i = 0; i + 1 < n; i += 2) {
            short s = (short) ((this.buffer[i] & 0xFF) | (this.buffer[i + 1] << 8));
            out.accept(s / 32768.0F);
        }
        return true;
    }

    @Override
    public void close() throws IOException {
        this.in.close();
    }
}

