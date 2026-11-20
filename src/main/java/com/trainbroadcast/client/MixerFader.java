package com.trainbroadcast.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 调音台风格的推子：一条带刻度的滑轨加一个推子帽。
 * 取值范围固定为 0.0 ~ 1.0，由调用方映射成百分比。
 */
@OnlyIn(Dist.CLIENT)
public class MixerFader extends AbstractSliderButton {

    private static final int TRACK_BG = 0xFF101217;
    private static final int TRACK_HIGHLIGHT = 0xFF3A3F4A;
    private static final int TICK_COLOR = 0xFF4A505C;
    private static final int CAP_COLOR = 0xFFD6D9E0;
    private static final int CAP_BORDER = 0xFF1A1C22;
    private static final int CAP_LINE = 0xFFE0A040;

    private final Runnable onValueChanged;

    public MixerFader(int x, int y, int width, int height, double value, Runnable onValueChanged) {
        super(x, y, width, height, Component.empty(), value);
        this.onValueChanged = onValueChanged;
    }

    /** 数值变化 0.0 ~ 1.0。 */
    public double faderValue() {
        return this.value;
    }

    public void setFaderValue(double value) {
        this.value = Math.max(0.0, Math.min(1.0, value));
        updateMessage();
    }

    @Override
    protected void updateMessage() {
        // 文本由界面自行绘制
        setMessage(Component.empty());
    }

    @Override
    protected void applyValue() {
        this.onValueChanged.run();
    }

    @Override
    public void renderWidget(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = this.width;
        int h = this.height;

        // 推子轨道
        int trackTop = y + h / 2 - 2;
        gui.fill(x, trackTop, x + w, trackTop + 4, TRACK_BG);
        gui.fill(x, trackTop + 1, x + w, trackTop + 2, this.isHovered() ? TRACK_HIGHLIGHT : 0xFF262A32);

        // 刻度线
        for (int i = 0; i <= 10; i++) {
            int tickX = x + 1 + (w - 2) * i / 10;
            boolean major = i % 5 == 0;
            int length = major ? 5 : 3;
            gui.fill(tickX, y + h / 2 + 4, tickX + 1, y + h / 2 + 4 + length, TICK_COLOR);
        }

        // 推子帽
        int capWidth = 10;
        int capHeight = h - 4;
        int capX = x + 1 + (int) Math.round((w - capWidth - 2) * this.value);
        int capY = y + 2;
        gui.fill(capX, capY, capX + capWidth, capY + capHeight, CAP_COLOR);
        gui.renderOutline(capX, capY, capWidth, capHeight, CAP_BORDER);
        gui.fill(capX, capY + capHeight / 2 - 1, capX + capWidth, capY + capHeight / 2 + 1, CAP_LINE);
    }
}
