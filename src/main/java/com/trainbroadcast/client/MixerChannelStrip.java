package com.trainbroadcast.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 调音台的一条通道：顶部是通道名，下面依次是电平指示灯、竖向推子和百分比。
 * 自身只负责绘制与坐标换算，鼠标命中及拖拽由界面统一处理。
 */
@OnlyIn(Dist.CLIENT)
public class MixerChannelStrip {

    private static final int BG = 0xFF1A1D24;
    private static final int BG_HOVER = 0xFF232730;
    private static final int BORDER = 0xFF333845;
    private static final int TRACK_BG = 0xFF0B0D11;
    private static final int TICK_COLOR = 0xFF4A505C;
    private static final int CAP_COLOR = 0xFFD6D9E0;
    private static final int CAP_BORDER = 0xFF14161C;
    private static final int TEXT_MAIN = 0xFFD6D9E0;
    private static final int TEXT_DIM = 0xFF8A8F9A;
    private static final int ACCENT = 0xFFE0A040;
    private static final int PLAYING = 0xFF5FBF7F;

    private static final int CAP_HEIGHT = 10;
    private static final int METER_TOP_OFFSET = 28;

    private final int x;
    private final int y;
    private final int width;
    private final int height;
    private final String name;
    private final String label;
    private final boolean master;

    private BlockPos speakerPos;
    /** 分区模式下这一条推子控制的多个音箱。 */
    private java.util.List<BlockPos> group = java.util.List.of();
    private double value = 0.5;
    private boolean playing;
    private int lastSentPercent = -1;
    private boolean hovered;
    /** 电平表当前显示值：起音快、回落慢，模拟机械表头。 */
    private float meterLevel;
    /** 让每条通道的模拟波形错开。 */
    private final double phase;

    public MixerChannelStrip(int x, int y, int width, int height, String name, String label, boolean master) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.name = name;
        this.label = label;
        this.master = master;
        this.phase = Math.abs(name.hashCode() % 628) / 100.0;
    }

    public BlockPos speakerPos() {
        return this.speakerPos;
    }

    public void setSpeakerPos(BlockPos pos) {
        this.speakerPos = pos;
    }

    public java.util.List<BlockPos> group() {
        return this.group;
    }

    public void setGroup(java.util.List<BlockPos> group) {
        this.group = java.util.List.copyOf(group);
    }

    public boolean isMaster() {
        return this.master;
    }

    public double value() {
        return this.value;
    }

    public void setValue(double value) {
        this.value = Math.max(0.0, Math.min(1.0, value));
    }

    public void setPlaying(boolean playing) {
        this.playing = playing;
    }

    public int lastSentPercent() {
        return this.lastSentPercent;
    }

    public void setLastSentPercent(int percent) {
        this.lastSentPercent = percent;
    }

    public boolean contains(double mouseX, double mouseY) {
        return mouseX >= this.x && mouseX < this.x + this.width
            && mouseY >= this.y && mouseY < this.y + this.height;
    }

    private int trackTop() {
        return this.y + METER_TOP_OFFSET;
    }

    private int trackBottom() {
        return this.y + this.height - 20;
    }

    private int travel() {
        return Math.max(1, this.trackBottom() - CAP_HEIGHT - this.trackTop());
    }

    /** 根据鼠标纵向位置换算出 0.0 ~ 1.0 的推子值。 */
    public double valueAt(double mouseY) {
        double center = this.trackBottom() - CAP_HEIGHT / 2.0;
        double v = (center - mouseY) / this.travel();
        return Math.max(0.0, Math.min(1.0, v));
    }

    public void render(GuiGraphics gui, int mouseX, int mouseY) {
        this.hovered = contains(mouseX, mouseY);
        Font font = Minecraft.getInstance().font;

        // 模拟音频电平：播放时按多段正弦起伏，停止后归零
        float target = 0.0F;
        if (this.playing) {
            double t = (System.currentTimeMillis() % 60_000L) / 1000.0;
            double wave = 0.55
                + 0.20 * Math.sin(t * 5.3 + this.phase)
                + 0.12 * Math.sin(t * 11.7 + this.phase * 1.7)
                + 0.08 * Math.sin(t * 23.1 + this.phase * 2.3);
            target = (float) Math.max(0.05, Math.min(1.0, wave));
        }
        target *= (float) Math.min(1.0, this.value * 2.0);
        this.meterLevel = target > this.meterLevel
            ? target
            : this.meterLevel + (target - this.meterLevel) * 0.2F;

        gui.fill(this.x, this.y, this.x + this.width, this.y + this.height, this.hovered ? BG_HOVER : BG);
        int border = this.master ? ACCENT : this.playing ? PLAYING : BORDER;
        gui.renderOutline(this.x, this.y, this.width, this.height, border);

        // 通道名称
        String shown = font.plainSubstrByWidth(this.name, this.width - 6);
        gui.drawString(font, shown, this.x + (this.width - font.width(shown)) / 2, this.y + 4,
            this.master ? ACCENT : TEXT_MAIN, false);
        String sub = font.plainSubstrByWidth(this.label, this.width - 6);
        gui.drawString(font, sub, this.x + (this.width - font.width(sub)) / 2, this.y + 15, TEXT_DIM, false);

        // 播放中在右上角点一颗绿灯
        if (this.playing)
            gui.fill(this.x + this.width - 7, this.y + 4, this.x + this.width - 4, this.y + 7, PLAYING);

        int top = this.trackTop();
        int bottom = this.trackBottom();
        int cx = this.x + this.width / 2 + 3;

        renderMeter(gui, this.x + 7, top, bottom, this.meterLevel);

        // 推子槽
        gui.fill(cx - 2, top - 2, cx + 2, bottom + 2, TRACK_BG);
        gui.fill(cx - 1, top - 1, cx + 1, bottom + 1, 0xFF262A32);

        // 刻度：0 dB 在顶部，向下为负值（1.0 / 0.5 / 0.25 / 0.125 / 0.0625 → 0/-6/-12/-18/-24 dB）
        int travel = travel();
        for (int i = 0; i <= 10; i++) {
            int tickY = bottom - CAP_HEIGHT / 2 - travel * i / 10;
            boolean major = i % 5 == 0;
            gui.fill(cx + 4, tickY, cx + (major ? 9 : 7), tickY + 1, TICK_COLOR);
            gui.fill(cx - (major ? 9 : 7), tickY, cx - 4, tickY + 1, TICK_COLOR);
        }

        // 推子帽
        int capWidth = Math.min(this.width - 12, 26);
        int capX = cx - capWidth / 2;
        int capY = bottom - CAP_HEIGHT - (int) Math.round(travel * this.value);
        gui.fill(capX, capY, capX + capWidth, capY + CAP_HEIGHT, CAP_COLOR);
        gui.renderOutline(capX, capY, capWidth, CAP_HEIGHT, CAP_BORDER);
        gui.fill(capX, capY + CAP_HEIGHT / 2 - 1, capX + capWidth, capY + CAP_HEIGHT / 2 + 1,
            this.master ? ACCENT : 0xFF3A3F4A);

        // dB 读数：0 dB 为最大，向下为负值
        String db = dbText(this.value);
        gui.drawString(font, db, this.x + (this.width - font.width(db)) / 2, this.y + this.height - 11,
            this.master ? ACCENT : TEXT_MAIN, false);
    }

    /** 推子行程对应的最小增益（dB）。顶部 0 dB，底部 -40 dB。 */
    private static final double MIN_DB = -40.0;

    /** 推子位置 0~1 → 线性增益。 */
    public static float faderToVolume(double value) {
        double clamped = Math.max(0.0, Math.min(1.0, value));
        double db = MIN_DB * (1.0 - clamped);
        return (float) Math.pow(10.0, db / 20.0);
    }

    /** 线性增益 → 推子位置（用于把已保存的音量还原到推子行程）。 */
    public static double volumeToFader(float volume) {
        if (volume <= 0.0001F)
            return 0.0;
        double db = 20.0 * Math.log10(volume);
        return Math.max(0.0, Math.min(1.0, (db - MIN_DB) / -MIN_DB));
    }

    /** 线性增益 → 调音台 dB 读数（0 dB 为满值，向下为负）。 */
    private static String dbText(double value) {
        if (value <= 0.002)
            return "-∞ dB";
        double db = MIN_DB * (1.0 - Math.max(0.0, Math.min(1.0, value)));
        return String.format(java.util.Locale.ROOT, "%.1f dB", Math.min(0.0, db));
    }

    /** 当前电平表读数（0~100）。 */
    public int meterPercent() {
        return Math.max(0, Math.min(100, Math.round(this.meterLevel * 100.0F)));
    }

    /** 竖向电平灯：底部为绿，中段黄，顶部红，按实时电平点亮。 */
    private void renderMeter(GuiGraphics gui, int meterX, int top, int bottom, float level) {
        int zone = bottom - top;
        if (zone < 20)
            return;
        int segments = Math.min(12, Math.max(4, zone / 4));
        int segHeight = 2;
        int lit = (int) Math.round(level * segments);
        for (int i = 0; i < segments; i++) {
            int segY = bottom - (i + 1) * (segHeight + 1);
            int color;
            if (i >= segments - 2) {
                color = 0xFFE05050;
            } else if (i >= segments - 4) {
                color = 0xFFE0C040;
            } else {
                color = 0xFF3FBF6F;
            }
            gui.fill(meterX, segY, meterX + 5, segY + segHeight, i < lit ? color : 0xFF23262E);
        }
    }
}
