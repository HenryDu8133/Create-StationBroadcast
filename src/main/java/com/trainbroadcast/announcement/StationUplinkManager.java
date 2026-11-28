package com.trainbroadcast.announcement;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.block.SpeakerBlockEntity;

import org.slf4j.Logger;

import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

public final class StationUplinkManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build();

    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "TrainBroadcast-Uplink");
        thread.setDaemon(true);
        return thread;
    });

    private static Set<String> previousStations = Set.of();

    static {
        WORKER.scheduleWithFixedDelay(StationUplinkManager::sendHeartbeats, 15, 30, TimeUnit.SECONDS);
    }

    private StationUplinkManager() {}

    private static void sendHeartbeats() {
        try {
            String baseUrl = RemoteAudioIndexManager.sourceUrl();
            if (baseUrl == null || baseUrl.isBlank())
                return;

            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server == null)
                return;

            server.execute(() -> collectAndReport(server, baseUrl));
        } catch (Exception e) {
            LOGGER.debug("Uplink heartbeat skipped: {}", e.toString());
        }
    }

    private static void collectAndReport(MinecraftServer server, String baseUrl) {
        Set<String> currentStations;
        try {
            currentStations = SpeakerRegistry.getConfiguredSpeakers(server).stream()
                .flatMap(speaker -> speaker.getBoundStations().stream())
                .filter(s -> !s.isBlank())
                .collect(Collectors.toSet());
        } catch (Exception e) {
            LOGGER.debug("Uplink station collection failed: {}", e.toString());
            return;
        }

        WORKER.execute(() -> {
            try {
                for (String oldStation : previousStations) {
                    if (!currentStations.contains(oldStation))
                        sendOfflineNotice(baseUrl, oldStation);
                }
                previousStations = currentStations;

                if (currentStations.isEmpty())
                    return;

                JsonArray stationsArray = new JsonArray();
                long now = System.currentTimeMillis();
                for (String stationName : currentStations) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("stationName", stationName);
                    obj.addProperty("stationCode", sanitize(stationName));
                    obj.addProperty("stationVersion", com.trainbroadcast.TrainBroadcast.VERSION);
                    obj.addProperty("hasCreateTarget", true);
                    obj.addProperty("identityMode", "host");
                    obj.addProperty("tickRate", 20);
                    obj.addProperty("syncedAt", now);
                    stationsArray.add(obj);
                }

                JsonObject payload = new JsonObject();
                payload.add("stations", stationsArray);

                String endpoint = baseUrl + "/api/mod/station-report/batch";
                postJson(endpoint, payload.toString());
            } catch (Exception e) {
                LOGGER.debug("Uplink heartbeat failed: {}", e.toString());
            }
        });
    }

    private static void sendOfflineNotice(String baseUrl, String stationName) {
        JsonObject obj = new JsonObject();
        obj.addProperty("stationName", stationName);
        postJson(baseUrl + "/api/mod/station-offline", obj.toString());
    }

    public static void reportEvent(String stationName, String event, String trainName) {
        String baseUrl = RemoteAudioIndexManager.sourceUrl();
        if (baseUrl == null || baseUrl.isBlank()) return;

        WORKER.execute(() -> {
            JsonObject obj = new JsonObject();
            obj.addProperty("stationName", stationName);
            obj.addProperty("event", event);
            obj.addProperty("trainNo", trainName);

            JsonObject trainObj = new JsonObject();
            trainObj.addProperty("no", trainName);
            obj.add("train", trainObj);

            postJson(baseUrl + "/api/mod/event", obj.toString());
        });
    }

    private static void postJson(String url, String json) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("User-Agent", "TrainBroadcast/" + com.trainbroadcast.TrainBroadcast.VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));

            String token = System.getenv("MOD_API_TOKEN");
            if (token != null && !token.isBlank()) {
                builder.header("x-mod-token", token);
            }

            HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                LOGGER.debug("Uplink failed: {} returned {}", url, response.statusCode());
            }
        } catch (Exception e) {
            LOGGER.debug("Uplink error for {}: {}", url, e.getMessage());
        }
    }

    private static String sanitize(String name) {
        String s = name.toLowerCase();
        s = s.replaceAll("[^a-z0-9_]+", "_");
        s = s.replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "station" : s;
    }
}
