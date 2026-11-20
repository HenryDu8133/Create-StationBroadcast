package com.trainbroadcast;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 站点 -> 音频 token 的全局映射，由广播主机维护。
 * 自动播报（进站/发车等）到达这些站点时会优先播放映射的音频。
 */
public final class StationAudioMapping {

    private static final Map<String, String> MAPPINGS = new ConcurrentHashMap<>();

    public static void put(String station, String token) {
        if (station == null || station.isBlank())
            return;
        if (token == null || token.isBlank())
            MAPPINGS.remove(station);
        else
            MAPPINGS.put(station, token);
    }

    public static String get(String station) {
        if (station == null)
            return null;
        String exact = MAPPINGS.get(station);
        if (exact != null)
            return exact;
        String lower = station.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> entry : MAPPINGS.entrySet()) {
            if (entry.getKey().toLowerCase(Locale.ROOT).equals(lower))
                return entry.getValue();
        }
        return null;
    }

    /** 服务器关闭时清空，避免跨世界残留。 */
    public static void clear() {
        MAPPINGS.clear();
    }

    private StationAudioMapping() {
    }
}
