package com.trainbroadcast.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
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

    /** Unified token → Path index covering all three lookup layers. */
    private static final Map<String, Path> TOKEN_INDEX = new HashMap<>();
    /** token → clip length in seconds, or -1 when it cannot be probed (e.g. Ogg). */
    private static final Map<String, Float> DURATION_CACHE = new HashMap<>();

    private static volatile long lastRescanMs;

    private AudioManager() {}

    /** Rebuilds the token → file index across all three lookup layers. */
    public static synchronized void rescan() {
        TOKEN_INDEX.clear();
        DURATION_CACHE.clear();
        Path root = Path.of(TrainBroadcastConfig.AUDIO_DIR.get());

        // Layer 3 (lowest priority): pack defaults Music → Voice → Beep → Station
        if (Files.isDirectory(root)) {
            for (String sub : CATEGORY_DIRS) scanDir(root.resolve(sub));
        }

        // Layer 2: HTTP cache (downloaded files), organized by category just like
        // the pack defaults so a user can inspect/copy files easily.
        Path cacheRoot = Path.of(TrainBroadcastConfig.AUDIO_CACHE_DIR.get());
        if (Files.isDirectory(cacheRoot)) {
            try (Stream<Path> dirs = Files.list(cacheRoot)) {
                dirs.filter(Files::isDirectory).forEach(AudioManager::scanDir);
            } catch (IOException e) {
                LOGGER.debug("HTTP cache scan failed", e);
            }
        }

        // Layer 1 (highest priority): user custom override directory.
        if (Files.isDirectory(root)) {
            scanDir(root.resolve("custom"));
        }

        lastRescanMs = System.currentTimeMillis();
        LOGGER.info("TrainBroadcast audio index: {} files (custom/cache/Music/Voice/Beep/Station)",
            TOKEN_INDEX.size());
    }

    private static void scanDir(Path dir) {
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
                TOKEN_INDEX.put(token.toLowerCase(Locale.ROOT), f);
            });
        } catch (IOException e) {
            LOGGER.warn("Failed to scan audio directory {}", dir, e);
        }
    }

    /** Resolves a token to its WAV/OGG file across all three layers. Returns null when missing. */
    public static Path resolveToken(String token) {
        if (token == null || token.isBlank()) return null;
        rescanIfNeeded();
        String key = token.toLowerCase(Locale.ROOT);

        Path exact = TOKEN_INDEX.get(key);
        if (exact != null && Files.isRegularFile(exact)) return exact;

        // Fuzzy lookup: ignore dash/underscore separators for "ch_fc1" == "ch-fc1" etc.
        String norm = key.replace("-", "").replace("_", "");
        for (Map.Entry<String, Path> e : TOKEN_INDEX.entrySet()) {
            if (e.getKey().replace("-", "").replace("_", "").equals(norm)
                    && Files.isRegularFile(e.getValue()))
                return e.getValue();
        }

        // Last-ditch: check the HTTP cache directory directly (in case a file
        // landed on disk between two rescan() calls from a parallel download).
        Path fromCache = AudioDownloader.cachedFileFor(token);
        if (fromCache != null && Files.isRegularFile(fromCache)) {
            TOKEN_INDEX.putIfAbsent(key, fromCache);
            return fromCache;
        }
        return null;
    }

    /**
     * Clip length in seconds for a locally resolvable token, or {@code -1} when it
     * is unknown (not downloaded yet, or a format {@code javax.sound} cannot probe).
     * Used by the sequencer to align late-joining clients with the server timeline.
     */
    public static float durationSeconds(String token) {
        if (token == null || token.isBlank()) return -1.0F;
        String key = token.toLowerCase(Locale.ROOT);
        Float cached = DURATION_CACHE.get(key);
        if (cached != null) return cached;

        float value = -1.0F;
        Path path = resolveToken(token);
        if (path != null) {
            try (AudioInputStream in = AudioSystem.getAudioInputStream(path.toFile())) {
                long frames = in.getFrameLength();
                float rate = in.getFormat().getSampleRate();
                if (frames > 0 && rate > 0.0F) value = frames / rate;
            } catch (Exception ignored) {
                // Ogg (and anything else javax.sound cannot read) stays unknown.
            }
        }
        DURATION_CACHE.put(key, value);
        return value;
    }

    private static void rescanIfNeeded() {
        long now = System.currentTimeMillis();
        if (TOKEN_INDEX.isEmpty() || now - lastRescanMs > 30_000L) rescan();
    }
}
