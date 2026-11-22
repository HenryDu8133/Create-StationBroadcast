package com.trainbroadcast.announcement;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.TrainBroadcastConfig;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.server.MinecraftServer;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;

/**
 * Central registry of announcement templates. Resolution order (first match wins):
 * <ol>
 *   <li>Per-station override saved to disk in <code>config/trainbroadcast/stations/&lt;station&gt;.json</code>.</li>
 *   <li>Datapack default loaded from <code>data/&lt;ns&gt;/trainbroadcast/templates/&lt;type&gt;.json</code>
 *       or bundled pack file <code>data/trainbroadcast/templates/all.json</code>.</li>
 *   <li>Hard-coded fallback sequences from {@link com.trainbroadcast.AnnouncementSequences}.</li>
 * </ol>
 *
 * <p>Template JSON shape:
 * <pre>
 * {
 *   "approaching": "...template...",
 *   "arrival": "...",
 *   "enabled": { "approaching": false, ... }
 * }
 * </pre>
 */
public class TemplateManager {

    public static final TemplateManager INSTANCE = new TemplateManager();

    private static final Gson GSON = new GsonBuilder().setLenient().create();
    private static final String PACK_DIR = "trainbroadcast/templates";

    private final Map<AnnouncementType, String> globalTemplates = new EnumMap<>(AnnouncementType.class);
    private final Map<AnnouncementType, Boolean> globalEnabled = new EnumMap<>(AnnouncementType.class);
    private final Map<String, Map<AnnouncementType, String>> stationTemplates = new HashMap<>();
    private final Map<String, Map<AnnouncementType, Boolean>> stationEnabled = new HashMap<>();

    private TemplateManager() {}

    // -------------------------------
    // Public API
    // -------------------------------

    public boolean isEnabled(String stationName, AnnouncementType type) {
        if (!TrainBroadcastConfig.eventEnabled(type))
            return false;
        Map<AnnouncementType, Boolean> se = stationEnabled.get(sanitizeStation(stationName));
        if (se != null && se.containsKey(type))
            return Boolean.TRUE.equals(se.get(type));
        if (globalEnabled.containsKey(type))
            return Boolean.TRUE.equals(globalEnabled.get(type));
        return type.defaultEnabled;
    }

    /**
     * Resolve the final template string for the given station and type, or
     * {@code null} if no override exists and the caller should use the
     * hard-coded fallback.
     */
    public String resolveTemplate(String stationName, AnnouncementType type) {
        Map<AnnouncementType, String> st = stationTemplates.get(sanitizeStation(stationName));
        if (st != null) {
            String t = st.get(type);
            if (t != null) return t;
        }
        return globalTemplates.get(type);
    }

    /**
     * Produce the final audio token sequence, using the template engine if a
     * custom template is configured, otherwise falling back to the legacy
     * hard-coded sequences.
     */
    public List<String> buildTokens(String stationName, AnnouncementType type, AnnouncementContext ctx) {
        if (!isEnabled(stationName, type))
            return List.of();

        String template = resolveTemplate(stationName, type);
        if (template != null && !template.isBlank()) {
            List<String> rendered = dropEmptyTokens(AnnouncementTemplateEngine.render(template, ctx));
            if (!rendered.isEmpty())
                return rendered;
        }
        return legacyFallback(type, ctx);
    }

    /** Builds an operator-triggered announcement without applying auto-event toggles. */
    public List<String> buildManualTokens(String stationName, AnnouncementType type, AnnouncementContext ctx) {
        String template = resolveTemplate(stationName, type);
        if (template != null && !template.isBlank()) {
            List<String> rendered = dropEmptyTokens(AnnouncementTemplateEngine.render(template, ctx));
            if (!rendered.isEmpty())
                return rendered;
        }
        return legacyFallback(type, ctx);
    }

    /**
     * 丢弃占位符为空时留下的残片（例如 "ja-"、"ch-"）。
     * 这些 token 在音频库里不存在，如果保留会让整段播报出现静默/顺序错乱。
     */
    private static List<String> dropEmptyTokens(List<String> rendered) {
        if (rendered == null || rendered.isEmpty())
            return List.of();
        List<String> out = new ArrayList<>(rendered.size());
        for (String token : rendered) {
            if (token == null) continue;
            String value = token.trim();
            if (value.isEmpty() || value.endsWith("-") || value.endsWith("_"))
                continue;
            out.add(value);
        }
        return out;
    }

    // -------------------------------
    // Per-station persistence (config/)
    // -------------------------------

    private static Path stationDir() {
        return FMLPaths.CONFIGDIR.get().resolve("trainbroadcast").resolve("stations");
    }

    private static String sanitizeStation(String name) {
        return TrainBroadcastConfig.sanitize(name == null ? "" : name);
    }

    public void saveStationOverrides(String stationName, Map<AnnouncementType, String> templates,
                                     Map<AnnouncementType, Boolean> enabled) {
        try {
            Files.createDirectories(stationDir());
            JsonObject root = new JsonObject();
            if (templates != null) {
                for (Map.Entry<AnnouncementType, String> e : templates.entrySet())
                    if (e.getValue() != null)
                        root.addProperty(e.getKey().id(), e.getValue());
            }
            if (enabled != null) {
                JsonObject en = new JsonObject();
                for (Map.Entry<AnnouncementType, Boolean> e : enabled.entrySet())
                    if (e.getValue() != null)
                        en.addProperty(e.getKey().id(), e.getValue());
                if (en.size() > 0) root.add("enabled", en);
            }
            Files.writeString(stationDir().resolve(sanitizeStation(stationName) + ".json"),
                GSON.toJson(root));
            loadStationFile(stationName);
        } catch (Exception e) {
            // Not fatal: logs and the next reload will pick it up.
        }
    }

    /** Saves or removes one station/event override without disturbing other entries. */
    public boolean saveStationTemplate(String stationName, AnnouncementType type, String template) {
        String sanitized = sanitizeStation(stationName);
        Path path = stationDir().resolve(sanitized + ".json");
        try {
            Files.createDirectories(stationDir());
            JsonObject root = new JsonObject();
            if (Files.isRegularFile(path)) {
                try (Reader reader = Files.newBufferedReader(path)) {
                    JsonObject existing = GSON.fromJson(reader, JsonObject.class);
                    if (existing != null)
                        root = existing;
                }
            }
            if (template == null || template.isBlank())
                root.remove(type.id());
            else
                root.addProperty(type.id(), template);
            Files.writeString(path, GSON.toJson(root));

            Map<AnnouncementType, String> overrides =
                stationTemplates.computeIfAbsent(sanitized, key -> new EnumMap<>(AnnouncementType.class));
            if (template == null || template.isBlank())
                overrides.remove(type);
            else
                overrides.put(type, template);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void loadAllStationFiles() {
        stationTemplates.clear();
        stationEnabled.clear();
        try {
            Path dir = stationDir();
            if (!Files.isDirectory(dir)) return;
            try (var s = Files.list(dir)) {
                s.filter(p -> p.getFileName().toString().endsWith(".json"))
                 .forEach(p -> {
                     String name = p.getFileName().toString();
                     loadStationFile(name.substring(0, name.length() - 5));
                 });
            }
        } catch (Exception ignored) {}
    }

    private void loadStationFile(String sanitizedName) {
        try {
            Path p = stationDir().resolve(sanitizedName + ".json");
            if (!Files.isRegularFile(p)) return;
            try (Reader r = Files.newBufferedReader(p)) {
                applyJsonTo(stationTemplates.computeIfAbsent(sanitizedName, k -> new EnumMap<>(AnnouncementType.class)),
                            stationEnabled.computeIfAbsent(sanitizedName, k -> new EnumMap<>(AnnouncementType.class)),
                            GSON.fromJson(r, JsonObject.class));
            }
        } catch (Exception ignored) {}
    }

    // -------------------------------
    // Datapack loader
    // -------------------------------

    public ResourceManagerReloadListener createReloadListener() {
        return manager -> {
            globalTemplates.clear();
            globalEnabled.clear();
            loadGlobalFromPack(manager, "all");
            for (AnnouncementType t : AnnouncementType.values())
                loadGlobalFromPack(manager, t.id());
            loadAllStationFiles();
        };
    }

    private void loadGlobalFromPack(ResourceManager manager, String name) {
        ResourceLocation loc = ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, PACK_DIR + "/" + name + ".json");
        for (Resource res : manager.getResourceStack(loc)) {
            try (Reader r = res.openAsReader()) {
                JsonObject o = GSON.fromJson(r, JsonObject.class);
                if ("all".equals(name)) {
                    applyJsonTo(globalTemplates, globalEnabled, o);
                } else {
                    AnnouncementType t = AnnouncementType.byId(name);
                    if (t != null && o.has("template")) {
                        JsonElement el = o.get("template");
                        if (!el.isJsonNull())
                            globalTemplates.put(t, el.getAsString());
                    }
                    if (o.has("enabled"))
                        globalEnabled.put(t, o.get("enabled").getAsBoolean());
                }
            } catch (Exception ignored) {}
        }
    }

    private static void applyJsonTo(Map<AnnouncementType, String> tmpl,
                                    Map<AnnouncementType, Boolean> enab,
                                    JsonObject root) {
        if (root == null) return;
        for (AnnouncementType t : AnnouncementType.values()) {
            String id = t.id();
            if (root.has(id) && !root.get(id).isJsonNull())
                tmpl.put(t, root.get(id).getAsString());
        }
        if (root.has("enabled") && root.get("enabled").isJsonObject()) {
            JsonObject en = root.getAsJsonObject("enabled");
            for (AnnouncementType t : AnnouncementType.values()) {
                String id = t.id();
                if (en.has(id))
                    enab.put(t, en.get(id).getAsBoolean());
            }
        }
    }

    // -------------------------------
    // Legacy fallback (keeps existing packs working)
    // -------------------------------

    private static List<String> legacyFallback(AnnouncementType type, AnnouncementContext ctx) {
        String cur = ctx.get("current_station");
        String next = ctx.get("next_station");
        String term = ctx.get("terminal");
        String trainName = ctx.get("train_name");
        String platform = ctx.get("platform");
        String line = ctx.get("line");
        String reason = ctx.get("delay_reason");
        int delayMins;
        try { delayMins = Integer.parseInt(ctx.get("delay_minutes")); }
        catch (NumberFormatException e) { delayMins = 1; }

        return switch (type) {
            case APPROACHING     -> com.trainbroadcast.AnnouncementSequences.approaching(
                platform, term, line, trainName);
            case ARRIVAL         -> com.trainbroadcast.AnnouncementSequences.arrival(
                trainName, cur.isEmpty() ? term : cur, next);
            case ARRIVAL_TERMINAL-> com.trainbroadcast.AnnouncementSequences.arrivalTerminal(
                trainName, term.isEmpty() ? cur : term);
            case DEPARTURE       -> com.trainbroadcast.AnnouncementSequences.departure(cur, next.isEmpty() ? term : next);
            case DOOR_CLOSE      -> com.trainbroadcast.AnnouncementSequences.doorClose();
            case DELAY_SIGNAL, SIGNAL_WAIT ->
                com.trainbroadcast.AnnouncementSequences.delayed(
                    trainName, line, reason.isEmpty() ? "signal" : reason, delayMins);
            default -> new ArrayList<>();
        };
    }

    // -------------------------------
    // Event wiring
    // -------------------------------

    @SubscribeEvent
    public void onAddReload(AddReloadListenerEvent event) {
        event.addListener(createReloadListener());
    }

    @SubscribeEvent
    public void onServerStart(ServerAboutToStartEvent event) {
        loadAllStationFiles();
    }

    /** Helper: send a refresh notification to all players when config changes. */
    public static void broadcastReload(MinecraftServer server) {
        if (server == null) return;
        for (ServerPlayer sp : server.getPlayerList().getPlayers())
            sp.displayClientMessage(net.minecraft.network.chat.Component.literal("列车广播模板已重载"), true);
    }
}
