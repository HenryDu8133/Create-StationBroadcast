package com.trainbroadcast.announcement;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯字符串模板引擎（零外部依赖，纯 JDK）。
 *
 * <p>将用户可写的模板字符串渲染为音频 token 序列。本类故意不引用任何 Minecraft /
 * NeoForge / TrainBroadcastConfig API，方便作为"标准库工具"在 mod 之外独立单元测试
 * 或在 javac 无 classpath 的情况下独立编译。所有"配置相关"的默认值（lang、line
 * 等）必须由调用方通过 {@link AnnouncementContext.Builder} 传入；提供了
 * {@link #withDefaults(AnnouncementContext.Builder, String, String)} 这样的纯参数版本
 * 作为便利 helper。
 *
 * <h3>模板语法（四层）</h3>
 * <ol>
 *   <li>{@code {placeholder}}     – 直接替换为上下文里的值；空白上下文 → 空串</li>
 *   <li>{@code [cond] body [/]}   – 条件块：{@code cond} 非空时才输出 {@code body}</li>
 *   <li>{@code "literal with spaces"} – 引号字面量：内部空格保留，整体算一个 token</li>
 *   <li>{@code segment1 | segment2} – 平行管道：两段 token 会按顺序拼起来（常用于中日双语）</li>
 * </ol>
 */
public final class AnnouncementTemplateEngine {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");
    private static final Pattern CONDITIONAL = Pattern.compile("\\[([a-zA-Z_][a-zA-Z0-9_]*)\\](.*?)\\[/\\]", Pattern.DOTALL);
    /** 语言前缀白名单；只有这些前缀才被视为"已经带语言"。 */
    private static final Set<String> LANGS = Set.of("ch", "ja", "zh", "en", "jp");
    /** 站点编号：CK-02、CE-01、CK-02-HC-01 这类带连字符的代号（不区分大小写）。 */
    private static final Pattern STATION_CODE = Pattern.compile("(?i)[a-z]{1,4}(-[a-z0-9]+)+");
    /** 纯数字：站台号、分钟数等。 */
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    /** 空白（含全角空格）：占位符值里的空白会把一个 token 拆成多个。 */
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u3000]+");
    /**
     * 占位符值里的空白在分词前替换成这个哨兵字符，分词后再还原成空格。
     *
     * <p>这样 {@code ja-{train_name}} 遇到 {@code "1210 Q1L“奔腾”"} 时仍然是一个 token，
     * 而且最终 token 里保留真实空格——音频库文件名本身就可能带空格
     * （{@code ch-1210 Q1L“奔腾”.wav}）。
     */
    private static final char SPACE_SENTINEL = '\u0001';

    private AnnouncementTemplateEngine() {}

    /**
     * 使用给定上下文把模板渲染成音频 token 列表（按播放顺序）。
     *
     * @param template 模板字符串，null/空白时返回空列表
     * @param ctx      占位符上下文；内部不会被修改
     */
    public static List<String> render(String template, AnnouncementContext ctx) {
        List<String> out = new ArrayList<>();
        if (template == null || template.isBlank())
            return out;

        String working = applyConditionals(template.strip(), ctx);
        working = applyPlaceholders(working, ctx);
        String fallbackLang = ctx.get("lang");

        for (String pipeSegment : working.split("\\|")) {
            List<String> tokens = new ArrayList<>();
            tokenizeSegment(pipeSegment, tokens);
            // 还原占位符里的空格：分词阶段用哨兵保护，避免被拆成多个 token
            for (int i = 0; i < tokens.size(); i++)
                tokens.set(i, tokens.get(i).replace(SPACE_SENTINEL, ' '));
            // 每个管道段（语言轨道）单独推断语言：段里出现 ja-* 就是日语轨，
            // 出现 ch-* 就是中文轨。这样同一个 {next_station} 能分别变成
            // ja-CK-02 / ch-CK-02，而不是两段都拿到裸 "CK-02"。
            String lang = detectLanguage(tokens, fallbackLang);
            for (String token : tokens)
                out.add(qualifyToken(token, lang));
        }
        return out;
    }

    /** 段内第一个带语言前缀的 token 决定整段语言；没有则用配置语言（默认中文）。 */
    private static String detectLanguage(List<String> tokens, String fallback) {
        for (String token : tokens) {
            String lang = languagePrefix(token);
            if (lang != null) return lang;
        }
        if (fallback == null || fallback.isBlank()) return "ch";
        String value = fallback.trim().toLowerCase(Locale.ROOT);
        return LANGS.contains(value) ? value : "ch";
    }

    /**
     * 给裸站名 / 裸数字补上语言前缀：
     * "CK-02" → "ch-CK-02" 或 "ja-CK-02"，"1" → "ch-1"。
     * 已带前缀的 token（ja-fc1）、音效（ksts/fc1/doorwarn）、中文站名保持不变。
     */
    private static String qualifyToken(String token, String lang) {
        if (token.isEmpty() || languagePrefix(token) != null)
            return token;
        if (STATION_CODE.matcher(token).matches() || NUMBER.matcher(token).matches())
            return lang + "-" + token;
        return token;
    }

    /** 返回 token 的语言前缀（ch/ja/zh/en/jp），不是语言前缀时返回 null。 */
    private static String languagePrefix(String token) {
        int dash = token.indexOf('-');
        if (dash <= 0 || dash > 3) return null;
        String prefix = token.substring(0, dash).toLowerCase(Locale.ROOT);
        return LANGS.contains(prefix) ? prefix : null;
    }

    private static String applyConditionals(String text, AnnouncementContext ctx) {
        Matcher m = CONDITIONAL.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(text, last, m.start());
            String cond = m.group(1);
            String body = m.group(2);
            if (ctx.has(cond))
                sb.append(body);
            last = m.end();
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }

    private static String applyPlaceholders(String text, AnnouncementContext ctx) {
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(text, last, m.start());
            String key = m.group(1);
            sb.append(sanitizeForToken(ctx.get(key), isInsideQuotes(text, m.start())));
            last = m.end();
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }

    /** 判断该位置是否处在 {@code "..."} 引号字面量内部（引号内的空格需要保留）。 */
    private static boolean isInsideQuotes(String text, int index) {
        int quotes = 0;
        int end = Math.min(index, text.length());
        for (int i = 0; i < end; i++) {
            if (text.charAt(i) == '"')
                quotes++;
        }
        return (quotes & 1) == 1;
    }

    private static void tokenizeSegment(String segment, List<String> out) {
        char[] c = segment.toCharArray();
        StringBuilder tok = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < c.length; i++) {
            char ch = c[i];
            if (ch == '"') {
                inQuote = !inQuote;
                if (!inQuote && tok.length() > 0) {
                    out.add(tok.toString());
                    tok.setLength(0);
                }
                continue;
            }
            if (inQuote) {
                tok.append(ch);
                continue;
            }
            if (Character.isWhitespace(ch)) {
                if (tok.length() > 0) {
                    out.add(tok.toString());
                    tok.setLength(0);
                }
            } else {
                tok.append(ch);
            }
        }
        if (tok.length() > 0)
            out.add(tok.toString());
    }

    /**
     * 站名等原样通过，这样形如 "中央駅" 的 token 直接对应文件名中的 CJK 字符。
     *
     * <p>非引号字面量里的空白先用哨兵字符保护起来（分词后再还原成空格）：
     * {@code ja-{train_name}} 遇到 {@code train_name = "1210 Q1L“奔腾”"} 时，
     * 若直接保留空格会被分词成 {@code ja-1210} 和 {@code Q1L“奔腾”} 两个 token，
     * 车次音频就丢了。
     */
    private static String sanitizeForToken(String raw, boolean quoted) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (quoted) return trimmed;
        return WHITESPACE.matcher(trimmed).replaceAll(String.valueOf(SPACE_SENTINEL));
    }

    /**
     * 便利方法：把通用的默认字段（语言、线路）注入到 builder 并 build。
     * 纯参数版本，不读取任何外部配置，便于测试。
     */
    public static AnnouncementContext withDefaults(AnnouncementContext.Builder base,
                                                   String lang,
                                                   String lineName) {
        if (base == null) base = AnnouncementContext.builder();
        if (lang != null && !lang.isEmpty()) base.lang(lang);
        if (lineName != null && !lineName.isEmpty()) base.line(lineName);
        return base.build();
    }
}
