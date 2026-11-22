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
 * 到时间自动消失，最多同时显示 3 条。
 */
@OnlyIn(Dist.CLIENT)
public final class ClientToasts {

    private static final int MAX_TOASTS = 3;
    private static final int MAX_WIDTH = 380;
    private static final int LINE_HEIGHT = 10;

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

    public static synchronized void render(GuiGraphics gui, Font font, int screenWidth, int screenHeight) {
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
            int height = 14 + lines.size() * LINE_HEIGHT + 6;
            y -= height;
            int x = (screenWidth - width) / 2;

            int border = toast.error() ? 0xFFD8564F : 0xFF3E9E63;
            int title = toast.error() ? 0xFFFF9088 : 0xFF7CF08C;
            gui.fill(x + 2, y + 2, x + width + 3, y + height + 3, 0x40000000);
            gui.fill(x, y, x + width, y + height, 0xF0181C21);
            gui.fill(x, y, x + width, y + 1, border);
            gui.fill(x, y + height - 1, x + width, y + height, border);
            gui.fill(x, y, x + 1, y + height, border);
            gui.fill(x + width - 1, y, x + width, y + height, border);

            gui.drawString(font, toast.error() ? "错误" : "提示", x + 8, y + 5, title, false);
            int lineY = y + 16;
            for (String line : lines) {
                gui.drawString(font, line, x + 10, lineY, 0xFFEDEFF2, false);
                lineY += LINE_HEIGHT;
            }
            y -= 6;
        }
    }

    private ClientToasts() {
    }
}
