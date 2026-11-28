package com.trainbroadcast;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import net.minecraft.server.level.ServerLevel;

public final class BroadcastHostRegistry {

    private static final Set<BroadcastHostBlockEntity> ALL = new HashSet<>();

    public static void register(BroadcastHostBlockEntity be) {
        ALL.add(be);
    }

    public static void unregister(BroadcastHostBlockEntity be) {
        ALL.remove(be);
    }

    public static float masterVolumeFor(ServerLevel level, String stationName) {
        if (level == null || stationName == null || stationName.isBlank())
            return 1.0F;
        String lower = stationName.toLowerCase(Locale.ROOT);
        for (BroadcastHostBlockEntity be : ALL) {
            if (be.isRemoved() || be.getLevel() != level)
                continue;
            String stationId = be.getStationId();
            if (stationId == null || stationId.isBlank())
                continue;
            if (lower.contains(stationId.toLowerCase(Locale.ROOT)))
                return be.getMasterVolume();
        }
        return 1.0F;
    }

    public static void clear() {
        ALL.clear();
    }

    private BroadcastHostRegistry() {
    }
}
