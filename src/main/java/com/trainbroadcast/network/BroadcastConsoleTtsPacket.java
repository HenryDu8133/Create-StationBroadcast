package com.trainbroadcast.network;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.trainbroadcast.ConsoleAnnouncementDispatcher;
import com.trainbroadcast.StationDirectory;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.block.BroadcastConsoleBlock;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastConsoleTtsPacket(BlockPos consolePos, String jaText, String zhText,
                                        List<String> stations)
        implements CustomPacketPayload {

    public static final Type<BroadcastConsoleTtsPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_tts"));

    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final int MAX_TEXT = 500;
    private static final int MAX_STATIONS = 64;
    private static final String PROMPT_TOKEN = "fc1";

    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private static final ExecutorService WORKER =
        Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "TrainBroadcast-TTS");
            thread.setDaemon(true);
            return thread;
        });

    public BroadcastConsoleTtsPacket {
        stations = List.copyOf(stations);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleTtsPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.consolePos());
                buf.writeUtf(safe(packet.jaText(), MAX_TEXT), MAX_TEXT);
                buf.writeUtf(safe(packet.zhText(), MAX_TEXT), MAX_TEXT);
                buf.writeVarInt(packet.stations().size());
                for (String station : packet.stations())
                    buf.writeUtf(safe(station, 128), 128);
            },
            buf -> {
                BlockPos pos = buf.readBlockPos();
                String ja = buf.readUtf(MAX_TEXT);
                String zh = buf.readUtf(MAX_TEXT);
                int count = Math.max(0, Math.min(buf.readVarInt(), MAX_STATIONS));
                List<String> stations = new ArrayList<>(count);
                for (int i = 0; i < count; i++)
                    stations.add(buf.readUtf(128));
                return new BroadcastConsoleTtsPacket(pos, ja, zh, stations);
            });

    private static String safe(String value, int max) {
        if (value == null)
            return "";
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastConsoleTtsPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> run(packet, context));
    }

    private static void run(BroadcastConsoleTtsPacket packet, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer operator))
            return;
        if (!BroadcastHostPacketSupport.canUseHost(operator, packet.consolePos()))
            return;
        if (!(operator.level().getBlockEntity(packet.consolePos())
                instanceof BroadcastConsoleBlockEntity console))
            return;
        if (BroadcastHostPacketSupport.isThrottled(operator, "tts", 3000L)) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.tts_too_frequent"), true);
            return;
        }

        String stationId = console.getStationId();
        if (stationId == null || stationId.isBlank()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.tts_no_station"), true);
            return;
        }
        String jaText = packet.jaText() == null ? "" : packet.jaText().trim();
        String zhText = packet.zhText() == null ? "" : packet.zhText().trim();
        if (jaText.isEmpty() && zhText.isEmpty()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.tts_empty_text"), true);
            return;
        }

        String base = RemoteAudioIndexManager.sourceUrl();
        if (base.isBlank()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.tts_no_service"), true);
            return;
        }

        List<String> covered = BroadcastConsoleBlock.coveredStations(operator.server, stationId);
        if (covered.isEmpty()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.tts_no_matching_station"), true);
            return;
        }
        List<String> targets = new ArrayList<>();
        for (String requested : packet.stations()) {
            if (requested == null)
                continue;
            String name = requested.trim();
            if (name.isEmpty())
                continue;
            boolean hall = StationDirectory.HALL_REGION.equals(name);
            boolean known = hall || covered.stream().anyMatch(c -> c.equalsIgnoreCase(name));
            if (!known)
                continue;
            if (targets.stream().noneMatch(t -> t.equalsIgnoreCase(name)))
                targets.add(name);
        }
        if (targets.isEmpty())
            targets.addAll(covered);

        UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.tts_synthesizing"), false);
        MinecraftServer server = operator.server;
        UUID operatorId = operator.getUUID();
        List<String> playTargets = List.copyOf(targets);

        WORKER.submit(() -> {
            try {
                Map<String, PlayAnnouncementPacket.AudioSource> sources = new LinkedHashMap<>();
                List<String> tokens = new ArrayList<>();

                RemoteAudioIndexManager.clipsForTokens(List.of(PROMPT_TOKEN)).forEach((token, clip) -> {
                    sources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash()));
                    tokens.add(token);
                });

                if (!jaText.isEmpty())
                    appendTts(base, jaText, "ja", sources, tokens);
                if (!zhText.isEmpty())
                    appendTts(base, zhText, "zh", sources, tokens);

                if (tokens.isEmpty()) {
                    fail(server, operatorId, Component.translatable("create_stationbroadcast.toast.tts_no_audio"));
                    return;
                }

                String title = Component.translatable("create_stationbroadcast.toast.title_tts").getString();
                server.execute(() -> {
                    ServerPlayer player = server.getPlayerList().getPlayer(operatorId);
                    if (player == null)
                        return;
                    int speakers = ConsoleAnnouncementDispatcher.playWithSources(
                        player, playTargets, tokens, title, sources);
                    if (speakers > 0) {
                        UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.tts_sent",
                            tokens.size()), false);
                    } else {
                        UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.tts_no_speakers"), true);
                    }
                });
            } catch (Exception e) {
                LOGGER.debug("TrainBroadcast text-to-speech failed: {}", e.toString());
                fail(server, operatorId, Component.translatable("create_stationbroadcast.toast.tts_failed", e.getMessage()));
            }
        });
    }

    private static void appendTts(String base, String text, String language,
                                  Map<String, PlayAnnouncementPacket.AudioSource> sources,
                                  List<String> tokens) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("text", text);
        body.addProperty("language", language);

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + "/api/mod/tts"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", "TrainBroadcast/" + TrainBroadcast.VERSION)
            .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)));
        String modToken = System.getenv("MOD_API_TOKEN");
        if (modToken != null && !modToken.isBlank())
            builder.header("x-mod-token", modToken);

        HttpResponse<String> response = CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("HTTP " + response.statusCode() + " " + shorten(response.body()));

        JsonObject json = GSON.fromJson(response.body(), JsonObject.class);
        if (json == null || !json.has("success") || !json.get("success").getAsBoolean())
            throw new IllegalStateException(json != null && json.has("message")
                ? json.get("message").getAsString() : "server returned no audio");

        String token = json.has("token") ? json.get("token").getAsString() : "";
        String url = json.has("url") ? json.get("url").getAsString()
            : json.has("path") ? json.get("path").getAsString() : "";
        if (token.isBlank() || url.isBlank())
            throw new IllegalStateException("server response missing token/url");
        if (!url.toLowerCase(Locale.ROOT).startsWith("http"))
            url = base + (url.startsWith("/") ? url : "/" + url);

        sources.put(token, new PlayAnnouncementPacket.AudioSource(url, ""));
        tokens.add(token);
    }

    private static void fail(MinecraftServer server, UUID operatorId, Component message) {
        server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(operatorId);
            if (player != null)
                UiToastPacket.show(player, message == null
                    ? Component.translatable("create_stationbroadcast.toast.tts_failed_generic")
                    : message, true);
        });
    }

    private static String shorten(String value) {
        if (value == null)
            return "";
        return value.length() <= 200 ? value : value.substring(0, 200) + "...";
    }
}
