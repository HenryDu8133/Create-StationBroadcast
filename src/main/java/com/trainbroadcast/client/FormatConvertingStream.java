package com.trainbroadcast.client;

import java.io.IOException;
import java.util.Arrays;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.client.sounds.FloatSampleSource;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 把任意解码流的采样率/声道数对齐到拼接流的目标格式。
 *
 * <p>一场播报会把多个 token 的音频首尾拼成同一条流，而 OpenAL 只按**第一段**
 * 的格式配置声道。如果后面的片段采样率或声道数不同（例如 48kHz 立体声的 M4A
 * 接在 44.1kHz 单声道的 WAV 后面），原始字节会被按错误的速度解释，表现为
 * 变慢、变调或杂音。这里用线性插值重采样 + 声道混合/复制，把每个片段都转换
 * 到目标格式，保证整条流格式一致。
 */
@OnlyIn(Dist.CLIENT)
final class FormatConvertingStream implements FloatSampleSource {

    private final FloatSampleSource delegate;
    private final AudioFormat target;
    private final int srcChannels;
    private final int dstChannels;
    /** 每个输出帧对应多少个源帧（srcRate / dstRate）。 */
    private final double step;

    /** 源数据交错采样缓冲；count 为有效采样数（可能包含未凑满一帧的尾部）。 */
    private float[] samples = new float[8192];
    private int count;
    /** 当前读取位置（以源帧为单位，相对于缓冲起点）。 */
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

    /** 格式一致时直接返回原流，避免多余的重采样开销。 */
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

    /** 从上游再拉取一段交错采样，必要时扩容缓冲。返回是否取得进展。 */
    private boolean fill() throws IOException {
        if (this.pos >= 1024.0) compact();
        int before = this.count;
        boolean more = this.delegate.readChunk(value -> {
            if (this.count >= this.samples.length)
                this.samples = Arrays.copyOf(this.samples, this.samples.length * 2);
            this.samples[this.count++] = value;
        });
        if (!more) this.eof = true;
        // 上游没给采样（可能只是暂时没数据）时报告无进展，避免空转。
        return this.count > before || this.eof;
    }

    /** 丢弃已经读过的整帧，让 pos 回到缓冲起点附近。 */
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
