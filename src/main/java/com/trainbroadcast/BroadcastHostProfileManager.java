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
import com.google.gson.reflect.TypeToken;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.loading.FMLPaths;

public final class BroadcastHostProfileManager {

    public static final BroadcastHostProfileManager INSTANCE = new BroadcastHostProfileManager();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path PROFILE_FILE = FMLPaths.CONFIGDIR.get()
        .resolve("trainbroadcast").resolve("host_profiles.json");

    private final Map<String, HostProfile> profiles = new LinkedHashMap<>();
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
            return new AppliedProfile("", requestedChineseName, false);
        }

        HostProfile existing = profiles.get(key(normalizedStationId));
        boolean reused = existing != null;
        String resolvedChineseName = !requestedChineseName.isEmpty()
            ? requestedChineseName
            : existing != null ? normalize(existing.chineseName) : "";

        hostBe.setStationId(normalizedStationId);
        hostBe.setChineseName(resolvedChineseName);

        if (existing != null)
            applySpeakerBindings(server, normalizedStationId, existing);

        saveSnapshot(server, normalizedStationId, resolvedChineseName);
        return new AppliedProfile(normalizedStationId, resolvedChineseName, reused);
    }

    public synchronized AppliedProfile refreshHostFromProfile(MinecraftServer server, BroadcastHostBlockEntity hostBe) {
        loadIfNeeded();
        String stationId = normalize(hostBe.getStationId());
        if (stationId.isEmpty())
            return new AppliedProfile("", normalize(hostBe.getChineseName()), false);

        HostProfile existing = profiles.get(key(stationId));
        if (existing == null) {
            saveSnapshot(server, stationId, normalize(hostBe.getChineseName()));
            return new AppliedProfile(stationId, normalize(hostBe.getChineseName()), false);
        }

        String chineseName = normalize(existing.chineseName);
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
        if (!Files.isRegularFile(PROFILE_FILE))
            return;
        try (Reader reader = Files.newBufferedReader(PROFILE_FILE)) {
            Map<String, HostProfile> loadedProfiles = GSON.fromJson(reader,
                new TypeToken<Map<String, HostProfile>>() {}.getType());
            if (loadedProfiles != null)
                profiles.putAll(loadedProfiles);
        } catch (Exception ignored) {
        }
    }

    private void writeFile() {
        try {
            Files.createDirectories(PROFILE_FILE.getParent());
            Files.writeString(PROFILE_FILE, GSON.toJson(profiles));
        } catch (Exception ignored) {
        }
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
