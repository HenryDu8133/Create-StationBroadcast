package com.trainbroadcast.announcement;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mojang.logging.LogUtils;

public final class TrainNameTokens {

    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();

    private static final int MAX_ALIASES = 4096;

    private static final Map<String, String> ALIASES = new ConcurrentHashMap<>();

    private static final Pattern CODE_WITH_SUFFIX = Pattern.compile(
        "^([a-zA-Z]{0,4}[-_]?\\d{1,6})[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}号次车班]+$");

    private static final Pattern ILLEGAL_FILENAME =
        Pattern.compile("[\\\\/:*?\"<>|\\x00-\\x1F]");

    private TrainNameTokens() {}

    public static void register(String rawName, String trainNo) {
        if (trainNo == null || trainNo.isBlank())
            return;
        String canonical = trainNo.trim();
        if (ALIASES.size() >= MAX_ALIASES)
            ALIASES.clear();
        put(rawName, canonical);
        put(canonical, canonical);
    }

    private static void put(String key, String value) {
        if (key == null)
            return;
        String trimmed = key.trim();
        if (!trimmed.isEmpty())
            ALIASES.put(trimmed.toLowerCase(Locale.ROOT), value);
    }

    public static String canonical(String rawName) {
        if (rawName == null)
            return "";
        String trimmed = rawName.trim();
        if (trimmed.isEmpty())
            return "";
        String mapped = ALIASES.get(trimmed.toLowerCase(Locale.ROOT));
        if (mapped != null && !mapped.isBlank())
            return mapped;

        String normalized = normalizeForToken(trimmed);
        if (!normalized.equals(trimmed))
            LOGGER.debug("TrainBroadcast train name normalized '{}' -> '{}' (no server-side audio mapping yet)", trimmed, normalized);
        return normalized;
    }

    public static String normalizeForToken(String name) {
        if (name == null)
            return "";
        String trimmed = name.trim();
        if (trimmed.isEmpty())
            return "";

        String cleaned = ILLEGAL_FILENAME.matcher(trimmed).replaceAll("").trim();
        if (cleaned.isEmpty())
            return "";

        Matcher suffix = CODE_WITH_SUFFIX.matcher(cleaned);
        if (suffix.matches())
            return suffix.group(1);
        return cleaned;
    }

    static String toHalfWidth(String value) {
        if (value == null || value.isEmpty())
            return "";
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\u3000') {
                sb.append(' ');
            } else if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
