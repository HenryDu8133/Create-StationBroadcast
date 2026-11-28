package com.trainbroadcast.announcement;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AnnouncementTemplateEngine {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");
    private static final Pattern CONDITIONAL = Pattern.compile("\\[([a-zA-Z_][a-zA-Z0-9_]*)\\](.*?)\\[/\\]", Pattern.DOTALL);
    private static final Set<String> LANGS = Set.of("ch", "ja", "zh", "en", "jp");
    private static final Pattern STATION_CODE = Pattern.compile("(?i)[a-z]{1,4}(-[a-z0-9]+)+");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u3000]+");
    private static final char SPACE_SENTINEL = '\u0001';

    private AnnouncementTemplateEngine() {}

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
            for (int i = 0; i < tokens.size(); i++)
                tokens.set(i, tokens.get(i).replace(SPACE_SENTINEL, ' '));
            String lang = detectLanguage(tokens, fallbackLang);
            for (String token : tokens)
                out.add(qualifyToken(token, lang));
        }
        return out;
    }

    private static String detectLanguage(List<String> tokens, String fallback) {
        for (String token : tokens) {
            String lang = languagePrefix(token);
            if (lang != null) return lang;
        }
        if (fallback == null || fallback.isBlank()) return "ch";
        String value = fallback.trim().toLowerCase(Locale.ROOT);
        return LANGS.contains(value) ? value : "ch";
    }

    private static String qualifyToken(String token, String lang) {
        if (token.isEmpty() || languagePrefix(token) != null)
            return token;
        if (STATION_CODE.matcher(token).matches() || NUMBER.matcher(token).matches())
            return lang + "-" + token;
        return token;
    }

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

    private static String sanitizeForToken(String raw, boolean quoted) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (quoted) return trimmed;
        return WHITESPACE.matcher(trimmed).replaceAll(String.valueOf(SPACE_SENTINEL));
    }

    public static AnnouncementContext withDefaults(AnnouncementContext.Builder base,
                                                   String lang,
                                                   String lineName) {
        if (base == null) base = AnnouncementContext.builder();
        if (lang != null && !lang.isEmpty()) base.lang(lang);
        if (lineName != null && !lineName.isEmpty()) base.line(lineName);
        return base.build();
    }
}
