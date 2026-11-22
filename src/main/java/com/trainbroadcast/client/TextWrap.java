package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.Font;

/**
 * 屏幕与 3D 面板通用的文本换行 / 截断工具。
 *
 * <p>中文没有空格，按字逐个测量宽度换行；英文尽量在空格处断开。
 * 行数超过上限时在最后一行加省略号，保证永远不超出给定宽度与行数。
 */
final class TextWrap {

    static List<String> wrap(Font font, String text, int maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        if (font == null || text == null || text.isBlank() || maxWidth <= 0 || maxLines <= 0)
            return lines;
        String remaining = text.strip();
        while (!remaining.isEmpty() && lines.size() < maxLines) {
            int fit = fitLength(font, remaining, maxWidth);
            if (fit >= remaining.length()) {
                lines.add(remaining);
                remaining = "";
                break;
            }
            int cut = Math.max(1, fit);
            int space = remaining.lastIndexOf(' ', cut);
            if (space > cut / 2)
                cut = space;
            lines.add(remaining.substring(0, cut).stripTrailing());
            remaining = remaining.substring(cut).stripLeading();
        }
        if (!remaining.isEmpty() && !lines.isEmpty()) {
            int last = lines.size() - 1;
            lines.set(last, ellipsis(font, lines.get(last) + "…", maxWidth));
        }
        return lines;
    }

    /** 单行截断：放不下时把末尾换成省略号。 */
    static String ellipsis(Font font, String text, int maxWidth) {
        if (font == null || text == null || maxWidth <= 0)
            return "";
        if (font.width(text) <= maxWidth)
            return text;
        String dots = "…";
        int dotWidth = font.width(dots);
        int end = text.length();
        while (end > 0 && font.width(text.substring(0, end)) + dotWidth > maxWidth)
            end--;
        return end <= 0 ? dots : text.substring(0, end) + dots;
    }

    private static int fitLength(Font font, String text, int maxWidth) {
        int width = 0;
        for (int i = 0; i < text.length(); i++) {
            int charWidth = font.width(String.valueOf(text.charAt(i)));
            if (width + charWidth > maxWidth)
                return i;
            width += charWidth;
        }
        return text.length();
    }

    private TextWrap() {
    }
}
