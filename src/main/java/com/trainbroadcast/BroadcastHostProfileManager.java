package com.trainbroadcast;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.mojang.logging.LogUtils;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import org.slf4j.Logger;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.loading.FMLPaths;

public final class BroadcastHostProfileManager {

    public static final BroadcastHostProfileManager INSTANCE = new BroadcastHostProfileManager();

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path PROFILE_FILE = FMLPaths.CONFIGDIR.get()
        .resolve("create_stationbroadcast").resolve("host_profiles.json");

    public static final int DEFAULT_AUTO_PLAY_INTERVAL_SECONDS = 15;
    public static final int MIN_AUTO_PLAY_INTERVAL_SECONDS = 5;
    public static final int MAX_AUTO_PLAY_INTERVAL_SECONDS = 600;
    public static final int MAX_AUTO_PLAY_ENTRIES = 128;

    public static final int MAX_BGM_ENTRIES = 128;
    public static final int DEFAULT_BGM_VOLUME_PERCENT = 100;
    public static final int MIN_BGM_VOLUME_PERCENT = 0;
    public static final int MAX_BGM_VOLUME_PERCENT = 200;
    /** 广播期间 BGM 压低到的默认比例（百分比）。 */
    public static final int DEFAULT_BGM_DUCK_PERCENT = 15;
    public static final int MIN_BGM_DUCK_PERCENT = 0;
    public static final int MAX_BGM_DUCK_PERCENT = 100;
    public static final int BGM_MODE_SEQUENTIAL = 0;
    public static final int BGM_MODE_SHUFFLE = 1;
    public static final int BGM_MODE_SINGLE = 2;

    private final Map<String, HostProfile> profiles = new LinkedHashMap<>();
    private final Map<String, String> hostAssignments = new LinkedHashMap<>();
    private boolean loaded;
    private String lastWrittenJson;

    private BroadcastHostProfileManager() {}

    public synchronized HostProfile getProfile(String stationId) {
        loadIfNeeded();
        return copy(profiles.get(key(stationId)));
    }

    public synchronized Set<String> stationIds() {
        loadIfNeeded();
        Set<String> ids = new LinkedHashSet<>();
        for (HostProfile profile : profiles.values()) {
            if (profile == null || profile.stationId == null || profile.stationId.isBlank())
                continue;
            ids.add(profile.stationId);
        }
        return ids;
    }

    /** 服务器停止时清空内存状态，确保下次启动从磁盘重新加载。 */
    public synchronized void reset() {
        profiles.clear();
        hostAssignments.clear();
        loaded = false;
        lastWrittenJson = null;
    }

    public synchronized AppliedProfile applyProfileToHost(MinecraftServer server, BroadcastHostBlockEntity hostBe,
                                                          String stationId, String chineseName,
                                                          String sourceUrl, List<String> selectedStations,
                                                          String selectedPresetToken) {
        loadIfNeeded();
        String normalizedStationId = normalize(stationId);
        String oldStationId = normalize(hostBe.getStationId());
        String requestedChineseName = normalize(chineseName);
        String requestedSourceUrl = normalize(sourceUrl);
        List<String> requestedStations = normalizeStations(selectedStations);
        String requestedPreset = normalize(selectedPresetToken);
        if (normalizedStationId.isEmpty()) {
            hostAssignments.remove(hostKey(hostBe));
            hostBe.setStationId("");
            hostBe.setChineseName(requestedChineseName);
            hostBe.setSelectedStations(requestedStations);
            hostBe.setSelectedPresetToken(requestedPreset);
            LOGGER.debug("Cleared broadcast host profile assignment for host {} chineseName='{}'",
                hostKey(hostBe), requestedChineseName);
            writeFile();
            return new AppliedProfile("", requestedChineseName, requestedSourceUrl, requestedStations, requestedPreset, false);
        }

        HostProfile existing = profiles.get(key(normalizedStationId));
        boolean reused = existing != null;
        boolean idChanged = !normalizedStationId.equalsIgnoreCase(oldStationId);

        String resolvedChineseName;
        String resolvedSourceUrl;
        List<String> resolvedStations;
        String resolvedPreset;

        if (idChanged && existing != null) {
            resolvedChineseName = normalize(existing.chineseName);
            resolvedSourceUrl = normalize(existing.sourceUrl);
            resolvedStations = new ArrayList<>(normalizeStations(existing.selectedStations));
            resolvedPreset = normalize(existing.selectedPresetToken);
        } else {
            resolvedChineseName = requestedChineseName;
            resolvedSourceUrl = !requestedSourceUrl.isEmpty() ? requestedSourceUrl : (existing != null ? normalize(existing.sourceUrl) : "");
            resolvedStations = requestedStations;
            resolvedPreset = requestedPreset;
        }

        hostBe.setStationId(normalizedStationId);
        hostBe.setChineseName(resolvedChineseName);
        hostBe.setSelectedStations(resolvedStations);
        hostBe.setSelectedPresetToken(resolvedPreset);
        rememberHost(hostBe, normalizedStationId);

        if (existing != null)
            applySpeakerBindings(server, normalizedStationId, existing);

        saveSnapshot(server, normalizedStationId, resolvedChineseName, resolvedSourceUrl, resolvedStations, resolvedPreset);
        LOGGER.debug("Applied broadcast host profile host={} stationId='{}' chineseName='{}' sourceUrl='{}' selectedStations={} preset='{}' reusedProfile={}",
            hostKey(hostBe), normalizedStationId, resolvedChineseName, resolvedSourceUrl,
            resolvedStations.size(), resolvedPreset, reused);
        return new AppliedProfile(normalizedStationId, resolvedChineseName, resolvedSourceUrl, resolvedStations, resolvedPreset, reused);
    }

    public synchronized AppliedProfile refreshHostFromProfile(MinecraftServer server, BroadcastHostBlockEntity hostBe) {
        loadIfNeeded();
        String stationId = normalize(hostBe.getStationId());
        if (stationId.isEmpty())
            stationId = normalize(hostAssignments.get(hostKey(hostBe)));
        if (stationId.isEmpty()) {
            LOGGER.debug("No broadcast host profile found for host {}", hostKey(hostBe));
            return new AppliedProfile("", normalize(hostBe.getChineseName()), "", hostBe.getSelectedStations(), normalize(hostBe.getSelectedPresetToken()), false);
        }

        HostProfile existing = profiles.get(key(stationId));
        if (existing == null) {
            rememberHost(hostBe, stationId);
            hostBe.setStationId(stationId);
            saveSnapshot(server, stationId, normalize(hostBe.getChineseName()), "", hostBe.getSelectedStations(), normalize(hostBe.getSelectedPresetToken()));
            return new AppliedProfile(stationId, normalize(hostBe.getChineseName()), "", hostBe.getSelectedStations(), normalize(hostBe.getSelectedPresetToken()), false);
        }

        String chineseName = normalize(existing.chineseName);
        String sourceUrl = normalize(existing.sourceUrl);
        List<String> selectedStations = normalizeStations(existing.selectedStations);
        String selectedPresetToken = normalize(existing.selectedPresetToken);
        rememberHost(hostBe, stationId);
        if (!stationId.equals(hostBe.getStationId()))
            hostBe.setStationId(stationId);
        if (!chineseName.equals(hostBe.getChineseName()))
            hostBe.setChineseName(chineseName);
        hostBe.setSelectedStations(selectedStations);
        hostBe.setSelectedPresetToken(selectedPresetToken);
        applySpeakerBindings(server, stationId, existing);
        saveSnapshot(server, stationId, chineseName, sourceUrl, selectedStations, selectedPresetToken);
        LOGGER.debug("Refreshed broadcast host from profile host={} stationId='{}' chineseName='{}' sourceUrl='{}' selectedStations={} preset='{}'",
            hostKey(hostBe), stationId, chineseName, sourceUrl, selectedStations.size(), selectedPresetToken);
        return new AppliedProfile(stationId, chineseName, sourceUrl, selectedStations, selectedPresetToken, true);
    }

    public synchronized void saveSnapshot(MinecraftServer server, String stationId, String chineseName,
                                          String sourceUrl, List<String> selectedStations,
                                          String selectedPresetToken) {
        loadIfNeeded();
        String normalizedStationId = normalize(stationId);
        if (normalizedStationId.isEmpty())
            return;

        HostProfile profile = copy(profiles.get(key(normalizedStationId)));
        if (profile == null)
            profile = new HostProfile();
        profile.stationId = normalizedStationId;
        profile.chineseName = normalize(chineseName);
        profile.sourceUrl = normalize(sourceUrl);
        profile.selectedStations = new ArrayList<>(normalizeStations(selectedStations));
        profile.selectedPresetToken = normalize(selectedPresetToken);
        profile.speakerBindings = snapshotBindings(server, normalizedStationId);
        profiles.put(key(normalizedStationId), profile);
        writeFile();
    }

    public synchronized void saveAutoPlaySettings(String stationId, boolean enabled, int intervalSeconds,
                                                  List<AutoPlayEntry> entries) {
        loadIfNeeded();
        String normalizedStationId = normalize(stationId);
        if (normalizedStationId.isEmpty())
            return;

        HostProfile profile = copy(profiles.get(key(normalizedStationId)));
        if (profile == null) {
            profile = new HostProfile();
            profile.stationId = normalizedStationId;
        }
        profile.autoPlayEnabled = enabled;
        profile.autoPlayIntervalSeconds = clampAutoPlayInterval(intervalSeconds);
        profile.autoPlayEntries = sanitizeEntries(entries);
        profiles.put(key(normalizedStationId), profile);
        writeFile();
        LOGGER.debug("Saved auto-play list for station {} (enabled={}, interval={}s, entries={})",
            normalizedStationId, profile.autoPlayEnabled, profile.autoPlayIntervalSeconds,
            profile.autoPlayEntries.size());
    }

    private static List<AutoPlayEntry> sanitizeEntries(List<AutoPlayEntry> entries) {
        List<AutoPlayEntry> result = new ArrayList<>();
        if (entries == null)
            return result;
        for (AutoPlayEntry entry : entries) {
            if (entry == null)
                continue;
            String token = normalize(entry.token);
            if (token.isEmpty())
                continue;
            AutoPlayEntry copy = new AutoPlayEntry();
            copy.token = token;
            copy.promptToken = normalize(entry.promptToken);
            copy.enabled = entry.enabled;
            copy.regions = new ArrayList<>(normalizeStations(entry.regions));
            result.add(copy);
            if (result.size() >= MAX_AUTO_PLAY_ENTRIES)
                break;
        }
        return result;
    }

    public static int clampAutoPlayInterval(int seconds) {
        if (seconds <= 0)
            return DEFAULT_AUTO_PLAY_INTERVAL_SECONDS;
        return Math.max(MIN_AUTO_PLAY_INTERVAL_SECONDS,
            Math.min(MAX_AUTO_PLAY_INTERVAL_SECONDS, seconds));
    }

    public synchronized void saveBgmSettings(String stationId, boolean enabled, int mode, int duckPercent,
                                             List<BgmEntry> entries) {
        loadIfNeeded();
        String normalizedStationId = normalize(stationId);
        if (normalizedStationId.isEmpty())
            return;

        HostProfile profile = copy(profiles.get(key(normalizedStationId)));
        if (profile == null) {
            profile = new HostProfile();
            profile.stationId = normalizedStationId;
        }
        profile.bgmEnabled = enabled;
        profile.bgmMode = clampBgmMode(mode);
        profile.bgmDuckPercent = clampBgmDuckPercent(duckPercent);
        profile.bgmEntries = sanitizeBgmEntries(entries);
        profiles.put(key(normalizedStationId), profile);
        writeFile();
        LOGGER.debug("Saved BGM settings for station {} (enabled={}, mode={}, duck={}%, entries={})",
            normalizedStationId, profile.bgmEnabled, profile.bgmMode, profile.bgmDuckPercent,
            profile.bgmEntries.size());
    }

    private static List<BgmEntry> sanitizeBgmEntries(List<BgmEntry> entries) {
        List<BgmEntry> result = new ArrayList<>();
        if (entries == null)
            return result;
        for (BgmEntry entry : entries) {
            if (entry == null)
                continue;
            String token = normalize(entry.token);
            if (token.isEmpty())
                continue;
            BgmEntry copy = new BgmEntry();
            copy.token = token;
            copy.volumePercent = clampBgmVolumePercent(entry.volumePercent);
            copy.enabled = entry.enabled;
            result.add(copy);
            if (result.size() >= MAX_BGM_ENTRIES)
                break;
        }
        return result;
    }

    public static int clampBgmVolumePercent(int percent) {
        return Math.max(MIN_BGM_VOLUME_PERCENT, Math.min(MAX_BGM_VOLUME_PERCENT, percent));
    }

    public static int clampBgmDuckPercent(int percent) {
        return Math.max(MIN_BGM_DUCK_PERCENT, Math.min(MAX_BGM_DUCK_PERCENT, percent));
    }

    public static int clampBgmMode(int mode) {
        return mode < BGM_MODE_SEQUENTIAL || mode > BGM_MODE_SINGLE
            ? BGM_MODE_SEQUENTIAL : mode;
    }

    private void applySpeakerBindings(MinecraftServer server, String stationId, HostProfile profile) {
        Set<String> relatedStations = new LinkedHashSet<>();
        for (String station : CreateStationResolver.collectStationNames(server)) {
            if (station.contains(stationId))
                relatedStations.add(station);
        }
        if (profile.speakerBindings != null) {
            for (SpeakerBinding binding : profile.speakerBindings) {
                if (binding == null)
                    continue;
                relatedStations.addAll(normalizeStations(binding.stations));
            }
        }

        for (SpeakerBlockEntity speaker : SpeakerRegistry.getLoadedSpeakers(server)) {
            List<String> updated = new ArrayList<>(speaker.getBoundStations());
            boolean changed = updated.removeIf(relatedStations::contains);
            if (changed)
                speaker.setBoundStations(updated);
        }

        if (profile.speakerBindings == null)
            return;

        for (SpeakerBinding binding : profile.speakerBindings) {
            if (binding == null || binding.dimension == null || binding.dimension.isBlank())
                continue;
            ResourceLocation dimension;
            try {
                dimension = ResourceLocation.parse(binding.dimension);
            } catch (RuntimeException e) {
                LOGGER.debug("Skipping invalid speaker binding dimension {}", binding.dimension);
                continue;
            }
            SpeakerBlockEntity speaker = SpeakerRegistry.findLoaded(server,
                dimension, net.minecraft.core.BlockPos.of(binding.pos));
            if (speaker == null)
                continue;
            List<String> updated = new ArrayList<>(speaker.getBoundStations());
            for (String station : normalizeStations(binding.stations)) {
                if (!updated.contains(station))
                    updated.add(station);
            }
            speaker.setBoundStations(updated);
        }
    }

    private static List<SpeakerBinding> snapshotBindings(MinecraftServer server, String stationId) {
        List<SpeakerBinding> bindings = new ArrayList<>();
        for (SpeakerBlockEntity speaker : SpeakerRegistry.getLoadedSpeakers(server)) {
            List<String> matched = speaker.getBoundStations().stream()
                .filter(station -> station != null && station.contains(stationId))
                .distinct()
                .toList();
            if (matched.isEmpty())
                continue;
            if (!(speaker.getLevel() instanceof net.minecraft.server.level.ServerLevel level))
                continue;
            SpeakerBinding binding = new SpeakerBinding();
            binding.dimension = level.dimension().location().toString();
            binding.pos = speaker.getBlockPos().asLong();
            binding.stations = new ArrayList<>(matched);
            bindings.add(binding);
        }
        return bindings;
    }

    private void loadIfNeeded() {
        if (loaded)
            return;
        loaded = true;
        profiles.clear();
        hostAssignments.clear();
        if (!Files.isRegularFile(PROFILE_FILE))
            return;
        try (Reader reader = Files.newBufferedReader(PROFILE_FILE)) {
            JsonObject root = GSON.fromJson(reader, JsonObject.class);
            if (root == null)
                return;
            if (root.has("profiles") && root.get("profiles").isJsonObject()) {
                Map<String, HostProfile> loadedProfiles = GSON.fromJson(root.get("profiles"),
                    new TypeToken<Map<String, HostProfile>>() {}.getType());
                if (loadedProfiles != null)
                    profiles.putAll(loadedProfiles);
            } else {
                Map<String, HostProfile> legacyProfiles = GSON.fromJson(root,
                    new TypeToken<Map<String, HostProfile>>() {}.getType());
                if (legacyProfiles != null)
                    profiles.putAll(legacyProfiles);
            }
            if (root.has("hostAssignments") && root.get("hostAssignments").isJsonObject()) {
                Map<String, String> loadedAssignments = GSON.fromJson(root.get("hostAssignments"),
                    new TypeToken<Map<String, String>>() {}.getType());
                if (loadedAssignments != null)
                    hostAssignments.putAll(loadedAssignments);
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to read broadcast host profiles from {}", PROFILE_FILE, e);
        }
    }

    private void writeFile() {
        try {
            JsonObject root = new JsonObject();
            root.add("profiles", GSON.toJsonTree(profiles));
            root.add("hostAssignments", GSON.toJsonTree(hostAssignments));
            String json = GSON.toJson(root);
            if (json.equals(lastWrittenJson))
                return;
            Files.createDirectories(PROFILE_FILE.getParent());
            Files.writeString(PROFILE_FILE, json);
            lastWrittenJson = json;
            LOGGER.debug("Saved broadcast host profiles to {} (profiles={}, assignments={})",
                PROFILE_FILE, profiles.size(), hostAssignments.size());
        } catch (Exception e) {
            LOGGER.warn("Failed to write broadcast host profiles to {}", PROFILE_FILE, e);
        }
    }

    private void rememberHost(BroadcastHostBlockEntity hostBe, String stationId) {
        String normalized = normalize(stationId);
        if (normalized.isEmpty())
            return;
        hostAssignments.put(hostKey(hostBe), normalized);
    }

    private static String hostKey(BroadcastHostBlockEntity hostBe) {
        String dimension = hostBe.getLevel() == null
            ? "unknown"
            : hostBe.getLevel().dimension().location().toString();
        return dimension + "|" + hostBe.getBlockPos().asLong();
    }

    private static HostProfile copy(HostProfile source) {
        if (source == null)
            return null;
        HostProfile copy = new HostProfile();
        copy.stationId = source.stationId == null ? "" : source.stationId;
        copy.chineseName = source.chineseName == null ? "" : source.chineseName;
        copy.sourceUrl = source.sourceUrl == null ? "" : source.sourceUrl;
        copy.selectedStations = new ArrayList<>(normalizeStations(source.selectedStations));
        copy.selectedPresetToken = source.selectedPresetToken == null ? "" : source.selectedPresetToken;
        copy.autoPlayEnabled = source.autoPlayEnabled;
        copy.autoPlayIntervalSeconds = clampAutoPlayInterval(source.autoPlayIntervalSeconds);
        copy.autoPlayEntries = sanitizeEntries(source.autoPlayEntries);
        copy.bgmEnabled = source.bgmEnabled;
        copy.bgmMode = clampBgmMode(source.bgmMode);
        copy.bgmDuckPercent = clampBgmDuckPercent(source.bgmDuckPercent);
        copy.bgmEntries = sanitizeBgmEntries(source.bgmEntries);
        copy.speakerBindings = new ArrayList<>();
        if (source.speakerBindings != null) {
            for (SpeakerBinding binding : source.speakerBindings) {
                if (binding == null)
                    continue;
                SpeakerBinding cloned = new SpeakerBinding();
                cloned.dimension = binding.dimension == null ? "" : binding.dimension;
                cloned.pos = binding.pos;
                cloned.stations = new ArrayList<>(normalizeStations(binding.stations));
                copy.speakerBindings.add(cloned);
            }
        }
        return copy;
    }

    private static String key(String stationId) {
        return normalize(stationId).toLowerCase(java.util.Locale.ROOT);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static List<String> normalizeStations(List<String> stations) {
        if (stations == null || stations.isEmpty())
            return List.of();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String station : stations) {
            String value = normalize(station);
            if (!value.isEmpty())
                normalized.add(value);
        }
        return List.copyOf(normalized);
    }

    public static final class AppliedProfile {
        public final String stationId;
        public final String chineseName;
        public final String sourceUrl;
        public final List<String> selectedStations;
        public final String selectedPresetToken;
        public final boolean reusedExistingProfile;

        public AppliedProfile(String stationId, String chineseName, String sourceUrl,
                             List<String> selectedStations, String selectedPresetToken,
                             boolean reusedExistingProfile) {
            this.stationId = stationId;
            this.chineseName = chineseName;
            this.sourceUrl = sourceUrl;
            this.selectedStations = List.copyOf(selectedStations);
            this.selectedPresetToken = selectedPresetToken;
            this.reusedExistingProfile = reusedExistingProfile;
        }
    }

    public static final class HostProfile {
        public String stationId = "";
        public String chineseName = "";
        public String sourceUrl = "";
        public List<String> selectedStations = new ArrayList<>();
        public String selectedPresetToken = "";
        public List<SpeakerBinding> speakerBindings = new ArrayList<>();
        public boolean autoPlayEnabled;
        public int autoPlayIntervalSeconds = DEFAULT_AUTO_PLAY_INTERVAL_SECONDS;
        public List<AutoPlayEntry> autoPlayEntries = new ArrayList<>();
        public boolean bgmEnabled;
        public int bgmMode = BGM_MODE_SEQUENTIAL;
        public int bgmDuckPercent = DEFAULT_BGM_DUCK_PERCENT;
        public List<BgmEntry> bgmEntries = new ArrayList<>();
    }

    public static final class AutoPlayEntry {
        public String token = "";
        public String promptToken = "";
        public List<String> regions = new ArrayList<>();
        public boolean enabled = true;
    }

    public static final class BgmEntry {
        public String token = "";
        public int volumePercent = DEFAULT_BGM_VOLUME_PERCENT;
        public boolean enabled = true;
    }

    public static final class SpeakerBinding {
        public String dimension = "";
        public long pos;
        public List<String> stations = new ArrayList<>();
    }
}
