package com.trainbroadcast.announcement;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mojang.logging.LogUtils;

/**
 * 车次名 → 音频 token 车次号的对齐工具。
 *
 * <p>游戏里的车次显示名经常带空格、全角符号、括号、后缀（如
 * {@code GMN 350}、{@code 1150（回送）}、{@code 1150次}），而音频服务端
 * 生成的文件名只用车次号（{@code ja-1150} / {@code ch-GMN-350}）。
 * 直接把显示名拼进 token 会匹配不到音频，导致车次段被静默跳过。
 *
 * <p>这里优先使用音频服务端 {@code /api/mod/train-report} 返回的
 * {@code trainName → trainNo} 映射（最权威）；还没上报过时退化为一次保守清洗。
 */
public final class TrainNameTokens {

    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();

    /** 映射条目上限，避免长期运行时无限增长。 */
    private static final int MAX_ALIASES = 4096;

    private static final Map<String, String> ALIASES = new ConcurrentHashMap<>();

    /** 车次号形态：最多 4 个字母 + 可选分隔符 + 数字，例如 1150 / GMN-350 / K123。 */
    private static final Pattern TRAIN_CODE =
        Pattern.compile("(?i)[a-z]{0,4}[-_ ]?\\d{1,6}");

    /** 车次号 + 中文后缀（1150次 / GMN350号 / 1150 车），提取时只保留车次号。 */
    private static final Pattern CODE_WITH_SUFFIX = Pattern.compile(
        "^([a-zA-Z]{0,4}[-_]?\\d{1,6})[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}号次车班]+$");

    /** 空白（含全角空格）。 */
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u3000]+");

    /** token 里允许保留的字符：字母、数字、连字符、下划线，以及中日文站名。 */
    private static final Pattern ILLEGAL = Pattern.compile(
        "[^\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}A-Za-z0-9\\-_]");

    private TrainNameTokens() {}

    /** 记录音频服务端返回的映射（trainName 与 trainNo 都作为键，便于两种显示名都能命中）。 */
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

    /**
     * 把车次显示名换成音频库实际使用的车次号。
     * 有服务端映射时直接用映射值；没有时做一次保守清洗，绝不返回空串覆盖原名。
     */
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
            LOGGER.debug("TrainBroadcast 车次名清洗 '{}' -> '{}'（尚无音频服务端映射）", trimmed, normalized);
        return normalized;
    }

    /**
     * 保守清洗：全角转半角 → 空白转连字符 → 去掉文件名非法字符 → 提取“车次号 + 中文后缀”。
     *
     * <p>不确定的情况保持原样（例如纯中文车次名），交给音频索引的模糊匹配兜底。
     */
    public static String normalizeForToken(String name) {
        String half = toHalfWidth(name).trim();
        if (half.isEmpty())
            return "";

        String spaced = WHITESPACE.matcher(half).replaceAll("-");
        String cleaned = ILLEGAL.matcher(spaced).replaceAll("");
        if (cleaned.isEmpty())
            cleaned = half;

        // "1150次" / "1150(回送)" → 1150
        Matcher suffix = CODE_WITH_SUFFIX.matcher(cleaned);
        if (suffix.matches())
            return suffix.group(1);
        return cleaned;
    }

    /** 全角 ASCII / 全角空格转半角，便于与音频文件名对齐。 */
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

    /** 暴露给其它包做 loose 匹配时复用。 */
    public static boolean looksLikeTrainCode(String value) {
        return value != null && TRAIN_CODE.matcher(value.trim()).matches();
    }
}
