package com.trainbroadcast.network;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.announcement.AnnouncementType;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

final class BroadcastHostPacketSupport {

    private static final double MAX_DISTANCE_SQR = 64.0 * 64.0;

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

    private BroadcastHostPacketSupport() {
    }
}
