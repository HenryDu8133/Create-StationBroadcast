package com.trainbroadcast.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.TrainBroadcastConfig;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public class AudioManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    static final String[] CATEGORY_DIRS = {
        "Music", "music",
        "Voice", "voice",
        "Beep",  "beep",
        "Station","station"
    };

    public static String categoryFor(String token) {
        if (token == null) return "Voice";
        String t = token.toLowerCase(Locale.ROOT);
        if (t.startsWith("ksts") || t.startsWith("chime") || t.startsWith("bell")
                || t.startsWith("beep") || t.startsWith("ding") || t.startsWith("fc")
                || t.startsWith("door") || t.endsWith("-chime"))
            return "Beep";
        if (t.startsWith("music-") || t.startsWith("bgm") || t.startsWith("ost-")
                || t.startsWith("jingle-"))
            return "Music";
        if (t.startsWith("station-") || t.endsWith("-sta") || t.contains("station"))
            return "Station";
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN
                    || Character.UnicodeScript.of(c) == Character.UnicodeScript.HIRAGANA
                    || Character.UnicodeScript.of(c) == Character.UnicodeScript.KATAKANA)
                return "Station";
        }
        return "Voice";
    }

    private static volatile Map<String, Path> TOKEN_INDEX = Map.of();
    private static final Map<String, Float> DURATION_CACHE = new HashMap<>();
    private static final Set<String> PROBING = ConcurrentHashMap.newKeySet();

    private static final ExecutorService SCAN_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "TrainBroadcastAudioScan");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    private static final long RESCAN_INTERVAL_MS = 120_000L;
    private static volatile boolean scanning;
    private static volatile long lastRescanMs;

    private AudioManager() {}

    public static synchronized void rescan() {
        Map<String, Path> index = new HashMap<>();

        Path root = Path.of(TrainBroadcastConfig.AUDIO_DIR.get());
        if (Files.isDirectory(root)) {
            for (String sub : CATEGORY_DIRS) scanDir(root.resolve(sub), index);
        }

        Path cacheRoot = Path.of(TrainBroadcastConfig.AUDIO_CACHE_DIR.get());
        if (Files.isDirectory(cacheRoot)) {
            try (Stream<Path> dirs = Files.list(cacheRoot)) {
                dirs.filter(Files::isDirectory).forEach(dir -> scanDir(dir, index));
            } catch (IOException e) {
                LOGGER.debug("HTTP cache scan failed", e);
            }
        }

        if (Files.isDirectory(root)) {
            scanDir(root.resolve("custom"), index);
        }

        TOKEN_INDEX = Map.copyOf(index);
        lastRescanMs = System.currentTimeMillis();
        LOGGER.debug("TrainBroadcast audio index: {} files (custom/cache/Music/Voice/Beep/Station)",
            TOKEN_INDEX.size());
    }

    public static void warmUpAsync() {
        synchronized (AudioManager.class) {
            if (scanning)
                return;
            scanning = true;
        }
        SCAN_WORKER.submit(() -> {
            try {
                rescan();
            } finally {
                scanning = false;
            }
        });
    }

    public static void maintain() {
        if (scanning)
            return;
        long now = System.currentTimeMillis();
        if (TOKEN_INDEX.isEmpty() || now - lastRescanMs > RESCAN_INTERVAL_MS)
            warmUpAsync();
    }

    private static void scanDir(Path dir, Map<String, Path> index) {
        if (dir == null || !Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(f -> {
                String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
                return n.endsWith(".wav") || n.endsWith(".ogg");
            }).forEach(f -> {
                String name = f.getFileName().toString();
                int dot = name.lastIndexOf('.');
                String token = (dot < 0 ? name : name.substring(0, dot));
                index.put(token.toLowerCase(Locale.ROOT), f);
            });
        } catch (IOException e) {
            LOGGER.warn("Failed to scan audio directory {}", dir, e);
        }
    }

    public static Path resolveToken(String token) {
        if (token == null || token.isBlank()) return null;
        String key = token.toLowerCase(Locale.ROOT);

        Path exact = TOKEN_INDEX.get(key);
        if (exact != null && Files.isRegularFile(exact)) return exact;

        Path fromCache = AudioDownloader.cachedFileFor(token);
        if (fromCache != null && Files.isRegularFile(fromCache)) return fromCache;

        if (TOKEN_INDEX.isEmpty())
            return directLookup(token);
        return null;
    }

    private static Path directLookup(String token) {
        Path root = Path.of(TrainBroadcastConfig.AUDIO_DIR.get());
        Path custom = findFile(root.resolve("custom"), token);
        if (custom != null) return custom;
        for (int i = CATEGORY_DIRS.length - 1; i >= 0; i--) {
            Path hit = findFile(root.resolve(CATEGORY_DIRS[i]), token);
            if (hit != null) return hit;
        }
        return null;
    }

    private static Path findFile(Path dir, String token) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        for (String ext : new String[]{".wav", ".ogg"}) {
            Path candidate = dir.resolve(token + ext);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    public static float cachedDurationSeconds(String token) {
        if (token == null || token.isBlank()) return -1.0F;
        String key = token.toLowerCase(Locale.ROOT);
        synchronized (DURATION_CACHE) {
            Float cached = DURATION_CACHE.get(key);
            if (cached != null) return cached;
        }
        probeDurationAsync(token, key);
        return -1.0F;
    }

    private static void probeDurationAsync(String token, String key) {
        if (!PROBING.add(key))
            return;
        SCAN_WORKER.submit(() -> {
            try {
                float value = probeDuration(token);
                if (value > 0.0F) {
                    synchronized (DURATION_CACHE) {
                        DURATION_CACHE.put(key, value);
                    }
                }
            } finally {
                PROBING.remove(key);
            }
        });
    }

    private static float probeDuration(String token) {
        Path path = resolveToken(token);
        if (path == null)
            return -1.0F;
        float wav = probeWavDuration(path);
        if (wav > 0.0F)
            return wav;
        try (AudioInputStream in = AudioSystem.getAudioInputStream(path.toFile())) {
            long frames = in.getFrameLength();
            float rate = in.getFormat().getSampleRate();
            if (frames > 0 && rate > 0.0F)
                return frames / rate;
        } catch (Exception ignored) {
        }
        return -1.0F;
    }

    private static float probeWavDuration(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            byte[] head = in.readNBytes(12);
            if (head.length < 12
                    || head[0] != 'R' || head[1] != 'I' || head[2] != 'F' || head[3] != 'F'
                    || head[8] != 'W' || head[9] != 'A' || head[10] != 'V' || head[11] != 'E')
                return -1.0F;
            long fileSize = Files.size(path);
            int channels = 0;
            int bits = 0;
            long rate = 0;
            long dataOffset = -1;
            long declaredData = -1;
            long pos = 12;
            byte[] chunk = new byte[8];
            while (pos + 8 <= fileSize) {
                int read = 0;
                while (read < 8) {
                    int n = in.read(chunk, read, 8 - read);
                    if (n < 0)
                        break;
                    read += n;
                }
                if (read < 8)
                    break;
                long size = u32(chunk, 4);
                boolean fmtChunk = chunk[0] == 'f' && chunk[1] == 'm' && chunk[2] == 't' && chunk[3] == ' ';
                boolean dataChunk = chunk[0] == 'd' && chunk[1] == 'a' && chunk[2] == 't' && chunk[3] == 'a';
                if (fmtChunk && size >= 16) {
                    byte[] fmt = in.readNBytes(16);
                    if (fmt.length < 16)
                        break;
                    channels = (int) u16(fmt, 2);
                    rate = u32(fmt, 4);
                    bits = (int) u16(fmt, 14);
                    long padded = size + (size & 1);
                    if (!skipFully(in, padded - 16))
                        break;
                    pos += 8 + padded;
                    continue;
                }
                if (dataChunk) {
                    dataOffset = pos + 8;
                    declaredData = size;
                    break;
                }
                long padded = size + (size & 1);
                if (padded < 0 || padded > fileSize - pos - 8)
                    break;
                if (!skipFully(in, padded))
                    break;
                pos += 8 + padded;
            }
            if (dataOffset < 0 || channels <= 0 || rate <= 0 || bits <= 0)
                return -1.0F;
            long available = fileSize - dataOffset;
            long dataBytes = declaredData > 0 ? Math.min(declaredData, available) : available;
            float bytesPerFrame = channels * (bits / 8.0F);
            if (dataBytes <= 0 || bytesPerFrame <= 0.0F)
                return -1.0F;
            return (float) (dataBytes / bytesPerFrame / rate);
        } catch (IOException e) {
            return -1.0F;
        }
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
            | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static boolean skipFully(InputStream in, long count) throws IOException {
        long remaining = count;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() < 0)
                    return false;
                skipped = 1;
            }
            remaining -= skipped;
        }
        return true;
    }
}
