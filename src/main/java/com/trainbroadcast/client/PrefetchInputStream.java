package com.trainbroadcast.client;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Reads ahead on a daemon thread into a bounded in-memory queue so the consumer
 * never blocks on a slow network.
 *
 * <p>This matters because Minecraft's {@code SoundEngine} pulls streamed frames
 * from a single "Sound engine" thread ({@code ChannelAccess.scheduleTick} →
 * {@code Channel.updateStream}) shared by <em>every</em> playing sound. A naive
 * blocking HTTP read from that thread would stall all game audio, so the network
 * is drained here instead and the audio thread only ever touches memory.
 */
@OnlyIn(Dist.CLIENT)
final class PrefetchInputStream extends InputStream {

    /** Upper bound of the read-ahead buffer; announcements are small, so this
     *  normally holds the whole clip and playback never underruns. */
    private static final int MAX_BUFFERED_BYTES = 4 * 1024 * 1024;
    private static final int CHUNK = 16 * 1024;
    /**
     * 开始播放前尽量先缓冲到这么多字节（约 2MB，足够 44.1kHz 立体声 6 秒以上）。
     * 片段通常只有几百 KB，等于“整段下完再播”，从根本上避免播到一半缓冲耗尽被切断。
     */
    private static final int PREBUFFER_TARGET_BYTES = 2 * 1024 * 1024;
    /** 打开流时最多等这么久把首段缓冲填满（在 IO 线程上，不能无限等）。 */
    private static final long PREBUFFER_TIMEOUT_MS = 4_000L;
    /**
     * 声音线程上单次读取最多等这么久。
     *
     * <p>原版声音引擎的流式声道只有 4 秒缓冲（4 × 1 秒 buffer），一次读取阻塞超过 4 秒，
     * OpenAL 声源就会被判为“播放结束”，引擎随即释放声道并关闭音频流——表现为整段播报
     * 突然没了。这里必须明显小于 4 秒：宁可跳过这一段（由上层继续播后面的 token），
     * 也不要把整场播报拖死。
     */
    private static final long READ_STALL_TIMEOUT_MS = 1_500L;

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private final InputStream source;
    private final Deque<byte[]> chunks = new ArrayDeque<>();
    private final Object lock = new Object();
    private final Thread pump;

    private int chunkOffset;
    private int bufferedBytes;
    private boolean eof;
    private volatile boolean closed;
    private volatile IOException failure;

    PrefetchInputStream(InputStream source) {
        this.source = source;
        this.pump = new Thread(this::pump, "TrainBroadcastAudioPrefetch");
        this.pump.setDaemon(true);
        this.pump.setPriority(Thread.NORM_PRIORITY - 1);
        this.pump.start();
        
        // Block the async loader thread until we have a healthy buffer (e.g. 128KB)
        // or the stream ends/fails. This prevents SoundEngine thread stalls later.
        long deadline = System.currentTimeMillis() + PREBUFFER_TIMEOUT_MS;
        synchronized (this.lock) {
            while (!this.eof && this.failure == null && this.bufferedBytes < PREBUFFER_TARGET_BYTES) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L)
                    break;
                try {
                    this.lock.wait(Math.min(50L, remaining));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void pump() {
        try {
            while (!this.closed) {
                byte[] buf = new byte[CHUNK];
                int n = this.source.read(buf);
                if (n < 0) break;
                if (n == 0) continue;
                synchronized (this.lock) {
                    while (!this.closed && this.bufferedBytes > MAX_BUFFERED_BYTES) {
                        try {
                            this.lock.wait(50L);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    if (this.closed) return;
                    this.chunks.add(Arrays.copyOf(buf, n));
                    this.bufferedBytes += n;
                    this.lock.notifyAll();
                }
            }
            synchronized (this.lock) {
                this.eof = true;
                this.lock.notifyAll();
            }
        } catch (IOException e) {
            synchronized (this.lock) {
                this.failure = e;
                this.eof = true;
                this.lock.notifyAll();
            }
        }
    }

    @Override
    public int available() throws IOException {
        return this.bufferedBytes;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n < 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        long deadline = System.currentTimeMillis() + READ_STALL_TIMEOUT_MS;
        synchronized (this.lock) {
            while (this.chunks.isEmpty() && !this.eof && this.failure == null) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) {
                    LOGGER.debug("TrainBroadcast 音频缓冲欠载超过 {}ms（已缓冲 {} 字节），跳过本段",
                        READ_STALL_TIMEOUT_MS, this.bufferedBytes);
                    throw new IOException("音频缓冲欠载超过 " + READ_STALL_TIMEOUT_MS + "ms，已中止本段以保护声音线程");
                }
                try {
                    this.lock.wait(Math.min(100L, remaining));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (this.failure != null) throw this.failure;
            if (this.chunks.isEmpty()) return -1;

            byte[] head = this.chunks.peek();
            int avail = head.length - this.chunkOffset;
            int n = Math.min(avail, len);
            System.arraycopy(head, this.chunkOffset, b, off, n);
            this.chunkOffset += n;
            this.bufferedBytes -= n;
            if (this.chunkOffset >= head.length) {
                this.chunks.poll();
                this.chunkOffset = 0;
            }
            this.lock.notifyAll();
            return n;
        }
    }

    @Override
    public void close() throws IOException {
        this.closed = true;
        synchronized (this.lock) {
            this.lock.notifyAll();
        }
        this.pump.interrupt();
        this.source.close();
    }
}

