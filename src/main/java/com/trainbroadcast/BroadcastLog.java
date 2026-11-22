package com.trainbroadcast;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * 服务端最近播报记录，供广播主机 / 控制台的「列车状态」页显示。
 * 每条记录带上所属站点，查询时按站点过滤，避免不同站的主机看到别人的日志。
 */
public final class BroadcastLog {

    private static final int MAX_ENTRIES = 200;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private record Entry(String station, String text) {
    }

    private static final Deque<Entry> RECENT = new ArrayDeque<>();

    public static synchronized void add(String station, String text) {
        if (text == null || text.isBlank())
            return;
        String site = station == null ? "" : station.trim();
        RECENT.addFirst(new Entry(site, LocalTime.now().format(TIME) + "  " + text));
        while (RECENT.size() > MAX_ENTRIES)
            RECENT.removeLast();
    }

    /** 只返回属于 {@code stationFilter} 的记录；过滤为空时返回全部。 */
    public static synchronized List<String> recent(int count, String stationFilter) {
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
