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

    /**
     * 车次号 + 中文后缀（1150次 / GMN350号 / 1150 车），提取时只保留车次号。
     */
    private static final Pattern CODE_WITH_SUFFIX = Pattern.compile(
        "^([a-zA-Z]{0,4}[-_]?\\d{1,6})[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}号次车班]+$");

    /**
     * 文件名非法字符（Windows/跨平台）。注意全角引号 “ ”、空格本身是合法字符，
     * 音频库里真的可能叫 {@code ch-1210 Q1L“奔腾”.wav}，不能删。
     */
    private static final Pattern ILLEGAL_FILENAME =
        Pattern.compile("[\\\\/:*?\"<>|\\x00-\\x1F]");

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
     * 保守清洗：只去掉文件名非法字符，并处理“车次号 + 中文后缀”的情况。
     *
     * <p>空格、全角引号等一律保留——音频库文件名可能就是 {@code 1210 Q1L“奔腾”}
     * 这种原样形式；如果库里改用 {@code -} 或去掉符号，交给音频索引的模糊匹配兜底。
     */
    public static String normalizeForToken(String name) {
        if (name == null)
            return "";
        String trimmed = name.trim();
        if (trimmed.isEmpty())
            return "";

        String cleaned = ILLEGAL_FILENAME.matcher(trimmed).replaceAll("").trim();
        if (cleaned.isEmpty())
            return "";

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
}
