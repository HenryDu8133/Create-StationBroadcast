package com.trainbroadcast.client;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
final class PrefetchInputStream extends InputStream {

    private static final int MAX_BUFFERED_BYTES = 4 * 1024 * 1024;
    private static final int CHUNK = 16 * 1024;
    private static final int PREBUFFER_TARGET_BYTES = 2 * 1024 * 1024;
    private static final long PREBUFFER_TIMEOUT_MS = 4_000L;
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
                    LOGGER.debug("TrainBroadcast audio buffer underrun exceeded {}ms (buffered {} bytes), skipping segment",
                        READ_STALL_TIMEOUT_MS, this.bufferedBytes);
                    throw new IOException("Audio buffer underrun exceeded " + READ_STALL_TIMEOUT_MS + "ms, aborting segment to protect the sound thread");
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
