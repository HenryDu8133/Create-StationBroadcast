package com.trainbroadcast;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.announcement.TrainNameTokens;

import de.mrjulsen.crn.api.core.RailwayBackendApi;
import de.mrjulsen.crn.api.core.snapshot.TrainSnapshot;

import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * 车次音频上报。
 *
 * <p>每 5 分钟把 CRN 里全部列车名批量 POST 到音频服务端的
 * {@code /api/mod/train-report}；服务端只为缺失的车次生成 {@code ch-<车次>} /
 * {@code ja-<车次>} 语音并写入 {@code Audio/Train}，随后由音频清单同步到客户端。
 *
 * <p>生成是异步的：上报成功后延迟一分钟再拉一次音频清单，让新车次音频尽快可用。
 */
public final class TrainAudioReporter {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    private static final long FIRST_REPORT_DELAY_TICKS = 20L * 20L;
    private static final long REPORT_INTERVAL_TICKS = 5L * 60L * 20L;
    private static final long INDEX_REFRESH_DELAY_SECONDS = 60L;

    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private static final ScheduledExecutorService WORKER =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "TrainBroadcast-TrainReport");
            thread.setDaemon(true);
            return thread;
        });

    private static long ticks;
    private static boolean firstReport = true;

    public static void onServerTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (server == null || server.getPlayerList().getPlayerCount() == 0)
            return;
        ticks++;
        long threshold = firstReport ? FIRST_REPORT_DELAY_TICKS : REPORT_INTERVAL_TICKS;
        if (ticks < threshold)
            return;
        ticks = 0;
        firstReport = false;

        List<String> names = collectTrainNames();
        String base = RemoteAudioIndexManager.sourceUrl();
        if (names.isEmpty() || base.isBlank())
            return;
        String endpoint = base + "/api/mod/train-report";
        WORKER.submit(() -> report(endpoint, names));
    }

    /** 读取 CRN 里全部列车名（名称为空时退回车次 id）。 */
    private static List<String> collectTrainNames() {
        try {
            if (!RailwayBackendApi.isActive())
                return List.of();
            LinkedHashSet<String> names = new LinkedHashSet<>();
            for (TrainSnapshot train : RailwayBackendApi.getAllTrains()) {
                if (train == null)
                    continue;
                String name = train.trainName();
                if (name == null || name.isBlank())
                    name = String.valueOf(train.trainId());
                if (name != null && !name.isBlank())
                    names.add(name.trim());
            }
            return new ArrayList<>(names);
        } catch (Throwable t) {
            LOGGER.debug("TrainBroadcast 读取车次名失败", t);
            return List.of();
        }
    }

    private static void report(String endpoint, List<String> names) {
        try {
            JsonArray trains = new JsonArray();
            for (String name : names) {
                JsonObject one = new JsonObject();
                one.addProperty("trainName", name);
                trains.add(one);
            }
            JsonObject body = new JsonObject();
            body.add("trains", trains);

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "TrainBroadcast/" + TrainBroadcast.VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                .build();

            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.debug("TrainBroadcast 车次上报失败：HTTP {} {}", response.statusCode(), shorten(response.body()));
                return;
            }
            LOGGER.debug("TrainBroadcast 已上报 {} 个车次名：{}", names.size(), shorten(response.body()));
            // 服务端会返回 trainName → trainNo / tokens，记下来供播报时对齐车次名
            registerTrainTokens(response.body());

            // 服务端 TTS 是排队异步生成的，稍后再拉一次清单
            String base = RemoteAudioIndexManager.sourceUrl();
            if (!base.isBlank()) {
                WORKER.schedule(() -> RemoteAudioIndexManager.refresh(base),
                    INDEX_REFRESH_DELAY_SECONDS, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            LOGGER.debug("TrainBroadcast 车次上报异常：{}", e.toString());
        }
    }

    /**
     * 解析 {@code /api/mod/train-report} 的返回，记录 trainName → 实际车次号的映射。
     *
     * <p>服务端为每个车次生成 {@code ch-<trainNo>} / {@code ja-<trainNo>}，
     * 但游戏里的车次显示名可能带空格、全角符号或后缀；播报前用这份映射
     * 把显示名换成 trainNo，才能命中音频。
     */
    private static void registerTrainTokens(String body) {
        try {
            JsonObject root = GSON.fromJson(body, JsonObject.class);
            if (root == null || !root.has("results") || !root.get("results").isJsonArray())
                return;
            for (JsonElement element : root.getAsJsonArray("results")) {
                if (!element.isJsonObject())
                    continue;
                JsonObject row = element.getAsJsonObject();
                String trainName = stringValue(row, "trainName");
                String trainNo = stringValue(row, "trainNo");
                // 优先用服务端实际生成的 token 反推（那是音频文件名本身）；
                // 其次才用 trainNo / trainName。
                String fromToken = stripLangPrefix(tokenValue(row, "tokens"));
                String canonical = !fromToken.isBlank() ? fromToken
                    : !trainNo.isBlank() ? trainNo : trainName;
                if (canonical.isBlank())
                    continue;
                TrainNameTokens.register(trainName, canonical);
                // 车次号本身也登记一次，兼容显示名就是车次号的情况
                TrainNameTokens.register(trainNo, canonical);
            }
        } catch (Exception e) {
            LOGGER.debug("TrainBroadcast 解析车次映射失败：{}", e.toString());
        }
    }

    private static String tokenValue(JsonObject row, String field) {
        if (row == null || !row.has(field) || !row.get(field).isJsonObject())
            return "";
        JsonObject tokens = row.getAsJsonObject(field);
        String ch = stringValue(tokens, "ch");
        return ch.isBlank() ? stringValue(tokens, "ja") : ch;
    }

    /** {@code ch-1150} → {@code 1150}；没有语言前缀时原样返回。 */
    private static String stripLangPrefix(String token) {
        if (token == null)
            return "";
        String value = token.trim();
        int dash = value.indexOf('-');
        if (dash > 0 && dash <= 3)
            return value.substring(dash + 1);
        return value;
    }

    private static String stringValue(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull())
            return "";
        try {
            return object.get(key).getAsString().trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String shorten(String value) {
        if (value == null)
            return "";
        return value.length() <= 200 ? value : value.substring(0, 200) + "...";
    }

    private TrainAudioReporter() {
    }
}
