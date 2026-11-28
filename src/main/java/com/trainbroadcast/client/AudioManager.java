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

/**
 * Client-side token index for the 4-category (Music/Voice/Beep/Station)
 * directory convention that pack authors use for "活字印刷术" audio packs.
 *
 * <p>Playback itself lives in {@link AnnouncementSequencer}: each resolved
 * token is streamed through the vanilla sound engine rather than being written
 * to an exclusive audio device, so the game's volume sliders and positional
 * audio apply.
 *
 * <h3>3-layer token lookup (first hit wins; later scans overwrite earlier ones)</h3>
 * <ol>
 *   <li><b>Custom override</b>: {@code <audioDir>/custom/<token>.wav} – the player's own
 *       private copy of a sound. Pack authors can never override this.</li>
 *   <li><b>HTTP cache</b>: {@code <cacheDir>/<category>/<token>.wav} – files downloaded on
 *       demand by {@link AudioDownloader} using the category prefix hint.</li>
 *   <li><b>Pack defaults</b>: {@code <audioDir>/{Music,Voice,Beep,Station}} – the four
 *       legacy category folders. Music &lt; Voice &lt; Beep &lt; Station priority within the
 *       pack layer (Station overwrites the others; useful for station overrides).</li>
 * </ol>
 */
@OnlyIn(Dist.CLIENT)
public class AudioManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Pack-default directories scanned at layer 3, in ASCENDING priority (last = highest). */
    static final String[] CATEGORY_DIRS = {
        "Music", "music",    // lowest – background/long clips
        "Voice", "voice",    // spoken fragments – zh- ja- en- etc.
        "Beep",  "beep",     // door bells, chimes – ksts fc1 fc2 doorwarn etc.
        "Station","station"  // highest – per-station recordings win any duplicate name
    };

    /**
     * Given a token name, guess which of the four category sub-directories it should
     * live under (for remote-URL construction + HTTP cache layout). If the token does
     * not match any known prefix it falls back to {@code Voice}.
     */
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
        // Heuristic: a token with ANY Chinese / Japanese CJK char is a station name
        // (most zh-CN station announcements are pure kanji like "新宿").
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN
                    || Character.UnicodeScript.of(c) == Character.UnicodeScript.HIRAGANA
                    || Character.UnicodeScript.of(c) == Character.UnicodeScript.KATAKANA)
                return "Station";
        }
        return "Voice";
    }

    /** Unified token → Path index covering all three lookup layers. 后台扫描，读侧只取快照。 */
    private static volatile Map<String, Path> TOKEN_INDEX = Map.of();
    /** token → clip length in seconds, or -1 when it cannot be probed (e.g. Ogg). */
    private static final Map<String, Float> DURATION_CACHE = new HashMap<>();
    /** 正在后台探测时长的 token，避免重复排队。 */
    private static final Set<String> PROBING = ConcurrentHashMap.newKeySet();

    /** 目录扫描/时长探测统一放到这条低优先级线程，客户端主线程只读快照。 */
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

    /** Rebuilds the token → file index across all three lookup layers (blocking; only for explicit reload). */
    public static synchronized void rescan() {
        Map<String, Path> index = new HashMap<>();

        // Layer 3 (lowest priority): pack defaults Music → Voice → Beep → Station
        Path root = Path.of(TrainBroadcastConfig.AUDIO_DIR.get());
        if (Files.isDirectory(root)) {
            for (String sub : CATEGORY_DIRS) scanDir(root.resolve(sub), index);
        }

        // Layer 2: HTTP cache (downloaded files), organized by category just like
        // the pack defaults so a user can inspect/copy files easily.
        Path cacheRoot = Path.of(TrainBroadcastConfig.AUDIO_CACHE_DIR.get());
        if (Files.isDirectory(cacheRoot)) {
            try (Stream<Path> dirs = Files.list(cacheRoot)) {
                dirs.filter(Files::isDirectory).forEach(dir -> scanDir(dir, index));
            } catch (IOException e) {
                LOGGER.debug("HTTP cache scan failed", e);
            }
        }

        // Layer 1 (highest priority): user custom override directory.
        if (Files.isDirectory(root)) {
            scanDir(root.resolve("custom"), index);
        }

        TOKEN_INDEX = Map.copyOf(index);
        lastRescanMs = System.currentTimeMillis();
        LOGGER.debug("TrainBroadcast audio index: {} files (custom/cache/Music/Voice/Beep/Station)",
            TOKEN_INDEX.size());
    }

    /** 启动/定时触发的后台扫描；已有扫描在跑时直接忽略。 */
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

    /** 客户端每 tick 调用：索引为空或过期时在后台补一次扫描，不阻塞主线程。 */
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
                // Later scans overwrite earlier hits so priority ordering is correct.
                index.put(token.toLowerCase(Locale.ROOT), f);
            });
        } catch (IOException e) {
            LOGGER.warn("Failed to scan audio directory {}", dir, e);
        }
    }

    /** Resolves a token to its WAV/OGG file across all three layers. Returns null when missing. */
    public static Path resolveToken(String token) {
        if (token == null || token.isBlank()) return null;
        String key = token.toLowerCase(Locale.ROOT);

        // 只用完全同名匹配，避免把相近片段的音频错配到别的 token 上。
        Path exact = TOKEN_INDEX.get(key);
        if (exact != null && Files.isRegularFile(exact)) return exact;

        // Last-ditch: check the HTTP cache directory directly (in case a file
        // landed on disk between two rescan() calls from a parallel download).
        Path fromCache = AudioDownloader.cachedFileFor(token);
        if (fromCache != null && Files.isRegularFile(fromCache)) return fromCache;

        // 首次启动索引还没建好时，按优先级精确探测一次，保证 custom/资源包不丢优先级。
        if (TOKEN_INDEX.isEmpty())
            return directLookup(token);
        return null;
    }

    /** 不依赖目录扫描的精确路径探测（只做几次 stat）：custom > 缓存 > Station..Music。 */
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

    /**
     * 已缓存的片段时长（秒）；未探测过时返回 {@code -1} 并在后台排队探测。
     *
     * <p>播放指令是在客户端主线程处理的，这里绝不能同步打开文件解析音频头，
     * 否则一次多 token 的播报会明显卡一下。
     */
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
                // 只缓存探测成功的值：文件晚些才下载完成时，下次播放还能重新探测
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
        // WAV 自己解析：活字印刷术里有不少流式写入的文件，头部长度字段是占位值
        // （0xFFFFFF00 / 极小值），直接用 javax.sound 的 frameLength 会得到
        // 十几小时或 0 秒，导致中途进入播报时定位错乱。
        float wav = probeWavDuration(path);
        if (wav > 0.0F)
            return wav;
        try (AudioInputStream in = AudioSystem.getAudioInputStream(path.toFile())) {
            long frames = in.getFrameLength();
            float rate = in.getFormat().getSampleRate();
            if (frames > 0 && rate > 0.0F)
                return frames / rate;
        } catch (Exception ignored) {
            // Ogg（以及 javax.sound 读不了的格式）保持未知
        }
        return -1.0F;
    }

    /** 扫描 WAV 的 fmt/data chunk，把 data 长度收敛到文件实际大小后算出时长。 */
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
