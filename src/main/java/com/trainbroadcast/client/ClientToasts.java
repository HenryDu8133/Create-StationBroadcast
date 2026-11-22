package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 控制台 / 主机界面内的提示弹窗队列。
 *
 * <p>替代原来的动作栏提示：错误红色、成功绿色，自动换行并居中显示在屏幕底部，
 * 到时间自动消失，最多同时显示 3 条。外观跟随宿主界面主题：
 * 控制台是浅色 Windows 风格，主机是深色风格。
 */
@OnlyIn(Dist.CLIENT)
public final class ClientToasts {

    private static final int MAX_TOASTS = 3;
    private static final int MAX_WIDTH = 380;
    private static final int LINE_HEIGHT = 10;
    /** 标题栏高度，与界面内其它弹窗保持一致。 */
    private static final int HEADER_H = 16;

    private record Toast(String message, boolean error, long expireAt) {
    }

    private static final List<Toast> TOASTS = new ArrayList<>();

    public static synchronized void show(String message, boolean error, int durationMs) {
        if (message == null || message.isBlank())
            return;
        long expire = System.currentTimeMillis() + Math.max(1_000, durationMs);
        TOASTS.add(new Toast(message.trim(), error, expire));
        while (TOASTS.size() > MAX_TOASTS)
            TOASTS.remove(0);
    }

    /**
     * @param light 宿主界面是否为浅色主题（控制台 true，主机 false）
     */
    public static synchronized void render(GuiGraphics gui, Font font, int screenWidth, int screenHeight,
                                           boolean light) {
        if (TOASTS.isEmpty() || font == null)
            return;
        long now = System.currentTimeMillis();
        TOASTS.removeIf(toast -> now > toast.expireAt());
        if (TOASTS.isEmpty())
            return;

        int maxWidth = Math.min(MAX_WIDTH, Math.max(160, screenWidth - 60));
        int y = screenHeight - 42;

        // 最新一条在最下面，旧的往上堆
        for (int i = TOASTS.size() - 1; i >= 0; i--) {
            Toast toast = TOASTS.get(i);
            List<String> lines = TextWrap.wrap(font, toast.message(), maxWidth - 20, 3);
            int textWidth = 0;
            for (String line : lines)
                textWidth = Math.max(textWidth, font.width(line));
            int width = Math.max(140, Math.min(maxWidth, textWidth + 22));
            int height = HEADER_H + 5 + lines.size() * LINE_HEIGHT + 4;
            y -= height;
            int x = (screenWidth - width) / 2;

            gui.fill(x + 2, y + 2, x + width + 3, y + height + 3, 0x40000000);
            if (light) {
                drawLight(gui, font, toast, lines, x, y, width, height);
            } else {
                drawDark(gui, font, toast, lines, x, y, width, height);
            }
            y -= 6;
        }
    }

    /** 浅色主题：与控制台窗口一致的白底、灰边、蓝色标题栏。 */
    private static void drawLight(GuiGraphics gui, Font font, Toast toast, List<String> lines,
                                  int x, int y, int width, int height) {
        gui.fill(x, y, x + width, y + height, 0xFFF2F2F2);
        gui.fill(x, y, x + width, y + 1, 0xFF8E9296);
        gui.fill(x, y + height - 1, x + width, y + height, 0xFF8E9296);
        gui.fill(x, y, x + 1, y + height, 0xFF8E9296);
        gui.fill(x + width - 1, y, x + width, y + height, 0xFF8E9296);
        gui.fill(x + 1, y + 1, x + width - 1, y + HEADER_H, 0xFF2F6FB5);
        gui.drawString(font, toast.error() ? "错误" : "提示", x + 8, y + 4, 0xFFFFFFFF, false);

        int color = toast.error() ? 0xFFC0392B : 0xFF1F2226;
        int lineY = y + HEADER_H + 5;
        for (String line : lines) {
            gui.drawString(font, line, x + 10, lineY, color, false);
            lineY += LINE_HEIGHT;
        }
    }

    /** 深色主题：与主机界面一致的黑底彩边。 */
    private static void drawDark(GuiGraphics gui, Font font, Toast toast, List<String> lines,
                                 int x, int y, int width, int height) {
        int border = toast.error() ? 0xFFD8564F : 0xFF3E9E63;
        int title = toast.error() ? 0xFFFF9088 : 0xFF7CF08C;
        gui.fill(x, y, x + width, y + height, 0xF0181C21);
        gui.fill(x, y, x + width, y + 1, border);
        gui.fill(x, y + height - 1, x + width, y + height, border);
        gui.fill(x, y, x + 1, y + height, border);
        gui.fill(x + width - 1, y, x + width, y + height, border);

        gui.drawString(font, toast.error() ? "错误" : "提示", x + 8, y + 4, title, false);
        int lineY = y + HEADER_H + 5;
        for (String line : lines) {
            gui.drawString(font, line, x + 10, lineY, 0xFFEDEFF2, false);
            lineY += LINE_HEIGHT;
        }
    }

    private ClientToasts() {
    }
}
