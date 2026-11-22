package com.trainbroadcast;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * 服务端最近播报记录，供广播主机的「列车状态」页显示。
 * 只保留最近若干条，时间使用服务器本地时间。
 */
public final class BroadcastLog {

    private static final int MAX_ENTRIES = 200;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final Deque<String> RECENT = new ArrayDeque<>();

    public static synchronized void add(String text) {
        if (text == null || text.isBlank())
            return;
        RECENT.addFirst(LocalTime.now().format(TIME) + "  " + text);
        while (RECENT.size() > MAX_ENTRIES)
            RECENT.removeLast();
    }

    public static synchronized List<String> recent(int count) {
        return RECENT.stream().limit(Math.max(0, count)).toList();
    }

    public static synchronized void clear() {
        RECENT.clear();
    }

    private BroadcastLog() {
    }
}
