package com.trainbroadcast.client;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;

import javax.net.ssl.SSLHandshakeException;
import com.mojang.logging.LogUtils;
import com.trainbroadcast.TrainBroadcastConfig;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class AudioDownloader {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final Set<String> STREAMING = ConcurrentHashMap.newKeySet();
    private static final Map<String, Long> BLACKLIST = new ConcurrentHashMap<>();
    private static final long BLACKLIST_MS = TimeUnit.MINUTES.toMillis(30L);

    private static final AtomicInteger SUCCESS = new AtomicInteger();
    private static final AtomicInteger FAIL = new AtomicInteger();

    private static volatile HttpClient HTTP;
    private static ExecutorService WORKER = buildWorker(2);
    private static final ScheduledExecutorService REAPER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "TrainBroadcastDL-Reaper");
        t.setDaemon(true);
        return t;
    });

    static {
        REAPER.scheduleAtFixedRate(AudioDownloader::pruneBlacklist, 5L, 5L, TimeUnit.MINUTES);
    }

    private static ExecutorService buildWorker(int threads) {
        return Executors.newFixedThreadPool(Math.max(1, Math.min(16, threads)), r -> {
            Thread t = new Thread(r, "TrainBroadcastDL");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
    }

    public static synchronized void refreshParallelism() {
        int desired = TrainBroadcastConfig.DOWNLOAD_PARALLELISM.get();
        if (desired <= 0) desired = 2;
        WORKER.shutdown();
        WORKER = buildWorker(desired);
        HTTP = null;
    }

    private AudioDownloader() {}

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    public static void ensureAvailableAsync(String token) {
        if (token == null || token.isBlank()) return;
        if (!isRemoteEnabled()) return;
        Path cached = cachedFileFor(token);
        if (Files.isRegularFile(cached)) return;
        schedule(token);
    }

    public static Path fetchBlocking(String token, long timeoutMs) {
        Path p = AudioManager.resolveToken(token);
        if (p != null) return p;
        if (!isRemoteEnabled()) return null;
        CompletableFuture<Path> f = schedule(token);
        if (f == null) return null;
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    public static int prefetchMissing(Iterable<String> tokens) {
        int n = 0;
        for (String t : tokens) {
            Path local = AudioManager.resolveToken(t);
            if (local == null) { schedule(t); n++; }
        }
        return n;
    }

    public static int clearCache() {
        Path root = cacheRoot();
        if (!Files.isDirectory(root)) return 0;
        int[] count = {0};
        try (var s = Files.walk(root)) {
            s.filter(Files::isRegularFile).forEach(p -> {
                try { Files.delete(p); count[0]++; } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
        BLACKLIST.clear();
        return count[0];
    }

    public static int successCount() { return SUCCESS.get(); }
    public static int failCount()    { return FAIL.get(); }
    public static int inFlight()     { return IN_FLIGHT.size(); }

    static InputStream openStreaming(String token) throws IOException {
        return openStreaming(token, null, "");
    }

    static InputStream openStreaming(String token, String directUrl, String expectedHash) throws IOException {
        if ((directUrl == null || directUrl.isBlank()) && !isRemoteEnabled()) return null;
        long blacklistedAt = BLACKLIST.getOrDefault(token, 0L);
        if (blacklistedAt != 0L && System.currentTimeMillis() - blacklistedAt < BLACKLIST_MS) {
            return null;
        }
        URI uri = directUrl == null || directUrl.isBlank()
            ? buildUri(token) : buildDirectUri(directUrl);
        if (uri == null) return null;

        ResumableBodyStream body;
        try {
            body = new ResumableBodyStream(uri);
        } catch (HttpStatusException e) {
            if (e.status == 404 || e.status == 410)
                BLACKLIST.put(token, System.currentTimeMillis());
            throw e;
        }

        Path out = cachedFileFor(token);
        STREAMING.add(token);
        try {
            Files.createDirectories(out.getParent());
        } catch (IOException e) {
            return new StreamTracking(new PrefetchInputStream(body), token);
        }
        try {
            return new StreamTracking(new PrefetchInputStream(
                new CachingInputStream(body, out, expectedHash)), token);
        } catch (IOException | RuntimeException e) {
            STREAMING.remove(token);
            throw e instanceof IOException io ? io : new IOException(e);
        }
    }

    private static final class StreamTracking extends java.io.FilterInputStream {

        private final String token;
        private boolean closed;

        StreamTracking(InputStream in, String token) {
            super(in);
            this.token = token;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                if (!this.closed) {
                    this.closed = true;
                    STREAMING.remove(this.token);
                }
            }
        }
    }

    static boolean isCachedFile(Path path, String token) {
        return path != null && path.toAbsolutePath().normalize()
            .equals(cachedFileFor(token).toAbsolutePath().normalize());
    }

    static boolean cachedHashMatches(String token, String expectedHash) {
        if (expectedHash == null || expectedHash.isBlank())
            return true;
        try {
            Path hashPath = cachedFileFor(token).resolveSibling(cachedFileFor(token).getFileName() + ".md5");
            return Files.isRegularFile(hashPath)
                && expectedHash.equalsIgnoreCase(Files.readString(hashPath).trim());
        } catch (IOException e) {
            return false;
        }
    }

    private static final class CachingInputStream extends java.io.FilterInputStream {

        private final Path target;
        private final Path temp;
        private final java.io.OutputStream sink;
        private final String expectedHash;
        private final MessageDigest digest;
        private boolean complete;

        CachingInputStream(InputStream source, Path target, String expectedHash) throws IOException {
            super(source);
            this.target = target;
            this.temp = target.resolveSibling(target.getFileName() + ".part");
            this.expectedHash = expectedHash == null ? "" : expectedHash.trim().toLowerCase(java.util.Locale.ROOT);
            try {
                this.digest = MessageDigest.getInstance("MD5");
            } catch (NoSuchAlgorithmException e) {
                throw new IOException("MD5 digest is unavailable", e);
            }
            this.sink = Files.newOutputStream(this.temp,
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                java.nio.file.StandardOpenOption.WRITE);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b < 0) { finish(); } else { write(new byte[]{(byte) b}); }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n < 0) { finish(); } else { write(b, off, n); }
            return n;
        }

        private void write(byte[] b) {
            write(b, 0, b.length);
        }

        private void write(byte[] b, int off, int len) {
            try {
                this.sink.write(b, off, len);
                this.digest.update(b, off, len);
            } catch (IOException e) {
                LOGGER.debug("Cache tee failed for {}", this.target, e);
            }
        }

        private void finish() {
            if (this.complete) return;
            this.complete = true;
            try {
                this.sink.close();
                String actualHash = HexFormat.of().formatHex(this.digest.digest());
                if (!this.expectedHash.isEmpty() && !this.expectedHash.equals(actualHash)) {
                    Files.deleteIfExists(this.temp);
                    LOGGER.debug("Remote audio hash mismatch for {}", this.target.getFileName());
                    return;
                }
                try {
                    Files.move(this.temp, this.target,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(this.temp, this.target, StandardCopyOption.REPLACE_EXISTING);
                }
                writeHashSidecar(actualHash);
            } catch (IOException e) {
                LOGGER.debug("Could not finalize audio cache file {}", this.target, e);
            }
        }

        private void writeHashSidecar(String actualHash) {
            Path hashPath = this.target.resolveSibling(this.target.getFileName() + ".md5");
            try {
                if (this.expectedHash.isEmpty())
                    Files.deleteIfExists(hashPath);
                else
                    Files.writeString(hashPath, actualHash);
            } catch (IOException e) {
                LOGGER.debug("Could not save audio hash for {}", this.target, e);
            }
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                if (this.complete) return;
                try {
                    this.sink.close();
                } catch (IOException ignored) {
                }
                try {
                    Files.deleteIfExists(this.temp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static final class ResumableBodyStream extends InputStream {

        private static final int MAX_RETRIES = 8;

        private final URI uri;
        private InputStream body;
        private long delivered;
        private long expectedTotal = -1;
        private long skipAfterReconnect;
        private int retries;
        private boolean closed;

        ResumableBodyStream(URI uri) throws IOException {
            this.uri = uri;
            open(0);
        }

        private void open(long from) throws IOException {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(TrainBroadcastConfig.DOWNLOAD_TIMEOUT_SEC.get()))
                .header("User-Agent", "TrainBroadcast/" + com.trainbroadcast.TrainBroadcast.VERSION)
                .GET();
            if (from > 0)
                builder.header("Range", "bytes=" + from + "-");
            HttpResponse<InputStream> resp;
            try {
                resp = sendWithTlsFallback(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while resuming audio download", e);
            }
            int code = resp.statusCode();
            if (code == 416) {
                closeQuietly(resp.body());
                this.body = InputStream.nullInputStream();
                this.expectedTotal = from;
                this.skipAfterReconnect = 0;
                return;
            }
            if (code < 200 || code >= 300) {
                closeQuietly(resp.body());
                throw new HttpStatusException(code);
            }
            long length = resp.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (from == 0) {
                this.expectedTotal = length;
                this.skipAfterReconnect = 0;
            } else if (code == 200) {
                this.skipAfterReconnect = from;
                if (this.expectedTotal < 0)
                    this.expectedTotal = length;
            } else {
                this.skipAfterReconnect = 0;
                if (this.expectedTotal < 0 && length >= 0)
                    this.expectedTotal = from + length;
            }
            this.body = resp.body();
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0)
                return 0;
            if (this.closed)
                throw new IOException("closed");
            while (true) {
                try {
                    int n = this.body.read(b, off, len);
                    if (n < 0) {
                        if (this.expectedTotal >= 0 && this.delivered < this.expectedTotal
                                && this.retries < MAX_RETRIES) {
                            this.retries++;
                            reconnect();
                            continue;
                        }
                        return -1;
                    }
                    this.delivered += n;
                    return n;
                } catch (IOException e) {
                    if (this.closed || this.retries >= MAX_RETRIES)
                        throw e;
                    this.retries++;
                    reconnect();
                }
            }
        }

        private void reconnect() throws IOException {
            closeQuietly(this.body);
            LOGGER.debug("TrainBroadcast audio stream interrupted early, resuming from byte {} ({})", this.delivered, this.uri);
            open(this.delivered);
            long skip = this.skipAfterReconnect;
            this.skipAfterReconnect = 0;
            if (skip > 0)
                discard(skip);
        }

        private void discard(long count) throws IOException {
            byte[] buf = new byte[16 * 1024];
            long remaining = count;
            while (remaining > 0) {
                int n = this.body.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (n < 0)
                    throw new java.io.EOFException("Resume skip reached EOF early");
                remaining -= n;
            }
        }

        @Override
        public void close() throws IOException {
            this.closed = true;
            closeQuietly(this.body);
        }

        private static void closeQuietly(InputStream stream) {
            if (stream == null)
                return;
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static final class HttpStatusException extends IOException {
        final int status;

        HttpStatusException(int status) {
            super("HTTP " + status);
            this.status = status;
        }
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    static boolean isRemoteEnabled() {
        String base = TrainBroadcastConfig.AUDIO_REPO_BASE_URL.get();
        return base != null && !base.isBlank();
    }

    static CompletableFuture<Path> schedule(String token) {
        if (STREAMING.contains(token)) return null;
        if (!IN_FLIGHT.add(token)) return null;
        long now = System.currentTimeMillis();
        Long blacklistedAt = BLACKLIST.get(token);
        if (blacklistedAt != null && now - blacklistedAt < BLACKLIST_MS) {
            IN_FLIGHT.remove(token);
            return null;
        }
        return CompletableFuture.supplyAsync(() -> downloadOne(token), WORKER)
            .whenComplete((ok, ex) -> IN_FLIGHT.remove(token));
    }

    private static Path downloadOne(String token) {
        try {
            Path out = cachedFileFor(token);
            Files.createDirectories(out.getParent());
            URI uri = buildUri(token);
            if (uri == null) { FAIL.incrementAndGet(); return null; }

            HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(TrainBroadcastConfig.DOWNLOAD_TIMEOUT_SEC.get()))
                .header("User-Agent", "TrainBroadcast/" + com.trainbroadcast.TrainBroadcast.VERSION)
                .GET()
                .build();

            HttpResponse<java.nio.file.Path> resp = sendWithTlsFallback(req,
                HttpResponse.BodyHandlers.ofFile(out,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                    java.nio.file.StandardOpenOption.WRITE));

            if (resp.statusCode() >= 200 && resp.statusCode() < 300
                    && Files.isRegularFile(resp.body()) && Files.size(resp.body()) > 0) {
                Path downloaded = resp.body();
                if (!downloaded.getFileName().toString().equals(out.getFileName().toString())) {
                    try {
                        Files.move(downloaded, out,
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                        Files.move(downloaded, out, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                BLACKLIST.remove(token);
                SUCCESS.incrementAndGet();
                return out;
            }
            if (resp.statusCode() == 404 || resp.statusCode() == 410) {
                BLACKLIST.put(token, System.currentTimeMillis());
            }
            FAIL.incrementAndGet();
            return null;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            LOGGER.debug("Failed to download audio token {}: {}", token, e.toString());
            FAIL.incrementAndGet();
            return null;
        }
    }

    private static HttpClient client() {
        HttpClient h = HTTP;
        if (h == null) {
            synchronized (AudioDownloader.class) {
                h = HTTP;
                if (h == null) {
                    HTTP = h = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(TrainBroadcastConfig.DOWNLOAD_TIMEOUT_SEC.get()))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .executor(WORKER)
                        .build();
                }
            }
        }
        return h;
    }

    private static <T> HttpResponse<T> sendWithTlsFallback(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        try {
            return client().send(request, handler);
        } catch (SSLHandshakeException e) {
            URI downgraded = downgradeToHttp(request.uri());
            if (downgraded == null)
                throw e;
            LOGGER.warn("TLS trust failed for {}, retrying over plain HTTP {}", request.uri(), downgraded);
            HttpRequest.Builder retry = HttpRequest.newBuilder(downgraded)
                .timeout(Duration.ofSeconds(TrainBroadcastConfig.DOWNLOAD_TIMEOUT_SEC.get()))
                .header("User-Agent", "TrainBroadcast/" + com.trainbroadcast.TrainBroadcast.VERSION)
                .GET();
            return client().send(retry.build(), handler);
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

    static URI buildUri(String token) {
        String base   = TrainBroadcastConfig.AUDIO_REPO_BASE_URL.get();
        String branch = TrainBroadcastConfig.AUDIO_REPO_BRANCH.get();
        String lang   = TrainBroadcastConfig.LANGUAGE.get();
        String cat    = AudioManager.categoryFor(token);
        String tmpl   = TrainBroadcastConfig.AUDIO_FILE_URL_TEMPLATE.get();

        Matcher m = PLACEHOLDER.matcher(tmpl);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(tmpl, last, m.start());
            String key = m.group(1);
            String v = switch (key) {
                case "base"     -> base;
                case "branch"   -> branch;
                case "lang"     -> lang;
                case "category" -> cat;
                case "token"    -> token;
                case "ext"      -> "wav";
                default         -> "";
            };
            sb.append(java.net.URLEncoder.encode(v, java.nio.charset.StandardCharsets.UTF_8)
                    .replace("+", "%20"));
            last = m.end();
        }
        sb.append(tmpl, last, tmpl.length());

        String joined = sb.toString();
        if (!joined.toLowerCase().endsWith(".wav") && !joined.toLowerCase().endsWith(".ogg"))
            joined = joined + ".wav";
        int scheme = joined.indexOf("://");
        if (scheme > 0) {
            String head = joined.substring(0, scheme + 3);
            String tail = joined.substring(scheme + 3).replaceAll("/+", "/");
            joined = head + tail;
        }
        try {
            return URI.create(joined);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Invalid audio download URL for token {}: {}", token, joined);
            return null;
        }
    }

    private static URI buildDirectUri(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (uri.getHost() == null || scheme == null
                    || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")))
                return null;
            return uri;
        } catch (IllegalArgumentException e) {
            LOGGER.warn("Invalid direct audio URL: {}", url);
            return null;
        }
    }

    static Path cachedFileFor(String token) {
        String safeFilename = safeFilename(token);
        String cat = AudioManager.categoryFor(token);
        return cacheRoot().resolve(cat).resolve(safeFilename + ".wav");
    }

    private static String safeFilename(String raw) {
        if (raw == null || raw.isBlank()) return "token";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '/', '\\', ':', '*', '?', '"', '<', '>', '|' -> sb.append('_');
                default -> {
                    if (c < 0x20) sb.append('_');
                    else sb.append(c);
                }
            }
        }
        String s = sb.toString().trim();
        return s.isEmpty() ? "token" : s;
    }

    private static Path cacheRoot() {
        return Path.of(TrainBroadcastConfig.AUDIO_CACHE_DIR.get());
    }

    private static void pruneBlacklist() {
        long now = System.currentTimeMillis();
        BLACKLIST.entrySet().removeIf(e -> now - e.getValue() > BLACKLIST_MS);
    }
}
