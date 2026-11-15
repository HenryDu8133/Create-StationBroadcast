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
        .resolve("trainbroadcast").resolve("host_profiles.json");

    private final Map<String, HostProfile> profiles = new LinkedHashMap<>();
    private final Map<String, String> hostAssignments = new LinkedHashMap<>();
    private boolean loaded;

    private BroadcastHostProfileManager() {}

    public synchronized HostProfile getProfile(String stationId) {
        loadIfNeeded();
        return copy(profiles.get(key(stationId)));
    }

    public synchronized Set<String> stationIds() {
        loadIfNeeded();
        Set<String> ids = new LinkedHashSet<>();
        for (HostProfile profile : profiles.values())
            ids.add(profile.stationId);
        return ids;
    }

    public synchronized AppliedProfile applyProfileToHost(MinecraftServer server, BroadcastHostBlockEntity hostBe,
                                                          String stationId, String chineseName) {
        loadIfNeeded();
        String normalizedStationId = normalize(stationId);
        String requestedChineseName = normalize(chineseName);
        if (normalizedStationId.isEmpty()) {
            hostAssignments.remove(hostKey(hostBe));
            hostBe.setStationId("");
            hostBe.setChineseName(requestedChineseName);
            writeFile();
            return new AppliedProfile("", requestedChineseName, false);
        }

        HostProfile existing = profiles.get(key(normalizedStationId));
        boolean reused = existing != null;
        String resolvedChineseName = !requestedChineseName.isEmpty()
            ? requestedChineseName
            : existing != null ? normalize(existing.chineseName) : "";

        hostBe.setStationId(normalizedStationId);
        hostBe.setChineseName(resolvedChineseName);
        rememberHost(hostBe, normalizedStationId);

        if (existing != null)
            applySpeakerBindings(server, normalizedStationId, existing);

        saveSnapshot(server, normalizedStationId, resolvedChineseName);
        return new AppliedProfile(normalizedStationId, resolvedChineseName, reused);
    }

    public synchronized AppliedProfile refreshHostFromProfile(MinecraftServer server, BroadcastHostBlockEntity hostBe) {
        loadIfNeeded();
        String stationId = normalize(hostBe.getStationId());
        if (stationId.isEmpty())
            stationId = normalize(hostAssignments.get(hostKey(hostBe)));
        if (stationId.isEmpty())
            return new AppliedProfile("", normalize(hostBe.getChineseName()), false);

        HostProfile existing = profiles.get(key(stationId));
        if (existing == null) {
            rememberHost(hostBe, stationId);
            hostBe.setStationId(stationId);
            saveSnapshot(server, stationId, normalize(hostBe.getChineseName()));
            return new AppliedProfile(stationId, normalize(hostBe.getChineseName()), false);
        }

        String chineseName = normalize(existing.chineseName);
        rememberHost(hostBe, stationId);
        if (!stationId.equals(hostBe.getStationId()))
            hostBe.setStationId(stationId);
        if (!chineseName.equals(hostBe.getChineseName()))
            hostBe.setChineseName(chineseName);
        applySpeakerBindings(server, stationId, existing);
        saveSnapshot(server, stationId, chineseName);
        return new AppliedProfile(stationId, chineseName, true);
    }

    public synchronized void saveSnapshot(MinecraftServer server, String stationId, String chineseName) {
        loadIfNeeded();
        String normalizedStationId = normalize(stationId);
        if (normalizedStationId.isEmpty())
            return;

        HostProfile profile = new HostProfile();
        profile.stationId = normalizedStationId;
        profile.chineseName = normalize(chineseName);
        profile.speakerBindings = snapshotBindings(server, normalizedStationId);
        profiles.put(key(normalizedStationId), profile);
        writeFile();
    }

    private void applySpeakerBindings(MinecraftServer server, String stationId, HostProfile profile) {
        Set<String> relatedStations = new LinkedHashSet<>();
        for (String station : CreateStationResolver.collectStationNames(server)) {
            if (station.contains(stationId))
                relatedStations.add(station);
        }
        if (profile.speakerBindings != null) {
            for (SpeakerBinding binding : profile.speakerBindings)
                relatedStations.addAll(binding.stations);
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
            SpeakerBlockEntity speaker = SpeakerRegistry.findLoaded(server,
                ResourceLocation.parse(binding.dimension), net.minecraft.core.BlockPos.of(binding.pos));
            if (speaker == null)
                continue;
            List<String> updated = new ArrayList<>(speaker.getBoundStations());
            for (String station : binding.stations) {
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
                .filter(station -> station.contains(stationId))
                .distinct()
                .toList();
            if (matched.isEmpty())
                continue;
            SpeakerBinding binding = new SpeakerBinding();
            binding.dimension = speaker.getLevel().dimension().location().toString();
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
            Files.createDirectories(PROFILE_FILE.getParent());
            JsonObject root = new JsonObject();
            root.add("profiles", GSON.toJsonTree(profiles));
            root.add("hostAssignments", GSON.toJsonTree(hostAssignments));
            Files.writeString(PROFILE_FILE, GSON.toJson(root));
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
        copy.stationId = source.stationId;
        copy.chineseName = source.chineseName;
        copy.speakerBindings = new ArrayList<>();
        if (source.speakerBindings != null) {
            for (SpeakerBinding binding : source.speakerBindings) {
                SpeakerBinding cloned = new SpeakerBinding();
                cloned.dimension = binding.dimension;
                cloned.pos = binding.pos;
                cloned.stations = new ArrayList<>(binding.stations);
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

    public static final class AppliedProfile {
        public final String stationId;
        public final String chineseName;
        public final boolean reusedExistingProfile;

        public AppliedProfile(String stationId, String chineseName, boolean reusedExistingProfile) {
            this.stationId = stationId;
            this.chineseName = chineseName;
            this.reusedExistingProfile = reusedExistingProfile;
        }
    }

    public static final class HostProfile {
        public String stationId = "";
        public String chineseName = "";
        public List<SpeakerBinding> speakerBindings = new ArrayList<>();
    }

    public static final class SpeakerBinding {
        public String dimension = "";
        public long pos;
        public List<String> stations = new ArrayList<>();
    }
}
