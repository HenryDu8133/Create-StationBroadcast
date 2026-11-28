package com.trainbroadcast.client;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import javax.sound.sampled.AudioFormat;

import it.unimi.dsi.fastutil.floats.FloatConsumer;

import net.minecraft.Util;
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
 * <p>第一段的格式就是整条流的目标格式；后续片段在打开时会被重采样/声道对齐，
 * 避免不同采样率的片段被按错误速度播放。
 *
 * <p>下一段会在当前段播放期间用 IO 线程预打开，防止切段时阻塞声音线程
 * （网络流打开时会等待缓冲填充），从而消除段间卡顿。
 *
 * <p>没有音频来源（或解码失败）的 token 会被直接跳过，不会中断整场播报。
 */
@OnlyIn(Dist.CLIENT)
final class ConcatAudioStream implements FloatSampleSource {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    /** 电平历史长度（每次 readChunk 记一条，够回查约 1 秒）。 */
    private static final int LEVEL_HISTORY = 256;
    /** 下一段还没预打开好时，先输出这么多帧静音，避免在声音线程上等待网络。 */
    private static final int SILENCE_FRAMES = 512;
    /** 等待下一段的最长时间（约 60 秒 @44.1kHz），超时按播放结束处理，避免永远挂着。 */
    private static final long MAX_PENDING_SILENCE_FRAMES = 2_646_000L;

    private final List<AnnouncementSoundInstance.ClipSource> openers;
    private final AudioFormat format;

    private EofTrackingStream current;
    private volatile int segment;
    private int nextIndex;

    private CompletableFuture<EofTrackingStream> prefetch;
    private int prefetchIndex = -1;
    /** 等待下一段预打开期间累计输出的静音帧数。 */
    private long pendingSilenceFrames;

    private volatile boolean eof;
    /** 被持有方主动关闭（抢占/停止），此时不再继续拼接后续片段。 */
    private volatile boolean closed;

    /** 已读取的音频帧数，用于把电平历史换算成时间轴。 */
    private volatile long framesRead;
    private volatile long levelWrite;
    private final double[] levelTime = new double[LEVEL_HISTORY];
    private final float[] levelValue = new float[LEVEL_HISTORY];

    ConcatAudioStream(List<AnnouncementSoundInstance.ClipSource> openers, float firstSkipSeconds) throws IOException {
        this.openers = openers;

        Opened opened = openFrom(0, null);
        if (opened == null)
            throw new IOException("No playable announcement clip");
        this.current = opened.stream();
        this.segment = opened.index();
        this.nextIndex = opened.index() + 1;
        // 第一段的格式定义整条拼接流的格式，后续片段都要对齐到它。
        this.format = this.current.getFormat();
        skipPrefix(firstSkipSeconds);
        schedulePrefetch();
    }

    /**
     * 丢弃开头 {@code seconds} 秒的音频（中途进入音箱范围时用于对齐进度）。
     *
     * <p>按真实解码样本计数，因此可以跨片段，也不依赖文件头里的时长信息
     * （活字印刷术的音频有很多是流式写入的，头部长度字段不可信）。
     */
    private void skipPrefix(float seconds) throws IOException {
        int channels = Math.max(1, this.format.getChannels());
        double remaining = Math.max(0.0, seconds) * this.format.getFrameRate() * channels;
        if (remaining < 1.0)
            return;
        while (remaining >= 1.0) {
            EofTrackingStream stream = this.current;
            if (stream == null)
                return;
            long[] left = {(long) Math.ceil(remaining)};
            long[] consumed = {0};
            boolean more;
            try {
                more = stream.readChunk(value -> {
                    consumed[0]++;
                    if (left[0] > 0)
                        left[0]--;
                });
            } catch (IOException e) {
                more = false;
            }
            remaining -= consumed[0];
            if (more)
                return; // 已停在目标位置，后续从当前片段继续播放
            try {
                stream.close();
            } catch (IOException ignored) {
                // 关闭失败不影响继续跳段
            }
            this.current = null;
            Opened next = openFrom(this.nextIndex, this.format);
            if (next == null) {
                this.eof = true;
                return;
            }
            this.current = next.stream();
            this.segment = next.index();
            this.nextIndex = next.index() + 1;
        }
    }

    private record Opened(int index, EofTrackingStream stream) {}

    /** 取下一段的结果：pending 表示预打开还没完成，先输出静音。 */
    private record NextSegment(boolean pending, EofTrackingStream stream) {
        static final NextSegment WAIT = new NextSegment(true, null);
        static final NextSegment END = new NextSegment(false, null);
    }

    /** 从 {@code from} 开始找到第一个能打开的片段；目标格式为 null 时使用片段自身格式。 */
    private Opened openFrom(int from, AudioFormat target) {
        for (int i = from; i < this.openers.size(); i++) {
            AnnouncementSoundInstance.ClipSource opener = this.openers.get(i);
            if (opener == null) continue;
            try {
                EofTrackingStream stream = DecodedAudioStream.open(opener.open(), 0.0F, target);
                return new Opened(i, stream);
            } catch (IOException ignored) {
                // 单个片段不可用：跳过，继续拼下一段
            }
        }
        return null;
    }

    /** 在当前片段播放期间，用 IO 线程提前打开下一段。 */
    private void schedulePrefetch() {
        int next = this.nextIndex;
        while (next < this.openers.size() && this.openers.get(next) == null)
            next++;
        if (next >= this.openers.size()) {
            this.prefetchIndex = -1;
            return;
        }
        AnnouncementSoundInstance.ClipSource opener = this.openers.get(next);
        this.prefetchIndex = next;
        this.prefetch = CompletableFuture.supplyAsync(() -> {
            try {
                return DecodedAudioStream.open(opener.open(), 0.0F, this.format);
            } catch (IOException e) {
                return null;
            }
        }, Util.ioPool());
    }

    /** 取下一段：优先用预打开结果；预打开还没完成时返回 WAIT，绝不阻塞声音线程。 */
    private NextSegment takeNext() {
        CompletableFuture<EofTrackingStream> future = this.prefetch;
        if (future != null && !future.isDone())
            return NextSegment.WAIT;

        int index = this.prefetchIndex;
        this.prefetch = null;
        this.prefetchIndex = -1;

        if (future != null) {
            EofTrackingStream stream = null;
            try {
                // isDone() 已确认完成，join() 不会阻塞
                stream = future.join();
            } catch (RuntimeException ignored) {
                // 预打开失败
            }
            if (index >= 0) {
                this.segment = index;
                this.nextIndex = index + 1;
                if (stream != null)
                    return new NextSegment(false, stream);
                // 该段打不开：跳过它并把下一条重新排入预打开队列，
                // 期间只出静音，绝不在声音线程上同步重试网络。
                schedulePrefetch();
                return NextSegment.WAIT;
            }
        }

        Opened opened = openFrom(this.nextIndex, this.format);
        if (opened == null) return NextSegment.END;
        this.segment = opened.index();
        this.nextIndex = opened.index() + 1;
        return new NextSegment(false, opened.stream());
    }

    /** 预打开尚未就绪时补一段静音，保持时间轴前进。 */
    private void emitSilence(FloatConsumer out) {
        int channels = Math.max(1, this.format.getChannels());
        int samples = SILENCE_FRAMES * channels;
        for (int i = 0; i < samples; i++)
            out.accept(0.0F);
        this.framesRead += SILENCE_FRAMES;
    }

    @Override
    public AudioFormat getFormat() {
        return this.format;
    }

    @Override
    public boolean readChunk(FloatConsumer out) throws IOException {
        while (true) {
            if (this.closed) {
                this.eof = true;
                return false;
            }
            EofTrackingStream stream = this.current;
            if (stream != null) {
                LevelMeter meter = new LevelMeter(out);
                boolean more;
                try {
                    more = stream.readChunk(meter);
                } catch (IOException e) {
                    if (this.closed)
                        return false;
                    // 单个片段读取失败（网络中断/解码异常）：只丢这一段，继续播后面的，
                    // 不要把整场播报一起停掉。
                    LOGGER.debug("TrainBroadcast 片段读取中断，已跳过该段：{}", e.toString());
                    more = false;
                }
                if (more) {
                    recordLevel(meter);
                    return true;
                }
                // 当前段读完：关闭并清空引用，避免下一轮重复读已关闭的流
                recordLevel(meter);
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // 关闭失败不影响后续片段
                }
                this.current = null;
            }

            NextSegment next = takeNext();
            if (next.pending()) {
                // 下一段还在打开中：先出声静音，等下个 chunk 再试，避免卡住 SoundEngine 线程。
                // 等太久（网络彻底不可用）就按播放结束处理，避免永远挂着。
                if (this.pendingSilenceFrames >= MAX_PENDING_SILENCE_FRAMES) {
                    LOGGER.debug("TrainBroadcast 等待下一段超时，提前结束本场播报");
                    this.eof = true;
                    return false;
                }
                this.pendingSilenceFrames += SILENCE_FRAMES;
                emitSilence(out);
                return true;
            }
            this.pendingSilenceFrames = 0;
            this.current = next.stream();
            if (this.current == null) {
                this.eof = true;
                return false;
            }
            schedulePrefetch();
        }
    }

    /** 记录当前 chunk 的 RMS，并按“已读音频时间”入环形历史。 */
    private void recordLevel(LevelMeter meter) {
        if (meter.count <= 0)
            return;
        int channels = Math.max(1, this.format.getChannels());
        this.framesRead += meter.count / channels;
        double seconds = this.framesRead / (double) this.format.getFrameRate();
        int slot = (int) (this.levelWrite % LEVEL_HISTORY);
        this.levelTime[slot] = seconds;
        this.levelValue[slot] = (float) Math.min(1.0, Math.sqrt(meter.sumSquares / meter.count) * 3.0);
        this.levelWrite++;
    }

    /**
     * 取 {@code lagSeconds} 秒之前的电平（0~1）。
     *
     * <p>声音引擎总是提前读取缓冲区，直接用“刚读到的样本”会让电平表比实际
     * 出声更早；回查一小段历史即可和耳朵听到的声音对齐。
     */
    float level(float lagSeconds) {
        long count = this.levelWrite;
        if (count <= 0)
            return 0.0F;
        double target = this.framesRead / (double) this.format.getFrameRate()
            - Math.max(0.0F, lagSeconds);
        float oldest = 0.0F;
        int steps = (int) Math.min(count, LEVEL_HISTORY);
        for (int i = 0; i < steps; i++) {
            int slot = (int) ((count - 1 - i) % LEVEL_HISTORY);
            oldest = this.levelValue[slot];
            if (this.levelTime[slot] <= target)
                return oldest;
        }
        return oldest;
    }

    /** 边统计 RMS 边把样本交给声音引擎。 */
    private static final class LevelMeter implements FloatConsumer {
        private final FloatConsumer out;
        private long count;
        private double sumSquares;

        LevelMeter(FloatConsumer out) {
            this.out = out;
        }

        @Override
        public void accept(float value) {
            this.sumSquares += (double) value * value;
            this.count++;
            this.out.accept(value);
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

    /** 是否已被主动关闭（抢占/停止/声道释放）。 */
    boolean isClosed() {
        return this.closed;
    }

    int segmentCount() {
        return this.openers.size();
    }

    @Override
    public void close() throws IOException {
        this.closed = true;
        if (!this.eof) {
            LOGGER.debug("TrainBroadcast 拼接流在播完前被关闭：已播段={}/{}",
                Math.min(this.segment + 1, this.openers.size()), this.openers.size());
        }
        EofTrackingStream stream = this.current;
        this.current = null;
        if (stream != null)
            stream.close();

        CompletableFuture<EofTrackingStream> future = this.prefetch;
        this.prefetch = null;
        this.prefetchIndex = -1;
        if (future != null)
            future.thenAccept(prefetched -> {
                if (prefetched != null) {
                    try {
                        prefetched.close();
                    } catch (IOException ignored) {
                        // 关闭失败无需处理
                    }
                }
            });
    }
}
