package com.trainbroadcast.announcement;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;

import org.slf4j.Logger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Server-side client for the management console's {@code /api/mod/audio-index}
 * endpoint. The manifest is metadata only; audio bytes are streamed by listeners
 * from the resolved per-file URLs when a token is played.
 */
public final class RemoteAudioIndexManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_FILES = 20_000;
    private static final int MAX_CLIENT_TOKENS = 8_192;
    /** 站码里的数字段，用于判断是否是多段站码（CE-13-HC-02）。 */
    private static final Pattern NUMERIC_GROUP = Pattern.compile("-\\d+");
    private static final Path CACHE_FILE = FMLPaths.CONFIGDIR.get()
        .resolve("trainbroadcast").resolve("audio-index-cache.json");
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "TrainBroadcast-AudioIndex");
        thread.setDaemon(true);
        return thread;
    });

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(8))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
    private static final HttpClient INSECURE_HTTP = buildInsecureClient();

    private static volatile Cache cache = loadCache();
    private static volatile long lastRefreshTime = 0;

    static {
        // Automatically fetch the index every 5 minutes if configured
        WORKER.scheduleWithFixedDelay(() -> {
            String url = cache.sourceUrl();
            if (url != null && !url.isBlank()) {
                refreshBlocking(url);
            }
        }, 1, 5, TimeUnit.MINUTES);
    }

    private RemoteAudioIndexManager() {}

    public static String sourceUrl() {
        return cache.sourceUrl();
    }

    public static String version() {
        return cache.version();
    }

    public static Map<String, List<String>> categorizedTokens() {
        Map<String, List<String>> result = new LinkedHashMap<>();
        cache.files().values().stream()
            .limit(MAX_CLIENT_TOKENS)
            .forEach(file -> {
                String cat = file.category() == null || file.category().isBlank() ? "uncategorized" : file.category();
                result.computeIfAbsent(cat, k -> new ArrayList<>()).add(file.token());
            });
        result.values().forEach(list -> list.sort(String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    public static CompletableFuture<RefreshResult> refresh(String rawUrl) {
        return CompletableFuture.supplyAsync(() -> refreshBlocking(rawUrl), WORKER);
    }

    public static Map<String, RemoteClip> clipsForTokens(List<String> tokens) {
        Map<String, RemoteClip> result = new LinkedHashMap<>();
        Cache snapshot = cache;
        for (String token : tokens) {
            if (token == null || token.isBlank())
                continue;
            AudioFile file = findFile(snapshot, token);
            if (file != null)
                result.put(token, new RemoteClip(file.url(), file.hash()));
        }
        return Map.copyOf(result);
    }

    /**
     * 多级归一化查找，对齐参考实现的 7 级匹配：
     * <ol>
     *   <li>精确（忽略大小写）；</li>
     *   <li>忽略 '-' / '_' / 空格的写法（ch-ce-13 ≈ ch_ce13）；</li>
     *   <li>站码前缀：ch-ce-13 命中 ch-ce-13-hc-02（取最短候选）；</li>
     *   <li>反向前缀：ch-ce-13-hc-02 命中 ch-ce-13；</li>
     *   <li>无语言前缀时补 ch-/ja- 再试一次。</li>
     * </ol>
     */
    private static AudioFile findFile(Cache snapshot, String token) {
        Map<String, AudioFile> files = snapshot.files();
        String key = token.trim().toLowerCase(Locale.ROOT);
        AudioFile exact = files.get(key);
        if (exact != null)
            return exact;

        String squashed = squash(key);
        if (squashed.isEmpty())
            return null;

        // 2. 忽略分隔符的写法
        AudioFile squashedMatch = null;
        for (Map.Entry<String, AudioFile> entry : files.entrySet()) {
            if (squash(entry.getKey()).equals(squashed)) {
                squashedMatch = entry.getValue();
                break;
            }
        }
        if (squashedMatch != null)
            return squashedMatch;

        // 3./4. 站码前后缀：只对含数字的站码启用，避免把纯字母线路名误配成车站
        if (containsDigitAfterPrefix(key)) {
            AudioFile prefixed = findStationByPrefix(files, key);
            if (prefixed != null)
                return prefixed;
            AudioFile reverse = findStationByReversePrefix(files, key);
            if (reverse != null)
                return reverse;
        }

        // 5. 裸站码：补语言前缀再试
        if (!key.contains("-")) {
            for (String lang : new String[]{"ch-", "ja-"}) {
                String candidate = lang + key;
                AudioFile direct = files.get(candidate);
                if (direct != null)
                    return direct;
                if (containsDigitAfterPrefix(candidate)) {
                    AudioFile byPrefix = findStationByPrefix(files, candidate);
                    if (byPrefix != null)
                        return byPrefix;
                }
            }
        }
        return null;
    }

    private static String squash(String value) {
        return value.replace("-", "").replace("_", "").replace(" ", "").toLowerCase(Locale.ROOT);
    }

    /** token 的语言前缀之后是否含数字（站码特征，如 ch-ck-02）。 */
    private static boolean containsDigitAfterPrefix(String value) {
        int dash = value.indexOf('-');
        String rest = dash >= 0 ? value.substring(dash + 1) : value;
        for (int i = 0; i < rest.length(); i++) {
            if (Character.isDigit(rest.charAt(i)))
                return true;
        }
        return false;
    }

    /** ch-ce-13 → ch-ce-13/hc-02：取最短的、以该站码为前缀的索引项。 */
    private static AudioFile findStationByPrefix(Map<String, AudioFile> files, String key) {
        AudioFile best = null;
        int bestLength = Integer.MAX_VALUE;
        for (Map.Entry<String, AudioFile> entry : files.entrySet()) {
            String candidate = entry.getKey();
            if (!isStationPrefix(key, candidate))
                continue;
            if (candidate.length() < bestLength) {
                best = entry.getValue();
                bestLength = candidate.length();
            }
        }
        return best;
    }

    /** key 必须是 candidate 的完整站码段，后面紧跟 '/'（共线站）或 '-'（多段站码）。 */
    private static boolean isStationPrefix(String key, String candidate) {
        if (!candidate.startsWith(key) || candidate.length() == key.length())
            return false;
        char next = candidate.charAt(key.length());
        return next == '-' || next == '/';
    }

    /** ch-ce-13-hc-02 → ch-ce-13：若该 token 以索引里的某个更短站码开头，取最长的那一个。 */
    private static AudioFile findStationByReversePrefix(Map<String, AudioFile> files, String key) {
        // 只有多段站码才允许退回更短前缀；否则 ja-CK-02 会被错误退回到线路 ja-CK。
        if (!isCompositeStationCode(key))
            return null;
        AudioFile best = null;
        int bestLength = -1;
        for (Map.Entry<String, AudioFile> entry : files.entrySet()) {
            String candidate = entry.getKey();
            if (candidate.length() >= key.length() || !key.startsWith(candidate))
                continue;
            // 更短的候选必须本身是带数字的站码，绝不能退回到纯字母线路名。
            if (!containsDigitAfterPrefix(candidate))
                continue;
            if (!candidate.endsWith("-") && candidate.length() < 4)
                continue;
            if (candidate.length() > bestLength) {
                best = entry.getValue();
                bestLength = candidate.length();
            }
        }
        return best;
    }

    /** 是否包含多个站码段（CE-13/HC-02 或 CE-13-HC-02），单段站码不算。 */
    private static boolean isCompositeStationCode(String key) {
        if (key.indexOf('/') >= 0)
            return true;
        var matcher = NUMERIC_GROUP.matcher(key);
        int groups = 0;
        while (matcher.find()) {
            if (++groups >= 2)
                return true;
        }
        return false;
    }

    private static RefreshResult refreshBlocking(String rawUrl) {
        String base;
        try {
            base = normalizeBaseUrl(rawUrl);
        } catch (IllegalArgumentException e) {
            return failure(rawUrl, "地址无效：" + e.getMessage());
        }

        Cache previous = cache;
        boolean sameSource = base.equals(previous.sourceUrl());
        String endpoint = base + "/api/mod/audio-index?hash=1";
        if (sameSource && !previous.version().isBlank())
            endpoint += "&version=" + URLEncoder.encode(previous.version(), StandardCharsets.UTF_8);

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("User-Agent", "TrainBroadcast/" + com.trainbroadcast.TrainBroadcast.VERSION)
                .GET()
                .build();
        } catch (IllegalArgumentException e) {
            return failure(rawUrl, "无法构造清单地址");
        }

        try {
            HttpResponse<String> response = sendIndexRequest(request);
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                return failure(rawUrl, "清单请求失败，HTTP " + response.statusCode());

            JsonObject root = GSON.fromJson(response.body(), JsonObject.class);
            if (root == null || !root.has("success") || !root.get("success").getAsBoolean())
                return failure(rawUrl, "服务端返回的音频清单无效");

            String version = stringValue(root, "version");
            String sourceUrl = stringValue(root, "sourceUrl");
            String effectiveBase = normalizedSourceBase(request.uri(), base);
            String assetBase = sourceUrl.isBlank() ? effectiveBase : normalizeAssetBase(sourceUrl, effectiveBase);
            boolean unchanged = root.has("unchanged") && root.get("unchanged").getAsBoolean();
            if (unchanged && sameSource && !previous.files().isEmpty()) {
                Cache next = new Cache(assetBase, version.isBlank() ? previous.version() : version, previous.files());
                cache = next;
                saveCache(next);
                return success(next, true, "音频清单未变化，共 " + next.files().size() + " 个 token");
            }

            Map<String, AudioFile> parsed = parseFiles(root.get("files"), assetBase);
            if (parsed.isEmpty())
                parsed = parseCategorizedTokens(root.get("categorizedTokens"), assetBase);
            if (parsed.isEmpty())
                return failure(rawUrl, "音频清单既没有 files，也没有 categorizedTokens");

            Cache next = new Cache(assetBase, version, Map.copyOf(parsed));
            cache = next;
            saveCache(next);
            return success(next, false, "已读取 " + next.files().size() + " 个音频 token");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(rawUrl, "清单请求被中断");
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Failed to fetch remote audio index from {}", base, e);
            return failure(rawUrl, "无法读取音频清单：" + e.getMessage());
        }
    }

    private static RefreshResult success(Cache value, boolean unchanged, String notice) {
        Map<String, List<String>> categorized = new LinkedHashMap<>();
        value.files().values().stream()
            .limit(MAX_CLIENT_TOKENS)
            .forEach(file -> {
                String cat = file.category() == null || file.category().isBlank() ? "uncategorized" : file.category();
                categorized.computeIfAbsent(cat, k -> new ArrayList<>()).add(file.token());
            });
        categorized.values().forEach(list -> list.sort(String.CASE_INSENSITIVE_ORDER));
        return new RefreshResult(true, unchanged, value.sourceUrl(), value.version(), categorized, notice);
    }

    private static RefreshResult failure(String url, String notice) {
        return new RefreshResult(false, false, url == null ? "" : url, cache.version(), Map.of(), notice);
    }

    private static String normalizeBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank())
            throw new IllegalArgumentException("请填写服务端根地址");
        String value = rawUrl.trim();
        if (value.length() > 512)
            throw new IllegalArgumentException("地址不能超过 512 个字符");
        while (value.endsWith("/"))
            value = value.substring(0, value.length() - 1);

        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("请使用完整的 http:// 或 https:// 地址");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException("只支持不带账号、查询参数或片段的 HTTP(S) 根地址");
        return value;
    }

    private static String resolveFileUrl(String base, String rawUrl) {
        try {
            URI fileUri = URI.create(rawUrl);
            URI resolved = fileUri.isAbsolute()
                ? fileUri
                : URI.create(base + "/").resolve(fileUri);
            String scheme = resolved.getScheme();
            if (resolved.getHost() == null || scheme == null
                    || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")))
                return null;
            String value = resolved.toString();
            return value.length() <= 2048 ? value : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String normalizeAssetBase(String sourceUrl, String fallback) {
        try {
            return normalizeBaseUrl(sourceUrl);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    private static Map<String, AudioFile> parseFiles(JsonElement filesElement, String assetBase) {
        if (filesElement == null || !filesElement.isJsonArray())
            return Map.of();

        JsonArray rows = filesElement.getAsJsonArray();
        if (rows.size() > MAX_FILES)
            return Map.of();

        Map<String, AudioFile> parsed = new LinkedHashMap<>();
        for (JsonElement row : rows) {
            if (!row.isJsonObject())
                continue;
            JsonObject file = row.getAsJsonObject();
            String token = stringValue(file, "token").trim();
            String rawFileUrl = stringValue(file, "url").trim();
            if (token.isEmpty() || token.length() > 256 || rawFileUrl.isEmpty())
                continue;
            String resolvedUrl = resolveFileUrl(assetBase, rawFileUrl);
            if (resolvedUrl == null)
                continue;
            String hash = stringValue(file, "hash").trim().toLowerCase(Locale.ROOT);
            if (!hash.matches("[0-9a-f]{32}"))
                hash = "";
            parsed.put(token.toLowerCase(Locale.ROOT),
                new AudioFile(token, resolvedUrl, hash, stringValue(file, "category")));
        }
        return parsed;
    }

    private static Map<String, AudioFile> parseCategorizedTokens(JsonElement categorizedElement, String assetBase) {
        if (categorizedElement == null || !categorizedElement.isJsonObject())
            return Map.of();

        JsonObject categories = categorizedElement.getAsJsonObject();
        Map<String, AudioFile> parsed = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, JsonElement> entry : categories.entrySet()) {
            if (!entry.getValue().isJsonArray())
                continue;
            String category = entry.getKey();
            for (JsonElement tokenElement : entry.getValue().getAsJsonArray()) {
                if (!tokenElement.isJsonPrimitive())
                    continue;
                String token = tokenElement.getAsString().trim();
                if (token.isEmpty() || token.length() > 256)
                    continue;
                String resolvedUrl = inferManagedAudioUrl(assetBase, category, token);
                if (resolvedUrl == null)
                    continue;
                parsed.put(token.toLowerCase(Locale.ROOT),
                    new AudioFile(token, resolvedUrl, "", category));
                total++;
                if (total > MAX_FILES)
                    return Collections.emptyMap();
            }
        }
        return parsed;
    }

    private static String inferManagedAudioUrl(String assetBase, String category, String token) {
        String safeCategory = encodePathSegment(category);
        String safeToken = encodePathSegment(token);
        if (safeCategory.isBlank() || safeToken.isBlank())
            return null;
        return resolveFileUrl(assetBase, "/media/audio/" + safeCategory + "/" + safeToken + ".wav");
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value == null ? "" : value.trim(), StandardCharsets.UTF_8)
            .replace("+", "%20");
    }

    private static String stringValue(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static HttpResponse<String> sendIndexRequest(HttpRequest request) throws IOException, InterruptedException {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (SSLHandshakeException e) {
            URI downgraded = downgradeToHttp(request.uri());
            if (downgraded == null)
                throw e;
            LOGGER.debug("TLS trust failed for {}, retrying over plain HTTP {}", request.uri(), downgraded);
            HttpRequest retry = HttpRequest.newBuilder(downgraded)
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("User-Agent", "TrainBroadcast/" + com.trainbroadcast.TrainBroadcast.VERSION)
                .GET()
                .build();
            return HTTP.send(retry, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private static URI downgradeToHttp(URI uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()))
            return null;
        try {
            return new URI(
                "http",
                uri.getUserInfo(),
                uri.getHost(),
                uri.getPort(),
                uri.getPath(),
                uri.getQuery(),
                uri.getFragment());
        } catch (Exception e) {
            return null;
        }
    }

    private static String normalizedSourceBase(URI requestUri, String fallback) {
        if (requestUri == null || requestUri.getScheme() == null || requestUri.getHost() == null)
            return fallback;
        try {
            URI base = new URI(requestUri.getScheme(), requestUri.getUserInfo(), requestUri.getHost(),
                requestUri.getPort(), null, null, null);
            return normalizeBaseUrl(base.toString());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static HttpClient buildInsecureClient() {
        try {
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                }

                @Override
                public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                    return new java.security.cert.X509Certificate[0];
                }
            }}, new SecureRandom());
            SSLParameters params = new SSLParameters();
            params.setEndpointIdentificationAlgorithm(null);
            return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .sslContext(sslContext)
                .sslParameters(params)
                .build();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to create insecure HTTP client", e);
        }
    }

    private static Cache loadCache() {
        if (!Files.isRegularFile(CACHE_FILE))
            return Cache.empty();
        try {
            CacheFile disk = GSON.fromJson(Files.readString(CACHE_FILE), CacheFile.class);
            if (disk == null || disk.files == null)
                return Cache.empty();
            Map<String, AudioFile> files = new LinkedHashMap<>();
            for (AudioFile file : disk.files) {
                if (file != null && file.token() != null && file.url() != null)
                    files.put(file.token().toLowerCase(Locale.ROOT), file);
            }
            return new Cache(
                disk.sourceUrl == null ? "" : disk.sourceUrl,
                disk.version == null ? "" : disk.version,
                Map.copyOf(files));
        } catch (Exception e) {
            LOGGER.debug("Failed to load cached remote audio index", e);
            return Cache.empty();
        }
    }

    private static void saveCache(Cache value) {
        try {
            Files.createDirectories(CACHE_FILE.getParent());
            CacheFile disk = new CacheFile();
            disk.sourceUrl = value.sourceUrl();
            disk.version = value.version();
            disk.files = new ArrayList<>(value.files().values());
            Files.writeString(CACHE_FILE, GSON.toJson(disk));
        } catch (IOException e) {
            LOGGER.debug("Failed to save cached remote audio index", e);
        }
    }

    public record AudioFile(String token, String url, String hash, String category) {}
    public record RemoteClip(String url, String hash) {}
    public record RefreshResult(boolean success, boolean unchanged, String sourceUrl,
                                String version, Map<String, List<String>> categorizedTokens, String notice) {
        public RefreshResult {
            categorizedTokens = Map.copyOf(categorizedTokens);
        }
    }

    private record Cache(String sourceUrl, String version, Map<String, AudioFile> files) {
        static Cache empty() {
            return new Cache("", "", Map.of());
        }
    }

    private static final class CacheFile {
        String sourceUrl;
        String version;
        List<AudioFile> files;
    }
}
