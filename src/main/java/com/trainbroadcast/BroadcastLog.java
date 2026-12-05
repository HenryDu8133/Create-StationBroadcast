package com.trainbroadcast;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

import net.minecraft.network.chat.Component;

public final class BroadcastLog {

    private static final int MAX_ENTRIES = 200;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private record Entry(String station, Component text) {
    }

    private static final Deque<Entry> RECENT = new ArrayDeque<>();

    public static synchronized void add(String station, String literalText) {
        if (literalText == null || literalText.isBlank())
            return;
        add(station, Component.literal(literalText));
    }

    public static synchronized void add(String station, Component text) {
        if (text == null)
            return;
        String site = station == null ? "" : station.trim();
        RECENT.addFirst(new Entry(site, Component.literal(LocalTime.now().format(TIME) + "  ").append(text)));
        while (RECENT.size() > MAX_ENTRIES)
            RECENT.removeLast();
    }

    public static synchronized List<Component> recent(int count, String stationFilter) {
        int limit = Math.max(0, count);
        String filter = stationFilter == null ? "" : stationFilter.trim().toLowerCase(Locale.ROOT);
        return RECENT.stream()
            .filter(entry -> matches(entry.station(), filter))
            .limit(limit)
            .map(Entry::text)
            .toList();
    }

    private static boolean matches(String station, String filter) {
        if (filter.isEmpty())
            return true;
        if (station == null || station.isBlank())
            return false;
        String name = station.trim().toLowerCase(Locale.ROOT);
        return name.equals(filter) || name.contains(filter) || filter.contains(name);
    }

    public static synchronized void clear() {
        RECENT.clear();
    }

    private BroadcastLog() {
    }
}
