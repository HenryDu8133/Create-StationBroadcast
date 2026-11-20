package com.trainbroadcast.client;

import java.io.IOException;
import java.util.List;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 把一场播报的所有 token 音频按顺序拼成一条连续的 PCM 流。
 *
 * <p>与参考实现（服务端用 FFmpeg concat 成整段 WAV）对应：客户端在同一个
 * {@link net.minecraft.client.resources.sounds.SoundInstance} 里依次读取每段音频，
 * 段与段之间不再重建声音实例，因此不会有逐句切换造成的停顿和重复起音。
 *
 * <p>没有音频来源（或解码失败）的 token 会被直接跳过，不会中断整场播报。
 */
@OnlyIn(Dist.CLIENT)
final class ConcatAudioStream implements FloatSampleSource {

    private final List<AnnouncementSoundInstance.ClipSource> openers;
    private final float firstSkipSeconds;
    private final AudioFormat format;

    private EofTrackingStream current;
    private int segment;
    private boolean firstOpened;
    private volatile boolean eof;

    ConcatAudioStream(List<AnnouncementSoundInstance.ClipSource> openers, float firstSkipSeconds) throws IOException {
        this.openers = openers;
        this.firstSkipSeconds = Math.max(0.0F, firstSkipSeconds);
        this.current = this.openers.isEmpty() ? null : openNext();
        if (this.current == null)
            throw new IOException("No playable announcement clip");
        this.format = this.current.getFormat();
    }

    /** 打开下一个可播放的片段，跳过没有来源/解不出来的 token。 */
    private EofTrackingStream openNext() {
        while (this.segment < this.openers.size()) {
            int index = this.segment;
            AnnouncementSoundInstance.ClipSource opener = this.openers.get(index);
            if (opener != null) {
                try {
                    float skip = this.firstOpened ? 0.0F : this.firstSkipSeconds;
                    EofTrackingStream stream = DecodedAudioStream.open(opener.open(), skip);
                    this.firstOpened = true;
                    return stream;
                } catch (IOException ignored) {
                    // 单个片段不可用：跳过，继续拼下一段
                }
            }
            this.segment++;
        }
        return null;
    }

    @Override
    public AudioFormat getFormat() {
        return this.format;
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        while (true) {
            EofTrackingStream stream = this.current;
            if (stream == null) {
                this.eof = true;
                return false;
            }
            if (stream.readChunk(out))
                return true;

            stream.close();
            this.segment++;
            this.current = openNext();
        }
    }

    /** 当前正在播放的片段下标（相对于 openers 列表）。 */
    int currentSegment() {
        return Math.min(this.segment, Math.max(0, this.openers.size() - 1));
    }

    /** 整场播报的所有片段是否都已读完。 */
    boolean isEof() {
        return this.eof;
    }

    int segmentCount() {
        return this.openers.size();
    }

    @Override
    public void close() throws IOException {
        EofTrackingStream stream = this.current;
        this.current = null;
        if (stream != null)
            stream.close();
    }
}
