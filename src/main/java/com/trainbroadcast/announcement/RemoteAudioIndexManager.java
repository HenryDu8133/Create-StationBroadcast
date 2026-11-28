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
import java.util.regex.Matcher;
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
            if (file == null)
                file = findLooseFile(snapshot, token);
            if (file != null)
                result.put(token, new RemoteClip(file.url(), file.hash()));
        }
        return Map.copyOf(result);
    }

    /**
     * 把模板生成的 token 换成音频索引里的实际文件名（模糊匹配命中时）。
     *
     * <p>这样客户端后续的本地查找、缓存命名、直连 URL 兜底都用正确名字，
     * 不会因为车次名带空格/引号而一直播不出来。
     */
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
    // 模糊匹配：车次名/站名带空格、全角、括号等特殊字符时，音频文件名通常已被清洗过
    // ------------------------------------------------------------------

    /** 车次号形态：最多 4 个字母 + 可选分隔符 + 数字（1150 / GMN-350 / K123）。 */
    private static final Pattern TRAIN_CODE =
        Pattern.compile("(?i)[a-z]{0,4}[-_]?\\d{1,6}");
    /** 字母紧跟数字：GMN350，用于尝试补出连字符。 */
    private static final Pattern LETTERS_DIGITS =
        Pattern.compile("(?i)^([a-z]{1,4})(\\d{1,6})$");
    /** 字母 + 分隔符 + 数字：GMN-350，用于尝试去掉连字符。 */
    private static final Pattern LETTERS_SEP_DIGITS =
        Pattern.compile("(?i)^([a-z]{1,4})[-_](\\d{1,6})$");
    /** 清洗音频文件名时通常会被丢弃的字符。 */
    private static final Pattern ILLEGAL_CHARS =
        Pattern.compile("[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}A-Za-z0-9\\-_]");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u3000]+");
    /** 开头的车次号（1210-Q1L奔腾 → 1210；GMN-350 → GMN-350）。 */
    private static final Pattern LEADING_CODE =
        Pattern.compile("(?i)^[a-z]{0,4}[-_]?\\d{1,6}");

    /** 精确匹配失败时按常见清洗规则生成候选，逐个尝试。 */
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
            // 干净 token 只做“分隔符增删”，避免把 ja-CK-02 这类误配到别的音频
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
        // 有些音频库会保留显示名里的空格（ja-1210 Q1L奔腾）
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

    /**
     * 车次显示名常带附加说明（{@code 1210-Q1L奔腾}），而音频库通常只按车次号命名
     * （{@code ja-1210}）。这里补一个“开头车次号”的候选。
     */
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

    /**
     * 索引里与给定 token 相近的已存在音频（用于诊断“车次音频为何没匹配上”）。
     * 只按前缀扫一遍，缺失日志触发时才调用。
     */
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

    /** 是否含可能被音频文件名清洗掉的字符（空白、全角符号、括号、斜杠等）。 */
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

    /**
     * 全名匹配：只有与索引项完整同名（忽略大小写）的 token 才会命中。
     * 不做任何忽略连字符/下划线的模糊匹配，避免把 schwait1 之类的片段
     * 误匹配到线路或站码音频。
     */
    private static AudioFile findFile(Cache snapshot, String token) {
        Map<String, AudioFile> files = snapshot.files();
        String key = token.trim().toLowerCase(Locale.ROOT);
        return files.get(key);
    }

    /**
     * 把站码补全成索引里的完整站码：CK-02 → CK-02/HC-01、CE-01 → CE-01/CEH-04/TS-01/YH-02。
     * 这样模板渲染出的 token 就能与音频文件全名精确匹配。
     */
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
