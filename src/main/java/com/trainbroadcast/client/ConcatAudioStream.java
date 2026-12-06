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

@OnlyIn(Dist.CLIENT)
final class ConcatAudioStream implements FloatSampleSource {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private static final int LEVEL_HISTORY = 256;
    private static final int SILENCE_FRAMES = 512;
    private static final long MAX_PENDING_SILENCE_FRAMES = 2_646_000L;

    private final List<AnnouncementSoundInstance.ClipSource> openers;
    private final AudioFormat format;

    private EofTrackingStream current;
    private volatile int segment;
    private int nextIndex;

    private CompletableFuture<EofTrackingStream> prefetch;
    private int prefetchIndex = -1;
    private long pendingSilenceFrames;

    private volatile boolean eof;
    private volatile boolean closed;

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
        this.format = this.current.getFormat();
        skipPrefix(firstSkipSeconds);
        schedulePrefetch();
    }

    private void skipPrefix(float seconds) throws IOException {
        int channels = Math.max(1, this.format.getChannels());
        double remaining = Math.max(0.0, seconds) * this.format.getFrameRate() * channels;
        if (remaining < 1.0)
            return;
        while (remaining >= 1.0) {
            EofTrackingStream stream = this.current;
            if (stream == null)
                return;
            // readChunk 每次只解出一个 Ogg/Vorbis 包（约 512~2048 帧），
            // 因此必须循环丢弃直到累计达到目标偏移，否则只会跳过不足 0.1 秒。
            long[] consumed = {0};
            boolean more;
            try {
                more = stream.readChunk(value -> consumed[0]++);
            } catch (IOException e) {
                more = false;
            }
            if (consumed[0] == 0 && more)
                return; // 读不到样本，避免死循环
            remaining -= consumed[0];
            if (more)
                continue; // 当前片段尚未结束，继续丢弃
            try {
                stream.close();
            } catch (IOException ignored) {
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

    private record NextSegment(boolean pending, EofTrackingStream stream) {
        static final NextSegment WAIT = new NextSegment(true, null);
        static final NextSegment END = new NextSegment(false, null);
    }

    private Opened openFrom(int from, AudioFormat target) {
        for (int i = from; i < this.openers.size(); i++) {
            AnnouncementSoundInstance.ClipSource opener = this.openers.get(i);
            if (opener == null) continue;
            try {
                EofTrackingStream stream = DecodedAudioStream.open(opener.open(), 0.0F, target);
                return new Opened(i, stream);
            } catch (IOException ignored) {
            }
        }
        return null;
    }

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
                stream = future.join();
            } catch (RuntimeException ignored) {
            }
            if (index >= 0) {
                this.segment = index;
                this.nextIndex = index + 1;
                if (stream != null)
                    return new NextSegment(false, stream);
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
                    LOGGER.debug("TrainBroadcast clip read interrupted, skipping segment: {}", e.toString());
                    more = false;
                }
                if (more) {
                    recordLevel(meter);
                    return true;
                }
                recordLevel(meter);
                try {
                    stream.close();
                } catch (IOException ignored) {
                }
                this.current = null;
            }

            NextSegment next = takeNext();
            if (next.pending()) {
                if (this.pendingSilenceFrames >= MAX_PENDING_SILENCE_FRAMES) {
                    LOGGER.debug("TrainBroadcast timed out waiting for the next segment, ending announcement early");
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

    int currentSegment() {
        return Math.min(this.segment, Math.max(0, this.openers.size() - 1));
    }

    boolean isEof() {
        return this.eof;
    }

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
            LOGGER.debug("TrainBroadcast concatenated stream closed before finishing: played={}/{}",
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
                    }
                }
            });
    }
}
