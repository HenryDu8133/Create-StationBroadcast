package com.trainbroadcast.client;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;

import com.mojang.logging.LogUtils;
import net.sourceforge.jaad.spi.javasound.AACAudioFileReader;

import org.slf4j.Logger;

import net.minecraft.client.sounds.FloatSampleSource;
import net.minecraft.client.sounds.JOrbisAudioStream;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Opens an announcement audio clip from any byte source (local file, HTTP body,
 * jar resource) as a vanilla streamed audio source.
 *
 * <p>Unlike the reference implementation this mod keeps the "活字印刷术"
 * WAV-fragment workflow, so the format is sniffed from the magic bytes instead
 * of assuming Ogg:
 * <ul>
 *   <li>{@code OggS} → {@link JOrbisAudioStream} (vanilla's Vorbis decoder).</li>
 *   <li>anything else → {@code javax.sound.sampled} (RIFF/WAVE), normalised to
 *       16-bit signed little-endian PCM because that is all OpenAL accepts.</li>
 * </ul>
 *
 * <p>Both paths only read the header eagerly; the payload is decoded lazily as
 * the sound engine pulls frames, so HTTP sources start playing after a few KB.
 */
@OnlyIn(Dist.CLIENT)
final class DecodedAudioStream {

    private static final Logger LOGGER = LogUtils.getLogger();

    private DecodedAudioStream() {}

    /**
     * @param raw         byte source; ownership transfers to the returned stream
     * @param skipSeconds seconds of audio to drop from the front (0 = play all)
     * @param target      拼接流的目标格式；null 表示用本片段自己的格式
     */
    static EofTrackingStream open(InputStream raw, float skipSeconds, AudioFormat target) throws IOException {
        BufferedInputStream in = new BufferedInputStream(raw, 32768);
        in.mark(32);
        byte[] head = in.readNBytes(12);
        in.reset();

        boolean ogg = head.length >= 4
            && head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S';
        boolean mp4 = head.length >= 8
            && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p';

        FloatSampleSource decoded;
        if (ogg) {
            LOGGER.debug("TrainBroadcast detected Ogg/Vorbis announcement stream");
            decoded = new JOrbisAudioStream(in);
        } else if (mp4) {
            LOGGER.debug("TrainBroadcast detected MP4/M4A announcement stream");
            decoded = openAac(in);
        } else {
            LOGGER.debug("TrainBroadcast detected PCM-compatible announcement stream");
            decoded = openPcm(in);
        }

        // 所有片段统一到拼接流的目标格式，否则不同采样率/声道的片段会被按
        // 第一段的格式解释，表现为变慢、变调或杂音。
        decoded = FormatConvertingStream.wrap(decoded, target);

        if (skipSeconds > 0.0F) {
            AudioFormat fmt = decoded.getFormat();
            double samples = (double) skipSeconds * fmt.getSampleRate() * Math.max(1, fmt.getChannels());
            if (samples >= 1.0) decoded = new SampleSkipStream(decoded, samples);
        }
        return new EofTrackingStream(decoded);
    }

    private static PcmAudioStream openPcm(InputStream in) throws IOException {
        try {
            return normalizePcm(AudioSystem.getAudioInputStream(in));
        } catch (UnsupportedAudioFileException e) {
            throw new IOException("Unsupported announcement audio format: " + e.getMessage(), e);
        }
    }

    private static PcmAudioStream openAac(InputStream in) throws IOException {
        try {
            AudioInputStream ais = new AACAudioFileReader().getAudioInputStream(in);
            return normalizePcm(ais);
        } catch (UnsupportedAudioFileException e) {
            throw new IOException("Unsupported AAC/MP4 announcement audio format: " + e.getMessage(), e);
        }
    }

    private static PcmAudioStream normalizePcm(AudioInputStream ais) throws IOException {
        AudioFormat src = ais.getFormat();
        int channels = src.getChannels();
        if (channels != 1 && channels != 2) {
            LOGGER.debug("Announcement clip has {} channels; OpenAL only mixes mono/stereo",
                channels);
        }
        boolean pcm16Le = src.getEncoding() == AudioFormat.Encoding.PCM_SIGNED
            && src.getSampleSizeInBits() == 16
            && !src.isBigEndian();
        if (!pcm16Le) {
            AudioFormat dst = new AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                src.getSampleRate(), 16, channels,
                channels * 2, src.getSampleRate(), false);
            if (AudioSystem.isConversionSupported(dst, src)) {
                ais = AudioSystem.getAudioInputStream(dst, ais);
            } else {
                LOGGER.debug("Cannot convert {} to 16-bit PCM, playing raw", src);
            }
        }
        return new PcmAudioStream(ais);
    }
}
