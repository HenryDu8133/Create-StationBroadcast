package com.trainbroadcast;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import net.minecraft.server.level.ServerLevel;

/**
 * 服务端已加载广播主机的索引。
 *
 * <p>自动播报计算音量时需要拿到「管理这个站点的主机」的总输出推子值，
 * 因此主机在区块加载时注册到这里，卸载时注销。
 */
public final class BroadcastHostRegistry {

    private static final Set<BroadcastHostBlockEntity> ALL = new HashSet<>();

    public static void register(BroadcastHostBlockEntity be) {
        ALL.add(be);
    }

    public static void unregister(BroadcastHostBlockEntity be) {
        ALL.remove(be);
    }

    /**
     * 管理该站点的主机总音量。主机的站点编号（如 {@code CK}）包含在站点名里即视为匹配；
     * 找不到时返回 1.0（不改变默认音量）。
     */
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
