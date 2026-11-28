package com.trainbroadcast.network;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.announcement.AnnouncementType;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class BroadcastHostPacketSupport {

    private static final double MAX_DISTANCE_SQR = 64.0 * 64.0;
    private static final int THROTTLE_CLEANUP_LIMIT = 512;

    private static final Map<String, Long> LAST_REQUEST_MS = new ConcurrentHashMap<>();

    static boolean canUseHost(ServerPlayer player, BlockPos hostPos) {
        if (player.distanceToSqr(Vec3.atCenterOf(hostPos)) > MAX_DISTANCE_SQR)
            return false;
        var state = player.level().getBlockState(hostPos);
        return state.is(ModBlocks.BROADCAST_HOST.get()) || state.is(ModBlocks.BROADCAST_CONSOLE.get());
    }

    static AnnouncementType parseEvent(String eventId) {
        return AnnouncementType.byId(eventId);
    }

    static String validateStation(String station) {
        if (station == null)
            return null;
        String trimmed = station.trim();
        return !trimmed.isEmpty() && trimmed.length() <= 128 ? trimmed : null;
    }

    static boolean isThrottled(ServerPlayer player, String action, long intervalMs) {
        if (player == null || action == null)
            return true;
        long now = System.currentTimeMillis();
        String key = player.getUUID() + "|" + action;
        Long last = LAST_REQUEST_MS.get(key);
        if (last != null && now - last < intervalMs)
            return true;
        LAST_REQUEST_MS.put(key, now);
        if (LAST_REQUEST_MS.size() > THROTTLE_CLEANUP_LIMIT)
            LAST_REQUEST_MS.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
        return false;
    }

    private BroadcastHostPacketSupport() {
    }
}
