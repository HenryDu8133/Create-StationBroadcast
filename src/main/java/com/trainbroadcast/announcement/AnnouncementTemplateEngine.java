package com.trainbroadcast.announcement;

import java.util.ArrayList;
import java.util.List;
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

        for (String pipeSegment : working.split("\\|")) {
            tokenizeSegment(pipeSegment, out);
        }
        return out;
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
            sb.append(sanitizeForToken(ctx.get(key)));
            last = m.end();
        }
        sb.append(text, last, text.length());
        return sb.toString();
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

    /** 站名等原样通过，这样形如 "中央駅" 的 token 直接对应文件名中的 CJK 字符。 */
    private static String sanitizeForToken(String raw) {
        if (raw == null) return "";
        return raw.trim();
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
