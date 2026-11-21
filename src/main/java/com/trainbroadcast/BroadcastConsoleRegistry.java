package com.trainbroadcast;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * 服务端已加载的广播控制台索引，用于主机拓补图展示控制电脑节点。
 */
public final class BroadcastConsoleRegistry {

    private static final Set<BroadcastConsoleBlockEntity> ALL = new HashSet<>();

    public static void register(BroadcastConsoleBlockEntity be) {
        if (be != null)
            ALL.add(be);
    }

    public static void unregister(BroadcastConsoleBlockEntity be) {
        ALL.remove(be);
    }

    public static List<BroadcastConsoleBlockEntity> allLoaded(MinecraftServer server) {
        List<BroadcastConsoleBlockEntity> result = new ArrayList<>();
        if (server == null)
            return result;
        for (BroadcastConsoleBlockEntity be : ALL) {
            if (be.isRemoved())
                continue;
            if (be.getLevel() instanceof ServerLevel level && level.getServer() == server)
                result.add(be);
        }
        result.sort(Comparator
            .comparing((BroadcastConsoleBlockEntity be) -> be.getStationId() == null ? "" : be.getStationId())
            .thenComparing(be -> be.getBlockPos().asLong()));
        return result;
    }

    public static void clear() {
        ALL.clear();
    }

    private BroadcastConsoleRegistry() {
    }
}
