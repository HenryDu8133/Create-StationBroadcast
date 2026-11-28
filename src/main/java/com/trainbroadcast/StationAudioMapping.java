package com.trainbroadcast;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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

    public static void clear() {
        MAPPINGS.clear();
    }

    private StationAudioMapping() {
    }
}
