package com.trainbroadcast.client;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.trainbroadcast.network.AnnouncementFinishedPacket;
import com.trainbroadcast.network.BroadcastConsoleBindPacket;
import com.trainbroadcast.network.BroadcastConsoleOpenPacket;
import com.trainbroadcast.network.BroadcastHostPlayPacket;
import com.trainbroadcast.network.BroadcastHostTrainStatusPacket;
import com.trainbroadcast.network.BroadcastHostTrainStatusRequestPacket;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 广播控制台界面：仿 Windows 铁路客运广播调度软件的窗口化全屏布局。
 *
 * <p>顶部工具栏只保留真实可用的按钮（刷新列表 / 停止播放 / 手动广播 / 站点配置），
 * 中部为列车实时表格，底部为值班状态栏。
 */
@OnlyIn(Dist.CLIENT)
public class BroadcastConsoleScreen extends Screen {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm:ss");

    private static final int WIN_BG = 0xFFF2F2F2;
    private static final int WIN_BORDER = 0xFF8E9296;
    private static final int WIN_EDGE_LIGHT = 0xFFFFFFFF;
    private static final int WIN_EDGE_DARK = 0xFFB8BABD;
    private static final int TITLE_BG = 0xFFEFEFEF;
    private static final int TITLE_BG2 = 0xFFFBFBFB;
    private static final int TOOLBAR_BG = 0xFFF6F6F6;
    private static final int BTN_FACE = 0xFFF0F0F0;
    private static final int BTN_HOVER = 0xFFE2F0FB;
    private static final int BTN_BORDER = 0xFFA9ADB2;
    private static final int BTN_SHADOW = 0xFF8B8E92;
    private static final int BTN_PRESS = 0xFFD5E8F7;
    private static final int TABLE_HEADER_TOP = 0xFFF3F3F3;
    private static final int TABLE_HEADER_BOTTOM = 0xFFE1E1E1;
    private static final int GRID = 0xFFD3D5D8;
    private static final int ROW_A = 0xFFFFFFFF;
    private static final int ROW_B = 0xFFFAFAFA;
    private static final int ROW_SELECT = 0xFFCBE4FA;
    private static final int ROW_HOVER = 0xFFEDF5FC;
    private static final int TEXT = 0xFF1F2226;
    private static final int TEXT_DIM = 0xFF666B71;
    private static final int TEXT_BLUE = 0xFF1F5C99;
    private static final int TEXT_RED = 0xFFC0392B;
    private static final int TEXT_GREEN = 0xFF1E7A45;
    private static final int ACCENT_BLUE = 0xFF2F6FB5;
    private static final int CLOCK_BG = 0xFF14171A;

    private static final int ICON_NONE = 0;
    private static final int ICON_REFRESH = 1;
    private static final int ICON_STOP = 2;
    private static final int ICON_BROADCAST = 3;
    private static final int ICON_CONFIG = 4;

    private static final String[] COLS = {"车次", "列车类型", "线路", "发站", "到站", "终到站",
        "到点", "开点", "站台", "状态", "晚点", "变更情况"};
    private static final float[] WEIGHTS = {0.095F, 0.085F, 0.095F, 0.11F, 0.11F, 0.11F,
        0.065F, 0.065F, 0.055F, 0.075F, 0.065F, 0.07F};

    private static final int TITLE_H = 22;
    private static final int TOOLBAR_H = 56;
    private static final int STATUS_H = 22;
    private static final int HEADER_H = 18;
    private static final int ROW_H = 20;
    private static final int BTN_W = 56;
    private static final int BTN_H = 46;
    private static final int PRESET_ROW_H = 14;

    private final BlockPos consolePos;

    private String stationId = "";
    private String chineseName = "";
    private List<String> coveredStations = List.of();
    private List<String> presets = List.of();
    private int speakerCount;

    private List<BroadcastHostTrainStatusPacket.TrainRow> rows = List.of();
    private List<String> broadcastLog = List.of();
    private String nowPlaying = "";
    private int scroll;
    private int selectedRow = -1;
    private int pollTicks;
    private String status = "";

    private boolean bindDialogOpen;
    private boolean broadcastDialogOpen;
    private int presetScroll;
    private int stationScroll;
    private int selectedPreset = -1;
    private final Set<String> chosenStations = new LinkedHashSet<>();

    private int winX;
    private int winY;
    private int winW;
    private int winH;
    private int tableX;
    private int tableW;
    private int headerY;
    private int bodyTop;
    private int bodyBottom;
    private final int[] colWidths = new int[COLS.length];

    private int bindDlgX;
    private int bindDlgY;
    private static final int BIND_W = 300;
    private static final int BIND_H = 150;

    private int bcDlgX;
    private int bcDlgY;
    private int bcDlgW;
    private int bcDlgH;

    private Button refreshBtn;
    private Button stopBtn;
    private Button manualBtn;
    private Button configBtn;

    private EditBox bindStationBox;
    private EditBox bindNameBox;
    private Button bindOkBtn;
    private Button bindCancelBtn;

    private Button bcStartBtn;
    private Button bcCancelBtn;
    private Button bcAllBtn;
    private Button bcNoneBtn;

    public BroadcastConsoleScreen(BroadcastConsoleOpenPacket packet) {
        super(Component.literal("全自动铁路客运广播系统"));
        this.consolePos = packet.consolePos();
        applyOpen(packet);
        this.bindDialogOpen = this.stationId.isEmpty();
    }

    public static void open(BroadcastConsoleOpenPacket packet) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof BroadcastConsoleScreen screen
                && screen.consolePos.equals(packet.consolePos())) {
            screen.applyOpen(packet);
            screen.refreshWidgets();
            return;
        }
        minecraft.setScreen(new BroadcastConsoleScreen(packet));
    }

    private void applyOpen(BroadcastConsoleOpenPacket packet) {
        this.stationId = packet.stationId() == null ? "" : packet.stationId().trim();
        this.chineseName = packet.chineseName() == null ? "" : packet.chineseName().trim();
        this.coveredStations = packet.coveredStations();
        this.presets = packet.presets();
        this.speakerCount = packet.speakerCount();
        this.chosenStations.retainAll(this.coveredStations);
        if (this.chosenStations.isEmpty())
            this.chosenStations.addAll(this.coveredStations);
        if (this.selectedPreset >= this.presets.size())
            this.selectedPreset = -1;
        if (!this.stationId.isEmpty())
            this.bindDialogOpen = false;
    }

    public void receiveTrainStatus(BroadcastHostTrainStatusPacket packet) {
        if (!this.consolePos.equals(packet.hostPos()))
            return;
        this.rows = packet.rows();
        this.broadcastLog = packet.log();
        this.nowPlaying = packet.nowPlaying() == null ? "" : packet.nowPlaying();
        if (this.selectedRow >= this.rows.size())
            this.selectedRow = -1;
        this.scroll = Math.max(0, Math.min(this.scroll, maxScroll()));
    }

    @Override
    public void tick() {
        super.tick();
        if (++this.pollTicks % 20 == 0)
            PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(this.consolePos));
    }

    @Override
    protected void init() {
        this.clearWidgets();

        this.winX = 8;
        this.winY = 8;
        this.winW = this.width - 16;
        this.winH = this.height - 16;

        this.tableX = this.winX + 4;
        this.tableW = this.winW - 8;
        this.headerY = this.winY + TITLE_H + TOOLBAR_H;
        this.bodyTop = this.headerY + HEADER_H;
        this.bodyBottom = this.winY + this.winH - STATUS_H - 2;

        int total = 0;
        for (int i = 0; i < COLS.length; i++) {
            this.colWidths[i] = i == COLS.length - 1
                ? this.tableW - total
                : Math.round(this.tableW * WEIGHTS[i]);
            total += this.colWidths[i];
        }

        int buttonY = this.winY + TITLE_H + 5;
        int buttonX = this.winX + 8;
        this.refreshBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("刷新列表"),
                b -> refreshList()).bounds(buttonX, buttonY, BTN_W, BTN_H)
            .build(b -> new ToolButton(b, ICON_REFRESH)));
        this.stopBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("停止播放"),
                b -> stopPlayback()).bounds(buttonX + BTN_W + 6, buttonY, BTN_W, BTN_H)
            .build(b -> new ToolButton(b, ICON_STOP)));
        this.manualBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("手动广播"),
                b -> openBroadcastDialog()).bounds(buttonX + (BTN_W + 6) * 2, buttonY, BTN_W, BTN_H)
            .build(b -> new ToolButton(b, ICON_BROADCAST)));
        this.configBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("站点配置"),
                b -> openBindDialog()).bounds(buttonX + (BTN_W + 6) * 3, buttonY, BTN_W, BTN_H)
            .build(b -> new ToolButton(b, ICON_CONFIG)));

        this.bindDlgX = (this.width - BIND_W) / 2;
        this.bindDlgY = (this.height - BIND_H) / 2;
        this.bindStationBox = new EditBox(this.font, this.bindDlgX + 100, this.bindDlgY + 30, 180, 18,
            Component.literal("站点编号"));
        this.bindStationBox.setMaxLength(64);
        this.bindStationBox.setValue(this.stationId);
        this.addRenderableWidget(this.bindStationBox);
        this.bindNameBox = new EditBox(this.font, this.bindDlgX + 100, this.bindDlgY + 58, 180, 18,
            Component.literal("中文名称"));
        this.bindNameBox.setMaxLength(64);
        this.bindNameBox.setValue(this.chineseName);
        this.addRenderableWidget(this.bindNameBox);
        this.bindOkBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("确定"),
                b -> submitBind()).bounds(this.bindDlgX + 136, this.bindDlgY + 112, 66, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.bindCancelBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("取消"),
                b -> closeBindDialog()).bounds(this.bindDlgX + 210, this.bindDlgY + 112, 66, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));

        this.bcDlgW = Math.min(480, this.width - 60);
        this.bcDlgH = Math.min(320, this.height - 60);
        this.bcDlgX = (this.width - this.bcDlgW) / 2;
        this.bcDlgY = (this.height - this.bcDlgH) / 2;
        int footerY = this.bcDlgY + this.bcDlgH - 30;
        this.bcStartBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("开始广播"),
                b -> startManualBroadcast()).bounds(this.bcDlgX + this.bcDlgW - 264, footerY, 84, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.bcCancelBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("取消"),
                b -> closeBroadcastDialog()).bounds(this.bcDlgX + this.bcDlgW - 174, footerY, 66, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.bcAllBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("全选"),
                b -> selectAllStations()).bounds(this.bcDlgX + this.bcDlgW - 124, this.bcDlgY + 34, 44, 16)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.bcNoneBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("清空"),
                b -> clearStations()).bounds(this.bcDlgX + this.bcDlgW - 76, this.bcDlgY + 34, 44, 16)
            .build(b -> new ToolButton(b, ICON_NONE)));

        refreshWidgets();
    }

    private void refreshWidgets() {
        boolean main = !this.bindDialogOpen && !this.broadcastDialogOpen;
        setVisible(this.refreshBtn, main);
        setVisible(this.stopBtn, main);
        setVisible(this.manualBtn, main);
        setVisible(this.configBtn, main);

        setVisible(this.bindStationBox, this.bindDialogOpen);
        setVisible(this.bindNameBox, this.bindDialogOpen);
        setVisible(this.bindOkBtn, this.bindDialogOpen);
        setVisible(this.bindCancelBtn, this.bindDialogOpen);

        setVisible(this.bcStartBtn, this.broadcastDialogOpen);
        setVisible(this.bcCancelBtn, this.broadcastDialogOpen);
        setVisible(this.bcAllBtn, this.broadcastDialogOpen);
        setVisible(this.bcNoneBtn, this.broadcastDialogOpen);
    }

    private static void setVisible(Button button, boolean visible) {
        if (button != null)
            button.visible = visible;
    }

    private static void setVisible(EditBox box, boolean visible) {
        if (box != null)
            box.visible = visible;
    }

    // ------------------------------------------------------------------
    // 操作
    // ------------------------------------------------------------------

    private void refreshList() {
        PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(this.consolePos));
        this.status = "列表已刷新";
    }

    private void stopPlayback() {
        PacketDistributor.sendToServer(new com.trainbroadcast.network.BroadcastConsoleStopPacket(this.consolePos));
        long session = AnnouncementSequencer.currentSession();
        if (session != -1L)
            PacketDistributor.sendToServer(new AnnouncementFinishedPacket(session));
        AnnouncementSequencer.stop();
        this.nowPlaying = "";
        this.status = "已停止播放";
    }

    private void openBindDialog() {
        this.bindDialogOpen = true;
        this.broadcastDialogOpen = false;
        if (this.bindStationBox != null) {
            this.bindStationBox.setValue(this.stationId);
            this.bindNameBox.setValue(this.chineseName);
        }
        refreshWidgets();
    }

    private void closeBindDialog() {
        this.bindDialogOpen = false;
        refreshWidgets();
    }

    private void submitBind() {
        String id = this.bindStationBox == null ? "" : this.bindStationBox.getValue().trim();
        String name = this.bindNameBox == null ? "" : this.bindNameBox.getValue().trim();
        if (id.isEmpty()) {
            this.status = "站点编号不能为空";
            return;
        }
        PacketDistributor.sendToServer(new BroadcastConsoleBindPacket(this.consolePos, id, name));
        this.stationId = id;
        this.chineseName = name;
        this.bindDialogOpen = false;
        this.status = "站点绑定已保存";
        refreshWidgets();
    }

    private void openBroadcastDialog() {
        if (this.coveredStations.isEmpty()) {
            this.status = "未匹配到站点，请先检查站点编号";
            return;
        }
        if (this.presets.isEmpty()) {
            this.status = "音频库中暂无 presets 音频，请先同步音频库";
            return;
        }
        this.bindDialogOpen = false;
        this.broadcastDialogOpen = true;
        this.presetScroll = 0;
        this.stationScroll = 0;
        if (this.selectedPreset < 0 || this.selectedPreset >= this.presets.size())
            this.selectedPreset = 0;
        if (this.chosenStations.isEmpty())
            this.chosenStations.addAll(this.coveredStations);
        refreshWidgets();
    }

    private void closeBroadcastDialog() {
        this.broadcastDialogOpen = false;
        refreshWidgets();
    }

    private void selectAllStations() {
        this.chosenStations.clear();
        this.chosenStations.addAll(this.coveredStations);
    }

    private void clearStations() {
        this.chosenStations.clear();
    }

    private void startManualBroadcast() {
        if (this.selectedPreset < 0 || this.selectedPreset >= this.presets.size()) {
            this.status = "请选择要播放的音频";
            return;
        }
        if (this.chosenStations.isEmpty()) {
            this.status = "请至少选择一个播放区域";
            return;
        }
        String token = this.presets.get(this.selectedPreset);
        PacketDistributor.sendToServer(new BroadcastHostPlayPacket(
            this.consolePos, List.copyOf(this.chosenStations), token, List.of()));
        this.broadcastDialogOpen = false;
        this.status = "已请求广播: " + token;
        refreshWidgets();
    }

    // ------------------------------------------------------------------
    // 交互
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.bindDialogOpen) {
            if (!inside(mouseX, mouseY, this.bindDlgX, this.bindDlgY, BIND_W, BIND_H))
                return true;
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (this.broadcastDialogOpen) {
            if (handleBroadcastDialogClick(mouseX, mouseY))
                return true;
            if (!inside(mouseX, mouseY, this.bcDlgX, this.bcDlgY, this.bcDlgW, this.bcDlgH))
                return true;
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (inside(mouseX, mouseY, this.winX + this.winW - 20, this.winY + 4, 14, 14)) {
            onClose();
            return true;
        }
        if (mouseX >= this.tableX && mouseX <= this.tableX + this.tableW
                && mouseY >= this.bodyTop && mouseY <= this.bodyBottom) {
            int index = (int) ((mouseY - this.bodyTop + this.scroll) / ROW_H);
            this.selectedRow = index >= 0 && index < this.rows.size() ? index : -1;
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** 返回 true 表示点击已被弹窗内部（列表/复选）消费。 */
    private boolean handleBroadcastDialogClick(double mouseX, double mouseY) {
        int listX = this.bcDlgX + 12;
        int listY = this.bcDlgY + 52;
        int listW = this.bcDlgW / 2 - 16;
        int listH = this.bcDlgH - 104;
        if (inside(mouseX, mouseY, listX, listY, listW, listH)) {
            int index = (int) ((mouseY - listY + this.presetScroll) / PRESET_ROW_H);
            if (index >= 0 && index < this.presets.size())
                this.selectedPreset = index;
            return true;
        }
        int stationX = this.bcDlgX + this.bcDlgW / 2 + 8;
        int stationY = listY;
        int stationW = this.bcDlgW / 2 - 20;
        if (inside(mouseX, mouseY, stationX, stationY, stationW, listH)) {
            int index = (int) ((mouseY - stationY + this.stationScroll) / PRESET_ROW_H);
            if (index >= 0 && index < this.coveredStations.size()) {
                String station = this.coveredStations.get(index);
                if (!this.chosenStations.add(station))
                    this.chosenStations.remove(station);
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.broadcastDialogOpen) {
            int listX = this.bcDlgX + 12;
            int listY = this.bcDlgY + 52;
            int listW = this.bcDlgW / 2 - 16;
            int listH = this.bcDlgH - 104;
            int step = scrollY > 0 ? -1 : 1;
            if (inside(mouseX, mouseY, listX, listY, listW, listH)) {
                int visible = Math.max(1, listH / PRESET_ROW_H);
                int max = Math.max(0, this.presets.size() - visible);
                this.presetScroll = clamp(this.presetScroll + step, 0, max);
                return true;
            }
            if (inside(mouseX, mouseY, this.bcDlgX + this.bcDlgW / 2 + 8, listY,
                    this.bcDlgW / 2 - 20, listH)) {
                int visible = Math.max(1, listH / PRESET_ROW_H);
                int max = Math.max(0, this.coveredStations.size() - visible);
                this.stationScroll = clamp(this.stationScroll + step, 0, max);
                return true;
            }
            return true;
        }
        if (this.bindDialogOpen)
            return true;
        if (mouseX >= this.tableX && mouseX <= this.tableX + this.tableW) {
            int step = scrollY > 0 ? -3 : 3;
            this.scroll = clamp(this.scroll + step * ROW_H, 0, maxScroll());
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (this.bindDialogOpen
                && (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER
                    || keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER)) {
            submitBind();
            return true;
        }
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            if (this.bindDialogOpen) {
                closeBindDialog();
                return true;
            }
            if (this.broadcastDialogOpen) {
                closeBroadcastDialog();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    @Override
    public void renderBackground(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        // 不使用原版背景模糊，只做一层暗化由 render 负责
    }

    @Override
    public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        gui.fill(0, 0, this.width, this.height, 0x66000000);
        drawWindow(gui);
        drawTitleBar(gui);
        drawToolbar(gui);
        drawTable(gui, mouseX, mouseY);
        drawStatusBar(gui);
        if (this.bindDialogOpen)
            drawBindDialog(gui);
        else if (this.broadcastDialogOpen)
            drawBroadcastDialog(gui, mouseX, mouseY);
        super.render(gui, mouseX, mouseY, partialTick);
    }

    private void drawWindow(GuiGraphics gui) {
        gui.fill(this.winX, this.winY, this.winX + this.winW, this.winY + this.winH, WIN_BG);
        gui.fill(this.winX, this.winY, this.winX + this.winW, this.winY + 1, WIN_EDGE_LIGHT);
        gui.fill(this.winX, this.winY, this.winX + 1, this.winY + this.winH, WIN_EDGE_LIGHT);
        gui.fill(this.winX, this.winY + this.winH - 1, this.winX + this.winW, this.winY + this.winH, WIN_EDGE_DARK);
        gui.fill(this.winX + this.winW - 1, this.winY, this.winX + this.winW, this.winY + this.winH, WIN_EDGE_DARK);
        gui.fill(this.winX + 1, this.winY + 1, this.winX + this.winW - 1, this.winY + 2, WIN_BORDER);
        gui.fill(this.winX + 1, this.winY + this.winH - 2, this.winX + this.winW - 1, this.winY + this.winH - 1, WIN_BORDER);
        gui.fill(this.winX + 1, this.winY + 1, this.winX + 2, this.winY + this.winH - 1, WIN_BORDER);
        gui.fill(this.winX + this.winW - 2, this.winY + 1, this.winX + this.winW - 1, this.winY + this.winH - 1, WIN_BORDER);
    }

    private void drawTitleBar(GuiGraphics gui) {
        int top = this.winY + 2;
        int bottom = this.winY + TITLE_H;
        gui.fill(this.winX + 2, top, this.winX + this.winW - 2, bottom, TITLE_BG);
        gui.fill(this.winX + 2, top, this.winX + this.winW - 2, top + 6, TITLE_BG2);

        // 红色圆角图标
        int iconX = this.winX + 8;
        int iconY = top + 6;
        gui.fill(iconX + 1, iconY, iconX + 9, iconY + 10, 0xFFC24B4B);
        gui.fill(iconX, iconY + 1, iconX + 10, iconY + 9, 0xFFC24B4B);
        gui.fill(iconX + 3, iconY + 2, iconX + 7, iconY + 8, 0xFFE9C7C7);

        String site = this.chineseName.isEmpty()
            ? (this.stationId.isEmpty() ? "未绑定站点" : this.stationId)
            : this.chineseName;
        String title = "全自动铁路客运广播系统 - " + site + " - 自动播放模式";
        gui.drawString(this.font, fit(title, this.winW - 190), iconX + 14, top + 7, TEXT, false);

        // 右上角时钟
        String clock = LocalDateTime.now().format(CLOCK);
        int clockW = 138;
        int clockX = this.winX + this.winW - clockW - 30;
        gui.fill(clockX, top + 3, clockX + clockW, top + 19, CLOCK_BG);
        gui.drawCenteredString(this.font, clock, clockX + clockW / 2, top + 7, 0xFF6FE07A);

        // 关闭按钮
        int closeX = this.winX + this.winW - 18;
        int closeY = top + 7;
        for (int i = 0; i < 7; i++) {
            gui.fill(closeX + i, closeY + i, closeX + i + 1, closeY + i + 1, 0xFF3A3A3A);
            gui.fill(closeX + 6 - i, closeY + i, closeX + 7 - i, closeY + i + 1, 0xFF3A3A3A);
        }
    }

    private void drawToolbar(GuiGraphics gui) {
        int top = this.winY + TITLE_H;
        int bottom = top + TOOLBAR_H;
        gui.fill(this.winX + 2, top, this.winX + this.winW - 2, bottom, TOOLBAR_BG);
        gui.fill(this.winX + 2, bottom - 1, this.winX + this.winW - 2, bottom, WIN_BORDER);
        gui.fill(this.winX + 2, top, this.winX + this.winW - 2, top + 1, WIN_EDGE_DARK);

        int infoX = this.winX + 8 + (BTN_W + 6) * 4 + 14;
        int infoW = this.winX + this.winW - 12 - infoX;
        if (this.selectedRow >= 0 && this.selectedRow < this.rows.size()) {
            BroadcastHostTrainStatusPacket.TrainRow row = this.rows.get(this.selectedRow);
            String line1 = "选中车次: " + value(row.name(), "—") + "   " + value(row.state(), "");
            String line2 = value(row.fromStation(), "—") + " → " + value(row.toStation(), "—")
                + "   站台 " + value(row.platform(), "—")
                + "   到点 " + value(row.arrivalClock(), "—");
            gui.drawString(this.font, fit(line1, infoW), infoX, top + 14, TEXT_BLUE, false);
            gui.drawString(this.font, fit(line2, infoW), infoX, top + 30, TEXT_DIM, false);
        } else {
            String lastLog = this.broadcastLog.isEmpty() ? "暂无播报记录" : this.broadcastLog.get(0);
            gui.drawString(this.font, fit("最近播报: " + lastLog, infoW), infoX, top + 14, TEXT_DIM, false);
            gui.drawString(this.font, "滚轮浏览列表 · 单击行查看车次详情", infoX, top + 30, TEXT_DIM, false);
        }
    }

    private void drawTable(GuiGraphics gui, int mouseX, int mouseY) {
        // 表头
        gui.fill(this.tableX, this.headerY, this.tableX + this.tableW, this.headerY + HEADER_H, TABLE_HEADER_BOTTOM);
        gui.fill(this.tableX, this.headerY, this.tableX + this.tableW, this.headerY + 7, TABLE_HEADER_TOP);
        gui.fill(this.tableX, this.headerY + HEADER_H - 1, this.tableX + this.tableW,
            this.headerY + HEADER_H, WIN_BORDER);

        int x = this.tableX;
        for (int i = 0; i < COLS.length; i++) {
            gui.drawString(this.font, COLS[i], x + 5, this.headerY + 5, TEXT, false);
            x += this.colWidths[i];
            gui.fill(x - 1, this.headerY, x, this.headerY + HEADER_H, GRID);
        }

        // 表体
        gui.fill(this.tableX, this.bodyTop, this.tableX + this.tableW, this.bodyBottom, ROW_A);
        gui.enableScissor(this.tableX, this.bodyTop, this.tableX + this.tableW, this.bodyBottom);

        if (this.rows.isEmpty()) {
            String empty = this.stationId.isEmpty()
                ? "尚未绑定站点编号，请点击工具栏「站点配置」"
                : "暂无本站相关列车（CRN 列车数据尚未就绪）";
            gui.drawCenteredString(this.font, empty, this.tableX + this.tableW / 2,
                this.bodyTop + 14, TEXT_DIM);
        } else {
            int hovered = hoveredRow(mouseX, mouseY);
            for (int i = 0; i < this.rows.size(); i++) {
                int rowY = this.bodyTop + i * ROW_H - this.scroll;
                if (rowY + ROW_H <= this.bodyTop || rowY >= this.bodyBottom)
                    continue;
                boolean selected = i == this.selectedRow;
                int bg = selected ? ROW_SELECT : (i == hovered ? ROW_HOVER : (i % 2 == 0 ? ROW_A : ROW_B));
                gui.fill(this.tableX, rowY, this.tableX + this.tableW, rowY + ROW_H, bg);
                gui.fill(this.tableX, rowY + ROW_H - 1, this.tableX + this.tableW, rowY + ROW_H, GRID);
                drawRow(gui, this.rows.get(i), rowY, i % 2 == 1);
            }
        }
        gui.disableScissor();

        // 外框
        gui.fill(this.tableX, this.headerY, this.tableX + 1, this.bodyBottom, WIN_BORDER);
        gui.fill(this.tableX + this.tableW - 1, this.headerY, this.tableX + this.tableW,
            this.bodyBottom, WIN_BORDER);
        gui.fill(this.tableX, this.bodyBottom - 1, this.tableX + this.tableW, this.bodyBottom, WIN_BORDER);
        gui.fill(this.tableX, this.bodyTop, this.tableX + this.tableW, this.bodyTop + 1, GRID);

        drawScrollbar(gui);
    }

    private void drawRow(GuiGraphics gui, BroadcastHostTrainStatusPacket.TrainRow row, int rowY, boolean alt) {
        boolean anomaly = row.anomaly();
        String[] values = {
            value(row.name(), "—"),
            value(row.category(), "—"),
            value(row.line(), "—"),
            value(row.fromStation(), "—"),
            value(row.toStation(), "—"),
            value(row.terminal(), "—"),
            value(row.arrivalClock(), "—"),
            value(row.departureClock(), "—"),
            value(row.platform(), "—"),
            value(row.state(), "—"),
            row.delaySeconds() > 0 ? "+" + row.delaySeconds() + " 分" : "正点",
            value(row.changeNote(), "—")
        };

        int x = this.tableX;
        for (int i = 0; i < values.length; i++) {
            int width = this.colWidths[i];
            int color = TEXT;
            if (i == 6 || i == 7)
                color = TEXT_BLUE;
            else if (i == 9 && anomaly)
                color = TEXT_RED;
            else if (i == 10 && row.delaySeconds() > 0)
                color = TEXT_RED;
            else if (i == 11 && !row.changeNote().isEmpty())
                color = TEXT_RED;
            else if (i == 1 || i == 2)
                color = TEXT_DIM;
            gui.drawString(this.font, fit(values[i], width - 8), x + 5, rowY + (ROW_H - 8) / 2, color, false);
            x += width;
            gui.fill(x - 1, rowY, x, rowY + ROW_H, GRID);
        }
    }

    private void drawScrollbar(GuiGraphics gui) {
        int content = this.rows.size() * ROW_H;
        int visible = this.bodyBottom - this.bodyTop;
        if (content <= visible)
            return;
        int barX = this.tableX + this.tableW - 6;
        int trackH = visible - 4;
        int thumbH = Math.max(18, (int) ((long) trackH * visible / content));
        int max = maxScroll();
        int thumbY = this.bodyTop + 2 + (max <= 0 ? 0 : (trackH - thumbH) * this.scroll / max);
        gui.fill(barX, this.bodyTop + 2, barX + 5, this.bodyBottom - 2, 0xFFE8E8E8);
        gui.fill(barX, thumbY, barX + 5, thumbY + thumbH, 0xFFB4B8BC);
    }

    private void drawStatusBar(GuiGraphics gui) {
        int top = this.winY + this.winH - STATUS_H;
        gui.fill(this.winX + 2, top, this.winX + this.winW - 2, this.winY + this.winH - 2, 0xFFEDEDED);
        gui.fill(this.winX + 2, top, this.winX + this.winW - 2, top + 1, WIN_EDGE_DARK);

        String state = playing() ? "正在播放" : "空闲";
        String text = "当前状态: " + state
            + "   |   站点: " + (this.stationId.isEmpty() ? "未绑定" : this.stationId)
            + "   |   覆盖站点: " + this.coveredStations.size()
            + "   |   音箱: " + this.speakerCount
            + (this.nowPlaying.isEmpty() ? "" : "   |   播放: " + this.nowPlaying);
        int statusWidth = this.status.isEmpty() ? 0 : this.font.width(this.status) + 12;
        gui.drawString(this.font, fit(text, this.winW - statusWidth - 20), this.winX + 8, top + 7, TEXT, false);
        if (!this.status.isEmpty()) {
            int color = this.status.contains("不能") || this.status.contains("暂无")
                || this.status.contains("未匹配") ? TEXT_RED : TEXT_GREEN;
            gui.drawString(this.font, this.status, this.winX + this.winW - 8 - this.font.width(this.status),
                top + 7, color, false);
        }
    }

    private boolean playing() {
        return !this.nowPlaying.isEmpty() || AnnouncementSequencer.isPlaying();
    }

    private void drawBindDialog(GuiGraphics gui) {
        gui.fill(0, 0, this.width, this.height, 0x55000000);
        drawDialogFrame(gui, this.bindDlgX, this.bindDlgY, BIND_W, BIND_H, "站点绑定");
        gui.drawString(this.font, "站点编号", this.bindDlgX + 16, this.bindDlgY + 36, TEXT, false);
        gui.drawString(this.font, "中文名称", this.bindDlgX + 16, this.bindDlgY + 64, TEXT, false);
        gui.drawString(this.font, "编号需与广播主机一致，扬声器与音量将自动同步主机配置",
            this.bindDlgX + 16, this.bindDlgY + 88, TEXT_DIM, false);
    }

    private void drawBroadcastDialog(GuiGraphics gui, int mouseX, int mouseY) {
        gui.fill(0, 0, this.width, this.height, 0x55000000);
        drawDialogFrame(gui, this.bcDlgX, this.bcDlgY, this.bcDlgW, this.bcDlgH, "手动广播");

        int listX = this.bcDlgX + 12;
        int listY = this.bcDlgY + 52;
        int listW = this.bcDlgW / 2 - 16;
        int listH = this.bcDlgH - 104;

        gui.drawString(this.font, "音频预设 (presets)", listX, this.bcDlgY + 34, TEXT, false);
        gui.fill(listX, listY - 1, listX + listW, listY, GRID);
        gui.fill(listX, listY, listX + listW, listY + listH, 0xFFFFFFFF);
        gui.fill(listX, listY + listH - 1, listX + listW, listY + listH, GRID);

        gui.enableScissor(listX, listY, listX + listW, listY + listH);
        for (int i = 0; i < this.presets.size(); i++) {
            int rowY = listY + i * PRESET_ROW_H - this.presetScroll;
            if (rowY + PRESET_ROW_H <= listY || rowY >= listY + listH)
                continue;
            boolean selected = i == this.selectedPreset;
            boolean hovered = mouseX >= listX && mouseX < listX + listW
                && mouseY >= rowY && mouseY < rowY + PRESET_ROW_H;
            if (selected)
                gui.fill(listX, rowY, listX + listW, rowY + PRESET_ROW_H, ROW_SELECT);
            else if (hovered)
                gui.fill(listX, rowY, listX + listW, rowY + PRESET_ROW_H, ROW_HOVER);
            gui.drawString(this.font, fit((selected ? "▶ " : "   ") + this.presets.get(i) + ".wav", listW - 8),
                listX + 4, rowY + 3, selected ? TEXT_BLUE : TEXT, false);
        }
        gui.disableScissor();

        int stationX = this.bcDlgX + this.bcDlgW / 2 + 8;
        int stationW = this.bcDlgW / 2 - 20;
        gui.drawString(this.font, "播放区域（已选 " + this.chosenStations.size() + "）",
            stationX, this.bcDlgY + 34, TEXT, false);
        gui.fill(stationX, listY - 1, stationX + stationW, listY, GRID);
        gui.fill(stationX, listY, stationX + stationW, listY + listH, 0xFFFFFFFF);
        gui.fill(stationX, listY + listH - 1, stationX + stationW, listY + listH, GRID);

        gui.enableScissor(stationX, listY, stationX + stationW, listY + listH);
        for (int i = 0; i < this.coveredStations.size(); i++) {
            int rowY = listY + i * PRESET_ROW_H - this.stationScroll;
            if (rowY + PRESET_ROW_H <= listY || rowY >= listY + listH)
                continue;
            String station = this.coveredStations.get(i);
            boolean checked = this.chosenStations.contains(station);
            int boxX = stationX + 4;
            int boxY = rowY + 3;
            gui.fill(boxX, boxY, boxX + 9, boxY + 9, 0xFFFFFFFF);
            gui.fill(boxX, boxY, boxX + 9, boxY + 1, BTN_BORDER);
            gui.fill(boxX, boxY + 8, boxX + 9, boxY + 9, BTN_BORDER);
            gui.fill(boxX, boxY, boxX + 1, boxY + 9, BTN_BORDER);
            gui.fill(boxX + 8, boxY, boxX + 9, boxY + 9, BTN_BORDER);
            if (checked) {
                gui.fill(boxX + 2, boxY + 4, boxX + 4, boxY + 6, ACCENT_BLUE);
                gui.fill(boxX + 3, boxY + 5, boxX + 6, boxY + 8, ACCENT_BLUE);
                gui.fill(boxX + 6, boxY + 3, boxX + 8, boxY + 6, ACCENT_BLUE);
            }
            gui.drawString(this.font, fit(station, stationW - 22), boxX + 14, rowY + 3, TEXT, false);
        }
        gui.disableScissor();

        gui.drawString(this.font, this.presets.isEmpty() ? "音频库为空" : "已选音频: " + this.presets.get(
                Math.max(0, Math.min(this.selectedPreset, this.presets.size() - 1))),
            this.bcDlgX + 12, this.bcDlgY + this.bcDlgH - 44, TEXT_DIM, false);
    }

    private void drawDialogFrame(GuiGraphics gui, int x, int y, int w, int h, String title) {
        gui.fill(x, y, x + w, y + h, WIN_BG);
        gui.fill(x, y, x + w, y + 1, WIN_BORDER);
        gui.fill(x, y + h - 1, x + w, y + h, WIN_BORDER);
        gui.fill(x, y, x + 1, y + h, WIN_BORDER);
        gui.fill(x + w - 1, y, x + w, y + h, WIN_BORDER);
        gui.fill(x + 1, y + 1, x + w - 1, y + 18, ACCENT_BLUE);
        gui.drawString(this.font, title, x + 8, y + 6, 0xFFFFFFFF, false);
    }

    private int hoveredRow(double mouseX, double mouseY) {
        if (mouseX < this.tableX || mouseX > this.tableX + this.tableW
                || mouseY < this.bodyTop || mouseY > this.bodyBottom)
            return -1;
        return (int) ((mouseY - this.bodyTop + this.scroll) / ROW_H);
    }

    private int maxScroll() {
        return Math.max(0, this.rows.size() * ROW_H - (this.bodyBottom - this.bodyTop));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean inside(double x, double y, int rx, int ry, int rw, int rh) {
        return x >= rx && x < rx + rw && y >= ry && y < ry + rh;
    }

    private static String value(String text, String fallback) {
        return text == null || text.isBlank() ? fallback : text;
    }

    private String fit(String text, int maxWidth) {
        if (text == null)
            return "";
        if (this.font.width(text) <= maxWidth)
            return text;
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            String next = builder.toString() + text.charAt(i);
            if (this.font.width(next + "..") > maxWidth)
                break;
            builder.append(text.charAt(i));
        }
        return builder + "..";
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------
    // 工具按钮
    // ------------------------------------------------------------------

    private static final class ToolButton extends Button {

        private final int icon;

        private ToolButton(Builder builder, int icon) {
            super(builder);
            this.icon = icon;
        }

        private static Builder toolBuilder(Component message, OnPress onPress) {
            return Button.builder(message, onPress);
        }

        @Override
        protected void renderWidget(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
            int left = getX();
            int top = getY();
            int right = left + this.width;
            int bottom = top + this.height;
            boolean hovered = isHoveredOrFocused();

            gui.fill(left, top, right, bottom, hovered ? BTN_HOVER : BTN_FACE);
            gui.fill(left, top, right, top + 1, WIN_EDGE_LIGHT);
            gui.fill(left, top, left + 1, bottom, WIN_EDGE_LIGHT);
            gui.fill(left, bottom - 1, right, bottom, BTN_SHADOW);
            gui.fill(right - 1, top, right, bottom, BTN_SHADOW);
            gui.fill(left + 1, top + 1, right - 1, top + 2, hovered ? 0xFFCFE6F8 : 0xFFFFFFFF);
            gui.fill(left + 1, bottom - 2, right - 1, bottom - 1, BTN_BORDER);

            if (this.icon == ICON_NONE) {
                String label = getMessage().getString();
                gui.drawCenteredString(Minecraft.getInstance().font, label,
                    left + this.width / 2, top + (this.height - 8) / 2 + 1, TEXT);
            } else {
                drawIcon(gui, this.icon, left + this.width / 2 - 8, top + 4);
                String label = getMessage().getString();
                gui.drawCenteredString(Minecraft.getInstance().font, label,
                    left + this.width / 2, top + 26, TEXT);
            }
        }
    }

    private static void drawIcon(GuiGraphics gui, int icon, int x, int y) {
        switch (icon) {
            case ICON_REFRESH -> {
                int color = 0xFF2D8A4A;
                for (int angle = -70; angle <= 200; angle += 18) {
                    int px = x + 8 + (int) Math.round(5.5 * Math.cos(Math.toRadians(angle)));
                    int py = y + 8 + (int) Math.round(5.5 * Math.sin(Math.toRadians(angle)));
                    gui.fill(px, py, px + 2, py + 2, color);
                }
                gui.fill(x + 12, y + 1, x + 15, y + 3, color);
                gui.fill(x + 11, y + 3, x + 15, y + 5, color);
                gui.fill(x + 10, y + 5, x + 13, y + 7, color);
            }
            case ICON_STOP -> {
                gui.fill(x + 3, y + 3, x + 13, y + 13, 0xFFB03A8E);
                gui.fill(x + 3, y + 3, x + 13, y + 4, 0xFFD45FAF);
                gui.fill(x + 3, y + 12, x + 13, y + 13, 0xFF7E2665);
            }
            case ICON_BROADCAST -> {
                int color = 0xFFD9822B;
                gui.fill(x + 2, y + 6, x + 6, y + 10, color);
                for (int i = 0; i <= 5; i++)
                    gui.fill(x + 6 + i, y + 6 - i, x + 8 + i, y + 10 + i, color);
                gui.fill(x + 4, y + 10, x + 6, y + 13, 0xFF9C5C1C);
                gui.fill(x + 12, y + 4, x + 13, y + 6, 0xFFE7A85C);
                gui.fill(x + 13, y + 7, x + 14, y + 9, 0xFFE7A85C);
                gui.fill(x + 12, y + 10, x + 13, y + 12, 0xFFE7A85C);
            }
            case ICON_CONFIG -> {
                int color = 0xFF4A6E9C;
                gui.fill(x + 4, y + 4, x + 12, y + 12, color);
                gui.fill(x + 6, y + 1, x + 10, y + 3, color);
                gui.fill(x + 6, y + 13, x + 10, y + 15, color);
                gui.fill(x + 1, y + 6, x + 3, y + 10, color);
                gui.fill(x + 13, y + 6, x + 15, y + 10, color);
                gui.fill(x + 7, y + 7, x + 9, y + 9, BTN_FACE);
            }
            default -> {
                // 无图标
            }
        }
    }
}

