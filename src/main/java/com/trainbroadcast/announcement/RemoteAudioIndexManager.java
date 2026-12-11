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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;

import net.minecraft.network.chat.Component;

import org.slf4j.Logger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import net.neoforged.fml.loading.FMLPaths;

public final class RemoteAudioIndexManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_FILES = 20_000;
    private static final int MAX_CLIENT_TOKENS = 8_192;
    // 客户端解析格式版本：解析逻辑变更时递增，使旧的本地缓存失效并强制全量重新解析。
    // 服务端 version 仅由服务端文件集计算，无法反映客户端解析逻辑的变化。
    private static final int CACHE_FORMAT = 2;
    private static final Path CACHE_FILE = FMLPaths.CONFIGDIR.get()
        .resolve("create_stationbroadcast").resolve("audio-index-cache.json");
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
        cache.all().stream()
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

    public static String resolveDelayReason(String reason) {
        String value = reason == null || reason.isBlank()
            ? "default_delay" : reason.trim().toLowerCase(Locale.ROOT);
        // 这三个原因已单独制作音频，直接使用；
        // 其他原因若音频库缺失则统一回退到 default_delay（运行影响）。
        if ("derailed".equals(value) || "track".equals(value) || "ops".equals(value))
            return value;
        if (!clipsForTokens(List.of("ja-" + value, "ch-" + value)).isEmpty())
            return value;
        return "default_delay";
    }

    public static Map<String, RemoteClip> clipsForTokens(List<String> tokens) {
        Map<String, RemoteClip> result = new LinkedHashMap<>();
        Cache snapshot = cache;
        for (String token : tokens) {
            if (token == null || token.isBlank())
                continue;
            AudioFile file = findFile(snapshot, token);
            if (file == null)
                file = findLooseFile(snapshot, token);
            if (file != null)
                result.put(token, new RemoteClip(file.url(), file.hash()));
        }
        return Map.copyOf(result);
    }

    public static List<String> canonicalTokens(List<String> tokens) {
        if (tokens == null || tokens.isEmpty())
            return tokens;
        Cache snapshot = cache;
        List<String> out = new ArrayList<>(tokens.size());
        for (String token : tokens) {
            if (token == null || token.isBlank()) {
                out.add(token);
                continue;
            }
            AudioFile exact = findFile(snapshot, token);
            if (exact != null) {
                out.add(exact.token());
                continue;
            }
            AudioFile loose = findLooseFile(snapshot, token);
            out.add(loose != null ? loose.token() : token);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    private static final Pattern TRAIN_CODE =
        Pattern.compile("(?i)[a-z]{0,4}[-_]?\\d{1,6}");
    private static final Pattern LETTERS_DIGITS =
        Pattern.compile("(?i)^([a-z]{1,4})(\\d{1,6})$");
    private static final Pattern LETTERS_SEP_DIGITS =
        Pattern.compile("(?i)^([a-z]{1,4})[-_](\\d{1,6})$");
    private static final Pattern ILLEGAL_CHARS =
        Pattern.compile("[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}A-Za-z0-9\\-_]");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u3000]+");
    private static final Pattern LEADING_CODE =
        Pattern.compile("(?i)^[a-z]{0,4}[-_]?\\d{1,6}");

    private static AudioFile findLooseFile(Cache snapshot, String token) {
        for (String variant : looseVariants(token)) {
            AudioFile hit = findFile(snapshot, variant);
            if (hit != null)
                return hit;
        }
        return null;
    }

    private static List<String> looseVariants(String token) {
        List<String> out = new ArrayList<>();
        String trimmed = token.trim();
        int dash = trimmed.indexOf('-');
        String prefix = dash > 0 ? trimmed.substring(0, dash + 1) : "";
        String body = dash > 0 ? trimmed.substring(dash + 1) : trimmed;
        if (body.isEmpty())
            return out;

        String half = TrainNameTokens.toHalfWidth(body).trim();
        if (!hasSpecialChars(half)) {
            Matcher sep = LETTERS_SEP_DIGITS.matcher(half);
            if (sep.matches())
                addVariant(out, prefix, sep.group(1) + sep.group(2));
            Matcher plain = LETTERS_DIGITS.matcher(half);
            if (plain.matches())
                addVariant(out, prefix, plain.group(1) + "-" + plain.group(2));
            addVariant(out, prefix, half.replace("-", "").replace("_", ""));
            addLeadingCodeVariants(out, prefix, half);
            return out;
        }

        addVariant(out, prefix, half);
        String noSpace = WHITESPACE.matcher(half).replaceAll("");
        addVariant(out, prefix, noSpace);
        addVariant(out, prefix, WHITESPACE.matcher(half).replaceAll("-"));
        addVariant(out, prefix, WHITESPACE.matcher(half).replaceAll("_"));
        String stripped = ILLEGAL_CHARS.matcher(half).replaceAll("");
        addVariant(out, prefix, stripped);
        addVariant(out, prefix, stripped.replaceAll("[-_]+", ""));
        addVariant(out, prefix, stripped.replace('-', ' '));

        Matcher code = TRAIN_CODE.matcher(noSpace);
        if (code.find()) {
            addVariant(out, prefix, code.group());
            String digits = code.group().replaceAll("\\D+", "");
            if (!digits.isEmpty() && !digits.equals(code.group()))
                addVariant(out, prefix, digits);
        }
        addLeadingCodeVariants(out, prefix, noSpace);
        return out;
    }

    private static void addLeadingCodeVariants(List<String> out, String prefix, String body) {
        if (body == null || body.isBlank())
            return;
        Matcher lead = LEADING_CODE.matcher(body);
        if (!lead.find())
            return;
        String code = lead.group();
        if (code.length() >= body.length())
            return;
        addVariant(out, prefix, code);
        String digits = code.replaceAll("\\D+", "");
        if (!digits.isEmpty() && !digits.equals(code))
            addVariant(out, prefix, digits);
    }

    public static List<String> similarTokens(String token, int limit) {
        List<String> result = new ArrayList<>();
        if (token == null || token.isBlank() || limit <= 0)
            return result;
        String key = token.trim().toLowerCase(Locale.ROOT);
        int dash = key.indexOf('-');
        String prefix = dash > 0 ? key.substring(0, dash + 1) : "";
        String body = dash > 0 ? key.substring(dash + 1) : key;
        Matcher lead = LEADING_CODE.matcher(body);
        String probe = prefix + (lead.find() ? lead.group() : body);
        for (AudioFile file : cache.files().values()) {
            String name = file.token();
            if (name == null)
                continue;
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.startsWith(probe)) {
                result.add(name);
                if (result.size() >= limit)
                    break;
            }
        }
        return result;
    }

    private static void addVariant(List<String> out, String prefix, String body) {
        if (body == null || body.isBlank())
            return;
        String candidate = prefix + body;
        if (!out.contains(candidate))
            out.add(candidate);
    }

    private static boolean hasSpecialChars(String body) {
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '-' || c == '_')
                continue;
            if (c >= '0' && c <= '9')
                continue;
            if (c >= 'a' && c <= 'z')
                continue;
            if (c >= 'A' && c <= 'Z')
                continue;
            Character.UnicodeScript script = Character.UnicodeScript.of(c);
            if (script == Character.UnicodeScript.HAN
                    || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA)
                continue;
            return true;
        }
        return false;
    }

    private static AudioFile findFile(Cache snapshot, String token) {
        Map<String, AudioFile> files = snapshot.files();
        String key = token.trim().toLowerCase(Locale.ROOT);
        return files.get(key);
    }

    public static String fullStationCode(String code) {
        if (code == null || code.isBlank())
            return code;
        String search = code.trim().toLowerCase(Locale.ROOT);
        String best = null;
        for (AudioFile file : cache.files().values()) {
            String token = file.token();
            int dash = token.indexOf('-');
            if (dash < 0 || dash + 1 >= token.length())
                continue;
            String body = token.substring(dash + 1);
            String lower = body.toLowerCase(Locale.ROOT);
            if (!lower.startsWith(search))
                continue;
            if (lower.length() > search.length()) {
                char next = lower.charAt(search.length());
                if (next != '/' && next != '-')
                    continue;
            }
            if (best == null || body.length() > best.length())
                best = body;
        }
        return best == null ? code.trim() : best;
    }

    private static RefreshResult refreshBlocking(String rawUrl) {
        String base;
        try {
            base = normalizeBaseUrl(rawUrl);
        } catch (IllegalArgumentException e) {
            return failure(rawUrl, Component.translatable(e.getMessage()));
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
            return failure(rawUrl, Component.translatable("create_stationbroadcast.audio.index.error.bad_endpoint"));
        }

        try {
            HttpResponse<String> response = sendIndexRequest(request);
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                return failure(rawUrl, Component.translatable("create_stationbroadcast.audio.index.error.http_status", response.statusCode()));

            JsonObject root = GSON.fromJson(response.body(), JsonObject.class);
            if (root == null || !root.has("success") || !root.get("success").getAsBoolean())
                return failure(rawUrl, Component.translatable("create_stationbroadcast.audio.index.error.invalid_response"));

            String version = stringValue(root, "version");
            String sourceUrl = stringValue(root, "sourceUrl");
            String effectiveBase = normalizedSourceBase(request.uri(), base);
            String assetBase = sourceUrl.isBlank() ? effectiveBase : normalizeAssetBase(sourceUrl, effectiveBase);
            boolean unchanged = root.has("unchanged") && root.get("unchanged").getAsBoolean();
            if (unchanged && sameSource && !previous.files().isEmpty()) {
                Cache next = new Cache(assetBase, version.isBlank() ? previous.version() : version,
                    previous.files(), previous.all());
                cache = next;
                saveCache(next);
                return success(next, true, Component.translatable("create_stationbroadcast.audio.index.unchanged", next.all().size()));
            }

            List<AudioFile> parsed = parseFiles(root.get("files"), assetBase);
            if (parsed.isEmpty())
                parsed = parseCategorizedTokens(root.get("categorizedTokens"), assetBase);
            if (parsed.isEmpty())
                return failure(rawUrl, Component.translatable("create_stationbroadcast.audio.index.error.no_entries"));

            Map<String, AudioFile> byToken = new LinkedHashMap<>();
            for (AudioFile file : parsed)
                byToken.put(file.token().toLowerCase(Locale.ROOT), file);
            Cache next = new Cache(assetBase, version, Map.copyOf(byToken), List.copyOf(parsed));
            cache = next;
            saveCache(next);
            return success(next, false, Component.translatable("create_stationbroadcast.audio.index.loaded", next.all().size()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(rawUrl, Component.translatable("create_stationbroadcast.audio.index.error.interrupted"));
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Failed to fetch remote audio index from {}", base, e);
            return failure(rawUrl, Component.translatable("create_stationbroadcast.audio.index.error.fetch_failed", String.valueOf(e.getMessage())));
        }
    }

    private static RefreshResult success(Cache value, boolean unchanged, Component notice) {
        Map<String, List<String>> categorized = new LinkedHashMap<>();
        value.all().stream()
            .limit(MAX_CLIENT_TOKENS)
            .forEach(file -> {
                String cat = file.category() == null || file.category().isBlank() ? "uncategorized" : file.category();
                categorized.computeIfAbsent(cat, k -> new ArrayList<>()).add(file.token());
            });
        categorized.values().forEach(list -> list.sort(String.CASE_INSENSITIVE_ORDER));
        return new RefreshResult(true, unchanged, value.sourceUrl(), value.version(), categorized, notice);
    }

    private static RefreshResult failure(String url, Component notice) {
        return new RefreshResult(false, false, url == null ? "" : url, cache.version(), Map.of(), notice);
    }

    private static String normalizeBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank())
            throw new IllegalArgumentException("create_stationbroadcast.audio.index.error.url_required");
        String value = rawUrl.trim();
        if (value.length() > 512)
            throw new IllegalArgumentException("create_stationbroadcast.audio.index.error.url_too_long");
        while (value.endsWith("/"))
            value = value.substring(0, value.length() - 1);

        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("create_stationbroadcast.audio.index.error.url_invalid");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException("create_stationbroadcast.audio.index.error.url_unsupported");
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

    private static List<AudioFile> parseFiles(JsonElement filesElement, String assetBase) {
        if (filesElement == null || !filesElement.isJsonArray())
            return List.of();

        JsonArray rows = filesElement.getAsJsonArray();
        if (rows.size() > MAX_FILES)
            return List.of();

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
            String category = stringValue(file, "category");
            parsed.put(categoryKey(category, token),
                new AudioFile(token, resolvedUrl, hash, category));
        }
        return List.copyOf(parsed.values());
    }

    private static List<AudioFile> parseCategorizedTokens(JsonElement categorizedElement, String assetBase) {
        if (categorizedElement == null || !categorizedElement.isJsonObject())
            return List.of();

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
                parsed.put(categoryKey(category, token),
                    new AudioFile(token, resolvedUrl, "", category));
                total++;
                if (total > MAX_FILES)
                    return List.of();
            }
        }
        return List.copyOf(parsed.values());
    }

    private static String categoryKey(String category, String token) {
        String cat = category == null ? "" : category.trim().toLowerCase(Locale.ROOT);
        return cat + "\u0000" + token.trim().toLowerCase(Locale.ROOT);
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
            if (disk == null || disk.files == null || disk.format != CACHE_FORMAT)
                return Cache.empty();
            Map<String, AudioFile> files = new LinkedHashMap<>();
            List<AudioFile> all = new ArrayList<>();
            for (AudioFile file : disk.files) {
                if (file != null && file.token() != null && file.url() != null) {
                    all.add(file);
                    files.put(file.token().toLowerCase(Locale.ROOT), file);
                }
            }
            return new Cache(
                disk.sourceUrl == null ? "" : disk.sourceUrl,
                disk.version == null ? "" : disk.version,
                Map.copyOf(files),
                List.copyOf(all));
        } catch (Exception e) {
            LOGGER.debug("Failed to load cached remote audio index", e);
            return Cache.empty();
        }
    }

    private static void saveCache(Cache value) {
        try {
            Files.createDirectories(CACHE_FILE.getParent());
            CacheFile disk = new CacheFile();
            disk.format = CACHE_FORMAT;
            disk.sourceUrl = value.sourceUrl();
            disk.version = value.version();
            disk.files = new ArrayList<>(value.all());
            Files.writeString(CACHE_FILE, GSON.toJson(disk));
        } catch (IOException e) {
            LOGGER.debug("Failed to save cached remote audio index", e);
        }
    }

    public record AudioFile(String token, String url, String hash, String category) {}
    public record RemoteClip(String url, String hash) {}
    public record RefreshResult(boolean success, boolean unchanged, String sourceUrl,
                                String version, Map<String, List<String>> categorizedTokens, Component notice) {
        public RefreshResult {
            categorizedTokens = Map.copyOf(categorizedTokens);
        }
    }

    private record Cache(String sourceUrl, String version, Map<String, AudioFile> files, List<AudioFile> all) {
        static Cache empty() {
            return new Cache("", "", Map.of(), List.of());
        }
    }

    private static final class CacheFile {
        int format;
        String sourceUrl;
        String version;
        List<AudioFile> files;
    }
}
