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

/**
 * Handles uploading station heartbeats and event logs to the remote management server.
 * Implements the Station Uplink API described in API_SYNC_DOC.md.
 */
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
        // Send heartbeat every 30 seconds
        WORKER.scheduleWithFixedDelay(StationUplinkManager::sendHeartbeats, 15, 30, TimeUnit.SECONDS);
    }

    private StationUplinkManager() {}

    /**
     * Periodically collects all configured stations from the speakers and sends a batch report.
     * Also detects stations that have been removed and sends offline notifications.
     */
    private static void sendHeartbeats() {
        String baseUrl = RemoteAudioIndexManager.sourceUrl();
        if (baseUrl == null || baseUrl.isBlank()) return;

        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;

        // Collect all distinct stations bound to any speaker
        Set<String> currentStations = SpeakerRegistry.getConfiguredSpeakers(server).stream()
            .flatMap(speaker -> speaker.getBoundStations().stream())
            .filter(s -> !s.isBlank())
            .collect(Collectors.toSet());

        // Send offline notices for stations that no longer exist
        for (String oldStation : previousStations) {
            if (!currentStations.contains(oldStation)) {
                sendOfflineNotice(baseUrl, oldStation);
            }
        }
        previousStations = currentStations;

        if (currentStations.isEmpty()) return;

        // Build batch report
        JsonArray stationsArray = new JsonArray();
        long now = System.currentTimeMillis();
        for (String stationName : currentStations) {
            JsonObject obj = new JsonObject();
            obj.addProperty("stationName", stationName);
            // Default mock properties for now, as we don't hold physical station blocks yet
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
    }

    /**
     * Notify the server that a station has gone offline (e.g. all its speakers were broken).
     */
    private static void sendOfflineNotice(String baseUrl, String stationName) {
        JsonObject obj = new JsonObject();
        obj.addProperty("stationName", stationName);
        postJson(baseUrl + "/api/mod/station-offline", obj.toString());
    }

    /**
     * Reports a train event (arrived, delayed, etc.) to the remote server for logging.
     * 
     * @param stationName The station where the event occurred.
     * @param event The event type (approaching, arrived, delayed, departing).
     * @param trainName The name or ID of the train.
     */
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

            // Token auth (if environment variable MOD_API_TOKEN is set)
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
