package com.trainbroadcast;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLHandshakeException;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;

import org.slf4j.Logger;

import net.neoforged.fml.loading.FMLPaths;

/**
 * 从伴生管理台 {@code /api/mod/name-map} 拉取车站 / 线路的中英文名称映射。
 *
 * <p>使用上次同步的 version 做增量短路（ETag 同版本时服务端直接返回 unchanged），
 * 结果缓存在 {@code config/trainbroadcast/name-map-cache.json}，离线时继续可用。
 * 本管理器只负责数据；最终查询入口在 {@link StationDirectory}。
 */
public final class RemoteNameMapManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CACHE_FILE = FMLPaths.CONFIGDIR.get()
        .resolve("trainbroadcast").resolve("name-map-cache.json");
    private static final long RETRY_INTERVAL_MS = 30_000L;

    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "TrainBroadcast-NameMap");
        thread.setDaemon(true);
        return thread;
    });

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(8))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private static volatile State state = loadCache();
    private static volatile long lastAttempt;

    static {
        WORKER.scheduleWithFixedDelay(() -> {
            String base = state.sourceUrl();
            if (base == null || base.isBlank())
                base = RemoteAudioIndexManager.sourceUrl();
            refreshBlocking(base);
        }, 15, 300, TimeUnit.SECONDS);
    }

    public static String stationChineseName(String code) {
        NameEntry entry = lookup(state.stations(), code);
        if (entry != null)
            return entry.zh();
        if (code == null || code.isBlank())
            return "";
        String key = code.trim().toUpperCase(Locale.ROOT);
        // 组合站码：CW-08 可能只存在于 CW-08/SC-01，或反过来
        for (Map.Entry<String, NameEntry> candidate : state.stations().entrySet()) {
            for (String segment : candidate.getKey().split("/")) {
                if (segment.trim().equalsIgnoreCase(key))
                    return candidate.getValue().zh();
            }
        }
        return "";
    }

    public static String stationEnglishName(String code) {
        NameEntry entry = lookup(state.stations(), code);
        return entry == null ? "" : entry.en();
    }

    public static String lineChineseName(String code) {
        NameEntry entry = lookup(state.lines(), code);
        return entry == null ? "" : entry.zh();
    }

    /** 中文线路名 → 线路编号（例如 穹镜线 → SC）。 */
    public static String lineCodeForName(String displayName) {
        if (displayName == null || displayName.isBlank() || state.lines().isEmpty())
            return "";
        String target = displayName.trim();
        for (NameEntry entry : state.lines().values()) {
            if (entry.zh() != null && entry.zh().equalsIgnoreCase(target))
                return entry.code() == null ? "" : entry.code().toUpperCase(Locale.ROOT);
        }
        return "";
    }

    public static List<String> lineChineseNames() {
        List<String> result = new ArrayList<>();
        for (NameEntry entry : state.lines().values()) {
            if (entry.zh() != null && !entry.zh().isBlank() && !result.contains(entry.zh()))
                result.add(entry.zh());
        }
        result.sort(String.CASE_INSENSITIVE_ORDER);
        return result;
    }

    /** 请求立即刷新；同一地址 30 秒内不会重复请求。 */
    public static void requestRefresh(String rawBase) {
        String base = normalizeBase(rawBase);
        if (base.isEmpty())
            return;
        long now = System.currentTimeMillis();
        if (now - lastAttempt < RETRY_INTERVAL_MS && base.equals(state.sourceUrl()))
            return;
        lastAttempt = now;
        WORKER.execute(() -> refreshBlocking(base));
    }

    private static NameEntry lookup(Map<String, NameEntry> map, String code) {
        if (map == null || map.isEmpty() || code == null || code.isBlank())
            return null;
        return map.get(code.trim().toUpperCase(Locale.ROOT));
    }

    private static void refreshBlocking(String rawBase) {
        String base = normalizeBase(rawBase);
        if (base.isEmpty())
            return;
        String version = state.sourceUrl().equals(base) ? state.version() : "";
        String endpoint = base + "/api/mod/name-map";
        if (!version.isBlank())
            endpoint += "?version=" + URLEncoder.encode(version, StandardCharsets.UTF_8);

        HttpRequest request;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("User-Agent", "TrainBroadcast/" + TrainBroadcast.VERSION)
                .GET();
            if (!version.isBlank())
                builder.header("If-None-Match", "\"" + version + "\"");
            request = builder.build();
        } catch (IllegalArgumentException e) {
            return;
        }

        try {
            HttpResponse<String> response = send(request);
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                return;
            JsonObject root = GSON.fromJson(response.body(), JsonObject.class);
            if (root == null || !root.has("success") || !root.get("success").getAsBoolean())
                return;

            String nextVersion = text(root, "version");
            boolean unchanged = root.has("unchanged") && root.get("unchanged").getAsBoolean();
            if (unchanged) {
                if (!nextVersion.isBlank() && !nextVersion.equals(state.version()))
                    state = new State(base, nextVersion, state.stations(), state.lines());
                return;
            }

            Map<String, NameEntry> stations = parseEntries(root.get("stations"));
            Map<String, NameEntry> lines = parseEntries(root.get("lines"));
            State next = new State(base, nextVersion, Map.copyOf(stations), Map.copyOf(lines));
            state = next;
            saveCache(next);
            LOGGER.debug("Loaded remote name map from {} (stations={}, lines={}, version={})",
                base, stations.size(), lines.size(), nextVersion);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Failed to fetch remote name map from {}", base, e);
        }
    }

    private static HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (SSLHandshakeException e) {
            URI downgraded = downgradeToHttp(request.uri());
            if (downgraded == null)
                throw e;
            HttpRequest retry = HttpRequest.newBuilder(downgraded)
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("User-Agent", "TrainBroadcast/" + TrainBroadcast.VERSION)
                .GET()
                .build();
            return HTTP.send(retry, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private static URI downgradeToHttp(URI uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()))
            return null;
        try {
            return new URI("http", uri.getUserInfo(), uri.getHost(), uri.getPort(),
                uri.getPath(), uri.getQuery(), uri.getFragment());
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, NameEntry> parseEntries(JsonElement element) {
        Map<String, NameEntry> result = new LinkedHashMap<>();
        if (element == null || !element.isJsonObject())
            return result;
        for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            if (key.isEmpty())
                continue;
            JsonElement value = entry.getValue();
            String zh = "";
            String en = "";
            if (value != null && value.isJsonObject()) {
                JsonObject object = value.getAsJsonObject();
                zh = text(object, "zh");
                en = text(object, "en");
                String code = text(object, "code");
                if (!code.isBlank())
                    key = code;
            } else if (value != null && value.isJsonPrimitive()) {
                zh = value.getAsString();
            }
            result.put(key.toUpperCase(Locale.ROOT), new NameEntry(key, zh, en));
        }
        return result;
    }

    private static String text(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString().trim();
    }

    private static String normalizeBase(String raw) {
        if (raw == null)
            return "";
        String value = raw.trim();
        while (value.endsWith("/"))
            value = value.substring(0, value.length() - 1);
        if (!value.startsWith("http://") && !value.startsWith("https://"))
            return "";
        return value;
    }

    private static State loadCache() {
        if (!Files.isRegularFile(CACHE_FILE))
            return State.EMPTY;
        try {
            String json = Files.readString(CACHE_FILE, StandardCharsets.UTF_8);
            JsonObject root = GSON.fromJson(json, JsonObject.class);
            if (root == null)
                return State.EMPTY;
            return new State(
                normalizeBase(text(root, "sourceUrl")),
                text(root, "version"),
                Map.copyOf(parseEntries(root.get("stations"))),
                Map.copyOf(parseEntries(root.get("lines"))));
        } catch (Exception e) {
            LOGGER.debug("Failed to read name map cache {}", CACHE_FILE, e);
            return State.EMPTY;
        }
    }

    private static void saveCache(State value) {
        try {
            Files.createDirectories(CACHE_FILE.getParent());
            JsonObject root = new JsonObject();
            root.addProperty("sourceUrl", value.sourceUrl());
            root.addProperty("version", value.version());
            root.add("stations", toJson(value.stations()));
            root.add("lines", toJson(value.lines()));
            Files.writeString(CACHE_FILE, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.debug("Failed to write name map cache {}", CACHE_FILE, e);
        }
    }

    private static JsonObject toJson(Map<String, NameEntry> entries) {
        JsonObject object = new JsonObject();
        for (NameEntry entry : entries.values()) {
            JsonObject item = new JsonObject();
            item.addProperty("code", entry.code());
            item.addProperty("zh", entry.zh());
            item.addProperty("en", entry.en());
            object.add(entry.code(), item);
        }
        return object;
    }

    public record NameEntry(String code, String zh, String en) {
    }

    private record State(String sourceUrl, String version,
                         Map<String, NameEntry> stations, Map<String, NameEntry> lines) {
        static final State EMPTY = new State("", "", Map.of(), Map.of());
    }

    private RemoteNameMapManager() {
    }
}
