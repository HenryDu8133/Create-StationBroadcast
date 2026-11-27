package com.trainbroadcast.client;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.trainbroadcast.StationDirectory;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.network.AnnouncementFinishedPacket;
import com.trainbroadcast.network.BroadcastConsoleAnnouncePacket;
import com.trainbroadcast.network.BroadcastConsoleAutoPlayPacket;
import com.trainbroadcast.network.BroadcastConsoleAutoPlayTestPacket;
import com.trainbroadcast.network.BroadcastConsoleBindPacket;
import com.trainbroadcast.network.BroadcastConsoleOpenPacket.AutoPlayEntry;
import com.trainbroadcast.network.BroadcastConsoleDelayPacket;
import com.trainbroadcast.network.BroadcastConsoleOpenPacket;
import com.trainbroadcast.network.BroadcastConsoleTtsPacket;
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
    private static final int ICON_DELAY = 5;
    private static final int ICON_LOG = 6;
    private static final int ICON_AUTOPLAY = 7;

    private static final String[] COLS = {"车次", "线路", "发站", "到站", "终到站",
        "到点", "开点", "站台", "状态", "晚点", "变更情况"};
    private static final float[] WEIGHTS = {0.10F, 0.11F, 0.12F, 0.12F, 0.12F,
        0.07F, 0.07F, 0.06F, 0.08F, 0.07F, 0.08F};

    private static final int TITLE_H = 22;
    private static final int TOOLBAR_H = 56;
    private static final int STATUS_H = 22;
    /** 表格下方「广播日志」面板总高度（含标题行）。 */
    private static final int LOG_H = 66;
    private static final int HEADER_H = 18;
    private static final int ROW_H = 20;
    private static final int BTN_W = 56;
    private static final int BTN_H = 46;
    private static final int PRESET_ROW_H = 14;
    private static final int CONTEXT_W = 176;
    private static final int CONTEXT_H = 88;
    private static final int DELAY_ROW_H = 16;
    private static final int AP_ROW_H = 14;
    private static final int AP_ENTRY_ROW_H = 16;
    private static final int AP_DEFAULT_INTERVAL = 15;
    private static final int AP_MIN_INTERVAL = 5;
    private static final int AP_MAX_INTERVAL = 600;

    private final BlockPos consolePos;

    private String stationId = "";
    private String chineseName = "";
    private List<String> coveredStations = List.of();
    /** 手动广播 / 文本播报可选的播放区域：覆盖站点 + 大厅。 */
    private List<String> playRegions = List.of();
    private List<String> lines = List.of();
    private List<String> presets = List.of();
    private List<String> beepTokens = List.of();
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
    private boolean delayDialogOpen;
    private int presetScroll;
    private int stationScroll;
    private int beepScroll;
    private int selectedPreset = -1;
    private int selectedBeep = -1;
    /** 手动广播优先级：0 普通 / 1 重要 / 2 优先 / 3 紧急，高优先级可打断低优先级。 */
    private int manualPriority;
    private static final String[] PRIORITY_LABELS = {"普通", "重要", "优先", "紧急"};
    private final Set<String> chosenStations = new LinkedHashSet<>();

    private boolean contextMenuOpen;
    private int contextRow = -1;
    private int contextX;
    private int contextY;
    private boolean detailOpen;
    private int detailRow = -1;

    private int winX;
    private int winY;
    private int winW;
    private int winH;
    private int tableX;
    private int tableW;
    private int headerY;
    private int bodyTop;
    private int bodyBottom;
    private int logX;
    private int logY;
    private int logW;
    private int logH;
    private final int[] colWidths = new int[COLS.length];

    private int bindDlgX;
    private int bindDlgY;
    private static final int BIND_W = 300;
    private static final int BIND_H = 150;

    private int bcDlgX;
    private int bcDlgY;
    private int bcDlgW;
    private int bcDlgH;

    private int delayDlgX;
    private int delayDlgY;
    private int detailDlgX;
    private int detailDlgY;
    private static final int DETAIL_W = 430;
    private static final int DETAIL_H = 250;

    private Button refreshBtn;
    private Button stopBtn;
    private Button manualBtn;
    private Button delayBtn;
    private Button configBtn;
    private Button logPageBtn;
    /** 工具栏按钮宽度：窄窗口时自动收缩，避免第 6 个按钮超出窗口。 */
    private int toolBtnW = BTN_W;

    /** 日志独立页：打开后整块主区域显示可滚动的广播日志。 */
    private boolean logPageOpen;
    private int logPageScroll;
    private int logPageMaxScroll;

    /** 自动播放独立页：编辑本站点的空闲播放列表。 */
    private boolean autoPlayPageOpen;
    private boolean apEnabled;
    private int apIntervalSeconds = AP_DEFAULT_INTERVAL;
    private List<AutoPlayEntry> apEntries = new ArrayList<>();
    private int apSelectedEntry = -1;
    private int apSelectedPreset = -1;
    private int apPresetScroll;
    private int apEntryScroll;
    private int apRegionScroll;
    private int apBeepScroll;
    private EditBox apIntervalBox;
    private Button apPageBtn;
    private Button apToggleBtn;
    private Button apAddBtn;
    private Button apDeleteBtn;
    private Button apUpBtn;
    private Button apDownBtn;
    private Button apClearBtn;
    private Button apTestBtn;
    private Button apSaveBtn;

    /** 文本转语音弹窗（日文 / 中文两个输入框）。 */
    private boolean ttsDialogOpen;
    private int ttsDlgX;
    private int ttsDlgY;
    private static final int TTS_W = 420;
    private static final int TTS_H = 260;
    private static final int TTS_ROW_H = 16;
    private EditBox ttsJaBox;
    private EditBox ttsZhBox;
    private Button ttsSendBtn;
    private Button ttsCancelBtn;
    /** 文本播报选择的播放区域。 */
    private final Set<String> ttsRegions = new LinkedHashSet<>();
    private int ttsStationScroll;

    private EditBox bindStationBox;
    private EditBox bindNameBox;
    private Button bindOkBtn;
    private Button bindCancelBtn;

    private Button bcStartBtn;
    private Button bcCancelBtn;
    private Button bcAllBtn;
    private Button bcNoneBtn;
    private Button bcTtsBtn;

    private EditBox delayMinutesBox;
    private Button delayStartBtn;
    private Button delayCancelBtn;
    private Button detailCloseBtn;
    /** 车次选择：0 = 不指定，i+1 = rows.get(i)。 */
    private int delayTrainSel;
    private int delayLineSel;
    private int delayPlatformSel;
    private String delayReason = "default_delay";
    private int delayTrainScroll;
    private int delayLineScroll;
    private List<String> delayReasons = List.of();
    private List<String> platforms = List.of();

    private static final int DELAY_W = 560;
    private static final int DELAY_H = 300;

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
        List<String> regions = new ArrayList<>(this.coveredStations);
        if (!regions.isEmpty() && !regions.contains(StationDirectory.HALL_REGION))
            regions.add(StationDirectory.HALL_REGION);
        this.playRegions = List.copyOf(regions);
        this.lines = packet.lines();
        this.presets = packet.presets();
        this.beepTokens = packet.beepTokens();
        this.delayReasons = packet.delayReasons();
        this.platforms = packet.platforms();
        this.speakerCount = packet.speakerCount();
        if (this.apSelectedPreset >= this.presets.size())
            this.apSelectedPreset = -1;
        this.apEnabled = packet.autoPlayEnabled();
        this.apIntervalSeconds = Math.max(AP_MIN_INTERVAL,
            Math.min(AP_MAX_INTERVAL, packet.autoPlayIntervalSeconds() <= 0
                ? AP_DEFAULT_INTERVAL : packet.autoPlayIntervalSeconds()));
        this.apEntries = new ArrayList<>(packet.autoPlayEntries());
        if (this.apSelectedEntry >= this.apEntries.size())
            this.apSelectedEntry = -1;
        if (this.apSelectedEntry < 0 && !this.apEntries.isEmpty())
            this.apSelectedEntry = 0;
        if (this.apIntervalBox != null && !this.apIntervalBox.isFocused())
            this.apIntervalBox.setValue(String.valueOf(this.apIntervalSeconds));
        if (this.delayReasons.isEmpty())
            this.delayReason = "";
        else if (!this.delayReasons.contains(this.delayReason))
            this.delayReason = this.delayReasons.get(0);
        if (!this.platforms.contains(String.valueOf(this.delayPlatformSel)))
            this.delayPlatformSel = 0;
        if (this.selectedBeep >= this.beepTokens.size())
            this.selectedBeep = -1;
        this.chosenStations.retainAll(this.playRegions);
        if (this.chosenStations.isEmpty())
            this.chosenStations.addAll(this.coveredStations);
        this.ttsRegions.retainAll(this.playRegions);
        if (this.ttsRegions.isEmpty())
            this.ttsRegions.addAll(this.coveredStations);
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
        // 日志页要传 200 条，降低轮询频率；车次列表保持 0.5 秒刷新
        int interval = this.logPageOpen ? 40 : 10;
        if (++this.pollTicks % interval == 0)
            PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(
                this.consolePos, this.logPageOpen));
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
        // 窗口矮时自动压缩日志面板，保证表格和日志都留在窗口内
        int logSpace = Math.max(44, Math.min(LOG_H,
            (this.winH - TITLE_H - TOOLBAR_H - HEADER_H - STATUS_H) / 4));
        this.bodyBottom = this.winY + this.winH - STATUS_H - logSpace - 4;
        this.logX = this.tableX;
        this.logW = this.tableW;
        this.logY = this.bodyBottom + 4;
        this.logH = logSpace - 6;

        int total = 0;
        for (int i = 0; i < COLS.length; i++) {
            this.colWidths[i] = i == COLS.length - 1
                ? this.tableW - total
                : Math.round(this.tableW * WEIGHTS[i]);
            total += this.colWidths[i];
        }

        int buttonY = this.winY + TITLE_H + 5;
        int buttonX = this.winX + 8;
        this.toolBtnW = Math.min(BTN_W, Math.max(40, (this.winW - 28 - 6 * 6) / 7));
        int toolBtnW = this.toolBtnW;
        this.refreshBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("刷新列表"),
                b -> refreshList()).bounds(buttonX, buttonY, toolBtnW, BTN_H)
            .build(b -> new ToolButton(b, ICON_REFRESH)));
        this.stopBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("停止播放"),
                b -> stopPlayback()).bounds(buttonX + toolBtnW + 6, buttonY, toolBtnW, BTN_H)
            .build(b -> new ToolButton(b, ICON_STOP)));
        this.manualBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("手动广播"),
                b -> openBroadcastDialog()).bounds(buttonX + (toolBtnW + 6) * 2, buttonY, toolBtnW, BTN_H)
            .build(b -> new ToolButton(b, ICON_BROADCAST)));
        this.delayBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("晚点广播"),
                b -> openDelayDialog()).bounds(buttonX + (toolBtnW + 6) * 3, buttonY, toolBtnW, BTN_H)
            .build(b -> new ToolButton(b, ICON_DELAY)));
        this.configBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("站点配置"),
                b -> openBindDialog()).bounds(buttonX + (toolBtnW + 6) * 4, buttonY, toolBtnW, BTN_H)
            .build(b -> new ToolButton(b, ICON_CONFIG)));
        this.logPageBtn = this.addRenderableWidget(ToolButton.toolBuilder(
                Component.literal(this.logPageOpen ? "车次列表" : "广播日志"),
                b -> toggleLogPage()).bounds(buttonX + (toolBtnW + 6) * 5, buttonY, toolBtnW, BTN_H)
            .build(b -> new ToolButton(b, ICON_LOG)));
        this.apPageBtn = this.addRenderableWidget(ToolButton.toolBuilder(
                Component.literal(this.autoPlayPageOpen ? "车次列表" : "自动播放"),
                b -> toggleAutoPlayPage()).bounds(buttonX + (toolBtnW + 6) * 6, buttonY, toolBtnW, BTN_H)
            .build(b -> new ToolButton(b, ICON_AUTOPLAY)));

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
        this.bcDlgH = Math.min(380, this.height - 60);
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
        this.bcTtsBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("文本播报"),
                b -> openTtsDialog()).bounds(this.bcDlgX + 12, footerY, 84, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));

        this.delayDlgX = (this.width - DELAY_W) / 2;
        this.delayDlgY = (this.height - DELAY_H) / 2;
        this.delayMinutesBox = new EditBox(this.font, this.delayDlgX + 368, this.delayDlgY + 204, 100, 18,
            Component.literal("晚点时间"));
        this.delayMinutesBox.setMaxLength(3);
        this.delayMinutesBox.setValue("5");
        this.addRenderableWidget(this.delayMinutesBox);
        this.delayStartBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("开始广播"),
                b -> submitDelayBroadcast()).bounds(this.delayDlgX + DELAY_W - 244, this.delayDlgY + DELAY_H - 30, 90, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.delayCancelBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("取消"),
                b -> closeDelayDialog()).bounds(this.delayDlgX + DELAY_W - 146, this.delayDlgY + DELAY_H - 30, 66, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));

        this.detailDlgX = (this.width - DETAIL_W) / 2;
        this.detailDlgY = (this.height - DETAIL_H) / 2;
        this.detailCloseBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("关闭"),
                b -> closeDetail()).bounds(this.detailDlgX + DETAIL_W - 84, this.detailDlgY + DETAIL_H - 30, 66, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));

        this.ttsDlgX = (this.width - TTS_W) / 2;
        this.ttsDlgY = (this.height - TTS_H) / 2;
        this.ttsJaBox = new EditBox(this.font, this.ttsDlgX + 56, this.ttsDlgY + 40, TTS_W - 76, 18,
            Component.literal("日文文本"));
        this.ttsJaBox.setMaxLength(500);
        this.addRenderableWidget(this.ttsJaBox);
        this.ttsZhBox = new EditBox(this.font, this.ttsDlgX + 56, this.ttsDlgY + 70, TTS_W - 76, 18,
            Component.literal("中文文本"));
        this.ttsZhBox.setMaxLength(500);
        this.addRenderableWidget(this.ttsZhBox);
        this.ttsSendBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("合成并播放"),
                b -> submitTtsBroadcast()).bounds(this.ttsDlgX + TTS_W - 200, this.ttsDlgY + TTS_H - 30, 116, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.ttsCancelBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("取消"),
                b -> closeTtsDialog()).bounds(this.ttsDlgX + TTS_W - 78, this.ttsDlgY + TTS_H - 30, 66, 20)
            .build(b -> new ToolButton(b, ICON_NONE)));

        initAutoPlayWidgets();

        refreshWidgets();

        // 打开后立即拉取一次列车数据，避免等待首个 tick 间隔
        PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(this.consolePos, false));
    }

    private void refreshWidgets() {
        boolean main = !this.bindDialogOpen && !this.broadcastDialogOpen
            && !this.delayDialogOpen && !this.detailOpen && !this.ttsDialogOpen;
        setVisible(this.refreshBtn, main);
        setVisible(this.stopBtn, main);
        setVisible(this.manualBtn, main);
        setVisible(this.delayBtn, main);
        setVisible(this.configBtn, main);
        setVisible(this.logPageBtn, main);
        setVisible(this.apPageBtn, main);

        boolean ap = main && this.autoPlayPageOpen;
        setVisible(this.apToggleBtn, ap);
        setVisible(this.apAddBtn, ap);
        setVisible(this.apDeleteBtn, ap);
        setVisible(this.apUpBtn, ap);
        setVisible(this.apDownBtn, ap);
        setVisible(this.apClearBtn, ap);
        setVisible(this.apTestBtn, ap);
        setVisible(this.apSaveBtn, ap);
        setVisible(this.apIntervalBox, ap);
        if (this.apToggleBtn != null)
            this.apToggleBtn.setMessage(Component.literal(this.apEnabled ? "自动播放: 开" : "自动播放: 关"));
        if (this.apPageBtn != null)
            this.apPageBtn.setMessage(Component.literal(this.autoPlayPageOpen ? "车次列表" : "自动播放"));

        setVisible(this.bindStationBox, this.bindDialogOpen);
        setVisible(this.bindNameBox, this.bindDialogOpen);
        setVisible(this.bindOkBtn, this.bindDialogOpen);
        setVisible(this.bindCancelBtn, this.bindDialogOpen);

        setVisible(this.bcStartBtn, this.broadcastDialogOpen);
        setVisible(this.bcCancelBtn, this.broadcastDialogOpen);
        setVisible(this.bcAllBtn, this.broadcastDialogOpen);
        setVisible(this.bcNoneBtn, this.broadcastDialogOpen);
        setVisible(this.bcTtsBtn, this.broadcastDialogOpen);

        setVisible(this.delayMinutesBox, this.delayDialogOpen);
        setVisible(this.delayStartBtn, this.delayDialogOpen);
        setVisible(this.delayCancelBtn, this.delayDialogOpen);

        setVisible(this.detailCloseBtn, this.detailOpen);

        setVisible(this.ttsJaBox, this.ttsDialogOpen);
        setVisible(this.ttsZhBox, this.ttsDialogOpen);
        setVisible(this.ttsSendBtn, this.ttsDialogOpen);
        setVisible(this.ttsCancelBtn, this.ttsDialogOpen);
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
        PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(this.consolePos, false));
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
        closeContextMenu();
        this.detailOpen = false;
        this.delayDialogOpen = false;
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
        closeContextMenu();
        this.detailOpen = false;
        this.delayDialogOpen = false;
        this.bindDialogOpen = false;
        this.broadcastDialogOpen = true;
        this.presetScroll = 0;
        this.stationScroll = 0;
        this.beepScroll = 0;
        if (this.selectedPreset < 0 || this.selectedPreset >= this.presets.size())
            this.selectedPreset = 0;
        if (this.selectedBeep < -1 || this.selectedBeep >= this.beepTokens.size())
            this.selectedBeep = defaultBeepIndex();
        if (this.chosenStations.isEmpty())
            this.chosenStations.addAll(this.coveredStations);
        refreshWidgets();
    }

    private void closeBroadcastDialog() {
        this.broadcastDialogOpen = false;
        refreshWidgets();
    }

    /** 提示音默认选 fc1；音频库里没有 fc1 时退回“不设置”。 */
    private int defaultBeepIndex() {
        for (int i = 0; i < this.beepTokens.size(); i++) {
            if ("fc1".equalsIgnoreCase(this.beepTokens.get(i).trim()))
                return i;
        }
        return -1;
    }

    /** 在「车次列表」和「广播日志」两页之间切换。 */
    private void toggleLogPage() {
        this.logPageOpen = !this.logPageOpen;
        this.logPageScroll = 0;
        if (this.logPageOpen)
            this.autoPlayPageOpen = false;
        if (this.logPageBtn != null) {
            this.logPageBtn.setMessage(Component.literal(this.logPageOpen ? "车次列表" : "广播日志"));
        }
        refreshWidgets();
        // 打开日志页时立刻拉取完整 200 条
        PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(
            this.consolePos, this.logPageOpen));
    }

    /** 在「车次列表」和「自动播放」两页之间切换。 */
    private void toggleAutoPlayPage() {
        this.autoPlayPageOpen = !this.autoPlayPageOpen;
        if (this.autoPlayPageOpen) {
            this.logPageOpen = false;
            this.logPageScroll = 0;
            if (this.logPageBtn != null)
                this.logPageBtn.setMessage(Component.literal("广播日志"));
            this.setFocused(null);
            this.apSelectedPreset = this.presets.isEmpty() ? -1
                : Math.max(0, Math.min(this.apSelectedPreset < 0 ? 0 : this.apSelectedPreset,
                    this.presets.size() - 1));
            if (this.apSelectedEntry >= this.apEntries.size())
                this.apSelectedEntry = -1;
            if (this.apSelectedEntry < 0 && !this.apEntries.isEmpty())
                this.apSelectedEntry = 0;
            if (this.apIntervalBox != null)
                this.apIntervalBox.setValue(String.valueOf(this.apIntervalSeconds));
            this.apPresetScroll = clamp(this.apPresetScroll, 0, apPresetMaxScroll());
            this.apEntryScroll = clamp(this.apEntryScroll, 0, apEntryMaxScroll());
        }
        refreshWidgets();
    }

    private void openTtsDialog() {
        closeContextMenu();
        this.detailOpen = false;
        this.delayDialogOpen = false;
        this.bindDialogOpen = false;
        this.broadcastDialogOpen = false;
        this.ttsDialogOpen = true;
        if (this.ttsJaBox != null)
            this.ttsJaBox.setValue("");
        if (this.ttsZhBox != null)
            this.ttsZhBox.setValue("");
        this.ttsStationScroll = 0;
        this.ttsRegions.retainAll(this.playRegions);
        if (this.ttsRegions.isEmpty())
            this.ttsRegions.addAll(this.coveredStations);
        if (this.ttsJaBox != null)
            this.setFocused(this.ttsJaBox);
        refreshWidgets();
    }

    private void closeTtsDialog() {
        this.ttsDialogOpen = false;
        this.setFocused(null);
        refreshWidgets();
    }

    /** 把日文 / 中文文本发给服务端合成语音，服务端生成后自动按「日文 → 中文」播放。 */
    private void submitTtsBroadcast() {
        String ja = this.ttsJaBox == null ? "" : this.ttsJaBox.getValue().trim();
        String zh = this.ttsZhBox == null ? "" : this.ttsZhBox.getValue().trim();
        if (ja.isEmpty() && zh.isEmpty()) {
            this.status = "请先输入日文或中文文本";
            return;
        }
        if (this.ttsRegions.isEmpty()) {
            this.status = "请至少选择一个播放区域";
            return;
        }
        PacketDistributor.sendToServer(new BroadcastConsoleTtsPacket(
            this.consolePos, ja, zh, List.copyOf(this.ttsRegions)));
        this.ttsDialogOpen = false;
        this.setFocused(null);
        this.status = "已发送文本，正在合成语音…";
        refreshWidgets();
    }

    private void selectAllStations() {
        this.chosenStations.clear();
        this.chosenStations.addAll(this.playRegions);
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
        String prompt = this.selectedBeep >= 0 && this.selectedBeep < this.beepTokens.size()
            ? this.beepTokens.get(this.selectedBeep) : "";
        PacketDistributor.sendToServer(new BroadcastHostPlayPacket(
            this.consolePos, List.copyOf(this.chosenStations), token, prompt, this.manualPriority, List.of()));
        this.broadcastDialogOpen = false;
        this.status = "已请求广播: " + token;
        refreshWidgets();
    }

    /** 右键车次 → 晚点广播：先选中该车次，弹窗会带出它的线路与站台。 */
    private void openDelayForRow(int row) {
        if (row < 0 || row >= this.rows.size())
            return;
        this.selectedRow = row;
        openDelayDialog();
    }

    private void openDelayDialog() {
        if (this.coveredStations.isEmpty()) {
            this.status = "未匹配到站点，请先检查站点编号";
            return;
        }
        closeContextMenu();
        this.detailOpen = false;
        this.broadcastDialogOpen = false;
        this.bindDialogOpen = false;
        this.delayDialogOpen = true;
        this.delayTrainSel = 0;
        this.delayLineSel = 0;
        this.delayPlatformSel = 0;
        this.delayReason = this.delayReasons.isEmpty() ? "" : this.delayReasons.get(0);
        this.delayTrainScroll = 0;
        this.delayLineScroll = 0;
        if (this.delayMinutesBox != null)
            this.delayMinutesBox.setValue("5");
        if (this.selectedRow >= 0 && this.selectedRow < this.rows.size()) {
            BroadcastHostTrainStatusPacket.TrainRow row = this.rows.get(this.selectedRow);
            this.delayTrainSel = this.selectedRow + 1;
            int visible = Math.max(1, delayTrainListH() / DELAY_ROW_H);
            this.delayTrainScroll = clamp(this.delayTrainSel - visible / 2, 0, delayTrainMaxScroll());
            int lineIndex = this.lines.indexOf(row.line());
            if (lineIndex >= 0)
                this.delayLineSel = lineIndex + 1;
            if (this.platforms.contains(row.platform()))
                this.delayPlatformSel = Integer.parseInt(row.platform());
        }
        // 选定车次时自动带出该车次的晚点类型与分钟数
        applyDelayRowDefaults(this.delayTrainSel);
        refreshWidgets();
    }

    /** 根据选中的车次自动识别晚点原因与晚点时间；选“不指定”时恢复默认值。 */
    private void applyDelayRowDefaults(int trainIndex) {
        if (trainIndex < 1 || trainIndex > this.rows.size()) {
            this.delayReason = this.delayReasons.isEmpty() ? "" : this.delayReasons.get(0);
            if (this.delayMinutesBox != null)
                this.delayMinutesBox.setValue("5");
            return;
        }
        BroadcastHostTrainStatusPacket.TrainRow row = this.rows.get(trainIndex - 1);
        if (this.delayReasons.isEmpty()) {
            this.delayReason = "";
        } else {
            String reason = delayReasonToken(row.delayReason());
            this.delayReason = this.delayReasons.contains(reason) ? reason : this.delayReasons.get(0);
        }
        if (this.delayMinutesBox != null)
            this.delayMinutesBox.setValue(String.valueOf(
                row.delaySeconds() > 0 ? Math.min(99, row.delaySeconds()) : 5));
    }

    /** CRN 晚点原因翻译键 → 晚点广播的音频原因 token。 */
    private static String delayReasonToken(String key) {
        if (key == null || key.isBlank())
            return "default_delay";
        return switch (key) {
            case "gui.createrailwaysnavigator.delay_cause.previous_journey" -> "prev";
            case "gui.createrailwaysnavigator.delay_cause.train_ahead" -> "delaytrain";
            case "gui.createrailwaysnavigator.delay_cause.priority_other_train" -> "prio";
            case "gui.createrailwaysnavigator.delay_cause.signal_malfunction" -> "signal";
            case "gui.createrailwaysnavigator.delay_cause.broken_track" -> "track";
            case "gui.createrailwaysnavigator.delay_cause.staff_shortage" -> "staff";
            case "gui.createrailwaysnavigator.delay_cause.no_route",
                 "gui.createrailwaysnavigator.delay_cause.platform_occupied" -> "ops";
            case "gui.createrailwaysnavigator.delay_cause.cancelled",
                 "gui.createrailwaysnavigator.delay_cause.schedule_paused" -> "oos";
            default -> "default_delay";
        };
    }

    private void closeDelayDialog() {
        this.delayDialogOpen = false;
        refreshWidgets();
    }

    private void submitDelayBroadcast() {
        String train = this.delayTrainSel >= 1 && this.delayTrainSel <= this.rows.size()
            ? this.rows.get(this.delayTrainSel - 1).name() : "";
        String line = this.delayLineSel >= 1 && this.delayLineSel <= this.lines.size()
            ? this.lines.get(this.delayLineSel - 1) : "";
        String platform = this.delayPlatformSel > 0 ? String.valueOf(this.delayPlatformSel) : "";
        String reason = this.delayReason == null || this.delayReason.isBlank()
            ? "default_delay" : this.delayReason;
        int minutes;
        try {
            minutes = Integer.parseInt(this.delayMinutesBox == null ? "" : this.delayMinutesBox.getValue().trim());
        } catch (NumberFormatException e) {
            minutes = 5;
        }
        minutes = Math.max(1, Math.min(99, minutes));
        PacketDistributor.sendToServer(new BroadcastConsoleDelayPacket(
            this.consolePos, line, platform, train, reason, minutes));
        this.delayDialogOpen = false;
        this.status = train.isEmpty() ? "已请求晚点广播" : "已请求晚点广播: " + train;
        refreshWidgets();
    }

    private void openContextMenu(int row, int mouseX, int mouseY) {
        this.contextRow = row;
        this.contextMenuOpen = true;
        this.contextX = Math.max(this.winX + 2, Math.min(mouseX, this.width - CONTEXT_W - 4));
        this.contextY = Math.max(this.winY + 2, Math.min(mouseY, this.height - CONTEXT_H - 4));
    }

    private void closeContextMenu() {
        this.contextMenuOpen = false;
        this.contextRow = -1;
    }

    private void openDetail(int row) {
        this.detailRow = row;
        this.detailOpen = true;
        this.contextMenuOpen = false;
        refreshWidgets();
    }

    private void closeDetail() {
        this.detailOpen = false;
        refreshWidgets();
    }

    private void requestTrainAnnouncement(int row, AnnouncementType type) {
        if (row < 0 || row >= this.rows.size())
            return;
        String trainName = this.rows.get(row).name();
        closeContextMenu();
        PacketDistributor.sendToServer(new BroadcastConsoleAnnouncePacket(
            this.consolePos, trainName, type.id()));
        this.status = "已请求" + type.displayName() + ": " + trainName;
    }

    // ------------------------------------------------------------------
    // 交互
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.contextMenuOpen) {
            int action = contextMenuAction(mouseX, mouseY);
            if (action == 1)
                requestTrainAnnouncement(this.contextRow, AnnouncementType.APPROACHING);
            else if (action == 2)
                requestTrainAnnouncement(this.contextRow, AnnouncementType.DOOR_CLOSE);
            else if (action == 3)
                openDelayForRow(this.contextRow);
            else if (action == 4)
                openDetail(this.contextRow);
            else if (action < 0)
                closeContextMenu();
            return true;
        }
        if (this.detailOpen) {
            if (!inside(mouseX, mouseY, this.detailDlgX, this.detailDlgY, DETAIL_W, DETAIL_H))
                return true;
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (this.delayDialogOpen) {
            if (handleDelayDialogClick(mouseX, mouseY))
                return true;
            if (!inside(mouseX, mouseY, this.delayDlgX, this.delayDlgY, DELAY_W, DELAY_H))
                return true;
            return super.mouseClicked(mouseX, mouseY, button);
        }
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
        if (this.ttsDialogOpen) {
            if (handleTtsDialogClick(mouseX, mouseY))
                return true;
            if (!inside(mouseX, mouseY, this.ttsDlgX, this.ttsDlgY, TTS_W, TTS_H))
                return true;
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (inside(mouseX, mouseY, this.winX + this.winW - 20, this.winY + 4, 14, 14)) {
            onClose();
            return true;
        }
        if (this.autoPlayPageOpen && handleAutoPlayPageClick(mouseX, mouseY))
            return true;
        if (!this.logPageOpen && !this.autoPlayPageOpen
                && mouseX >= this.tableX && mouseX <= this.tableX + this.tableW
                && mouseY >= this.bodyTop && mouseY <= this.bodyBottom) {
            int index = (int) ((mouseY - this.bodyTop + this.scroll) / ROW_H);
            boolean valid = index >= 0 && index < this.rows.size();
            this.selectedRow = valid ? index : -1;
            if (button == 1 && valid)
                openContextMenu(index, (int) mouseX, (int) mouseY);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** 文本播报的播放区域勾选。 */
    private boolean handleTtsDialogClick(double mouseX, double mouseY) {
        if (!inside(mouseX, mouseY, ttsListX(), ttsListY(), ttsListW(), ttsListH()))
            return false;
        int col = (int) ((mouseX - ttsListX()) / Math.max(1, ttsListW() / 2));
        int row = (int) ((mouseY - ttsListY() - 3 + this.ttsStationScroll * TTS_ROW_H) / TTS_ROW_H);
        int index = row * 2 + col;
        if (index >= 0 && index < this.playRegions.size()) {
            String region = this.playRegions.get(index);
            if (!this.ttsRegions.add(region))
                this.ttsRegions.remove(region);
        }
        return true;
    }

    private int ttsListX() {
        return this.ttsDlgX + 16;
    }

    private int ttsListY() {
        return this.ttsDlgY + 110;
    }

    private int ttsListW() {
        return TTS_W - 32;
    }

    private int ttsListH() {
        return 100;
    }

    private int ttsMaxScrollRows() {
        int rows = (this.playRegions.size() + 1) / 2;
        return Math.max(0, rows - ttsListH() / TTS_ROW_H);
    }

    /** 晚点广播的选择区：车次列表 / 线路列表 / 站台格 / 原因行。 */
    private boolean handleDelayDialogClick(double mouseX, double mouseY) {
        int trainX = delayTrainListX();
        int trainY = delayTrainListY();
        int trainW = delayTrainListW();
        int trainH = delayTrainListH();
        if (inside(mouseX, mouseY, trainX, trainY, trainW, trainH)) {
            int index = (int) ((mouseY - trainY + this.delayTrainScroll) / DELAY_ROW_H);
            if (index == 0) {
                this.delayTrainSel = 0;
                applyDelayRowDefaults(0);
            } else if (index >= 1 && index <= this.rows.size()) {
                this.delayTrainSel = index;
                applyDelayRowDefaults(index);
            }
            return true;
        }
        int listX = delayListX();
        int listY = delayListY();
        int listW = delayListW();
        int listH = delayListH();
        if (inside(mouseX, mouseY, listX, listY, listW, listH)) {
            int index = (int) ((mouseY - listY + this.delayLineScroll) / DELAY_ROW_H);
            if (index == 0) {
                this.delayLineSel = 0;
            } else if (index >= 1 && index <= this.lines.size()) {
                this.delayLineSel = index;
            }
            return true;
        }
        for (int i = 0; i < this.platforms.size(); i++) {
            if (inside(mouseX, mouseY, delayPlatformX(i), delayPlatformY(i), 34, 18)) {
                int value = Integer.parseInt(this.platforms.get(i));
                this.delayPlatformSel = this.delayPlatformSel == value ? 0 : value;
                return true;
            }
        }
        for (int i = 0; i < this.delayReasons.size(); i++) {
            if (inside(mouseX, mouseY, delayReasonX(i), delayReasonY(i), 84, 16)) {
                this.delayReason = this.delayReasons.get(i);
                return true;
            }
        }
        return false;
    }

    private int delayTrainListX() {
        return this.delayDlgX + 12;
    }

    private int delayTrainListY() {
        return this.delayDlgY + 34;
    }

    private int delayTrainListW() {
        return 178;
    }

    private int delayTrainListH() {
        return 180;
    }

    private int delayTrainMaxScroll() {
        int visible = delayTrainListH() / DELAY_ROW_H;
        return Math.max(0, this.rows.size() + 1 - visible);
    }

    private int delayListX() {
        return this.delayDlgX + 202;
    }

    private int delayListY() {
        return this.delayDlgY + 34;
    }

    private int delayListW() {
        return 154;
    }

    private int delayListH() {
        return 180;
    }

    private int delayMaxScroll() {
        int visible = delayListH() / DELAY_ROW_H;
        return Math.max(0, this.lines.size() + 1 - visible);
    }

    private int delayPlatformX(int index) {
        return this.delayDlgX + 368 + (index % 4) * 37;
    }

    private int delayPlatformY(int index) {
        return this.delayDlgY + 38 + (index / 4) * 22;
    }

    private int delayReasonX(int index) {
        return this.delayDlgX + 368 + (index % 2) * 88;
    }

    private int delayReasonY(int index) {
        return this.delayDlgY + 100 + (index / 2) * 17;
    }

    private int bcListH() {
        return this.bcDlgH - 170;
    }

    private int bcBeepX() {
        return this.bcDlgX + 12;
    }

    private int bcBeepY() {
        return this.bcDlgY + 52 + bcListH() + 24;
    }

    private int bcBeepW() {
        return this.bcDlgW / 2 - 16;
    }

    private int bcBeepH() {
        return 42;
    }

    private int bcPriorityX() {
        return this.bcDlgX + this.bcDlgW / 2 + 8;
    }

    private int bcPriorityY() {
        return bcBeepY();
    }

    private int bcPriorityW() {
        return this.bcDlgW / 2 - 20;
    }

    private static final int PRIORITY_GAP = 4;
    private static final int PRIORITY_H = 16;

    /** 第 i 个优先级按钮的宽度（4 个按钮等分右栏）。 */
    private int bcPriorityBtnW() {
        return (bcPriorityW() - PRIORITY_GAP * (PRIORITY_LABELS.length - 1)) / PRIORITY_LABELS.length;
    }

    private int beepMaxScroll() {
        int visible = Math.max(1, bcBeepH() / PRESET_ROW_H);
        return Math.max(0, this.beepTokens.size() + 1 - visible);
    }

    /** @return 1/2/3 命中菜单项；0 在菜单内但未命中；-1 在菜单外。 */
    private int contextMenuAction(double mouseX, double mouseY) {
        if (!inside(mouseX, mouseY, this.contextX, this.contextY, CONTEXT_W, CONTEXT_H))
            return -1;
        int localY = (int) mouseY - this.contextY;
        if (localY >= 16 && localY < 32)
            return 1;
        if (localY >= 32 && localY < 48)
            return 2;
        if (localY >= 48 && localY < 64)
            return 3;
        if (localY >= 68 && localY < 84)
            return 4;
        return 0;
    }

    /** 返回 true 表示点击已被弹窗内部（列表/复选）消费。 */
    private boolean handleBroadcastDialogClick(double mouseX, double mouseY) {
        int listX = this.bcDlgX + 12;
        int listY = this.bcDlgY + 52;
        int listW = this.bcDlgW / 2 - 16;
        int listH = this.bcListH();
        if (inside(mouseX, mouseY, listX, listY, listW, listH)) {
            int index = (int) ((mouseY - listY + this.presetScroll) / PRESET_ROW_H);
            if (index >= 0 && index < this.presets.size())
                this.selectedPreset = index;
            return true;
        }
        if (inside(mouseX, mouseY, this.bcBeepX(), this.bcBeepY(), this.bcBeepW(), this.bcBeepH())) {
            int index = (int) ((mouseY - this.bcBeepY() + this.beepScroll) / PRESET_ROW_H);
            if (index == 0)
                this.selectedBeep = -1;
            else if (index >= 1 && index <= this.beepTokens.size())
                this.selectedBeep = index - 1;
            return true;
        }
        int stationX = this.bcDlgX + this.bcDlgW / 2 + 8;
        int stationY = listY;
        int stationW = this.bcDlgW / 2 - 20;
        if (inside(mouseX, mouseY, stationX, stationY, stationW, listH)) {
            int index = (int) ((mouseY - stationY + this.stationScroll) / PRESET_ROW_H);
            if (index >= 0 && index < this.playRegions.size()) {
                String station = this.playRegions.get(index);
                if (!this.chosenStations.add(station))
                    this.chosenStations.remove(station);
            }
            return true;
        }
        int prioX = bcPriorityX();
        int prioY = bcPriorityY();
        if (inside(mouseX, mouseY, prioX, prioY, bcPriorityW(), PRIORITY_H)) {
            int btnW = Math.max(1, bcPriorityBtnW());
            int index = (int) ((mouseX - prioX) / (btnW + PRIORITY_GAP));
            if (index >= 0 && index < PRIORITY_LABELS.length)
                this.manualPriority = index;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.contextMenuOpen || this.detailOpen)
            return true;
        if (this.ttsDialogOpen) {
            if (inside(mouseX, mouseY, ttsListX(), ttsListY(), ttsListW(), ttsListH())) {
                int step = scrollY > 0 ? -1 : 1;
                this.ttsStationScroll = clamp(this.ttsStationScroll + step, 0, ttsMaxScrollRows());
            }
            return true;
        }
        if (this.autoPlayPageOpen) {
            int step = scrollY > 0 ? -1 : 1;
            if (inside(mouseX, mouseY, apLeftX(), apPresetListY(), apLeftW(), apPresetListH())) {
                this.apPresetScroll = clamp(this.apPresetScroll + step, 0, apPresetMaxScroll());
            } else if (inside(mouseX, mouseY, apRightX(), apEntryListY(), apRightW(), apEntryListH())) {
                this.apEntryScroll = clamp(this.apEntryScroll + step, 0, apEntryMaxScroll());
            } else if (inside(mouseX, mouseY, apRightX(), apRegionY() + 16,
                    apRegionPanelW(), apRegionPanelH() - 17)) {
                this.apRegionScroll = clamp(this.apRegionScroll + step, 0, apRegionMaxScroll());
            } else if (inside(mouseX, mouseY, apBeepX(), apRegionY() + 16,
                    apBeepPanelW(), apRegionPanelH() - 17)) {
                this.apBeepScroll = clamp(this.apBeepScroll + step, 0, apBeepMaxScroll());
            }
            return true;
        }
        if (this.logPageOpen) {
            int step = scrollY > 0 ? -30 : 30;
            this.logPageScroll = clamp(this.logPageScroll + step, 0, this.logPageMaxScroll);
            return true;
        }
        if (this.delayDialogOpen) {
            int step = scrollY > 0 ? -1 : 1;
            if (inside(mouseX, mouseY, delayTrainListX(), delayTrainListY(),
                    delayTrainListW(), delayTrainListH())) {
                this.delayTrainScroll = clamp(this.delayTrainScroll + step, 0, delayTrainMaxScroll());
            } else {
                this.delayLineScroll = clamp(this.delayLineScroll + step, 0, delayMaxScroll());
            }
            return true;
        }
        if (this.broadcastDialogOpen) {
            int listX = this.bcDlgX + 12;
            int listY = this.bcDlgY + 52;
            int listW = this.bcDlgW / 2 - 16;
            int listH = this.bcListH();
            int step = scrollY > 0 ? -1 : 1;
            if (inside(mouseX, mouseY, listX, listY, listW, listH)) {
                int visible = Math.max(1, listH / PRESET_ROW_H);
                int max = Math.max(0, this.presets.size() - visible);
                this.presetScroll = clamp(this.presetScroll + step, 0, max);
                return true;
            }
            if (inside(mouseX, mouseY, this.bcBeepX(), this.bcBeepY(), this.bcBeepW(), this.bcBeepH())) {
                this.beepScroll = clamp(this.beepScroll + step, 0, beepMaxScroll());
                return true;
            }
            if (inside(mouseX, mouseY, this.bcDlgX + this.bcDlgW / 2 + 8, listY,
                    this.bcDlgW / 2 - 20, listH)) {
                int visible = Math.max(1, listH / PRESET_ROW_H);
                int max = Math.max(0, this.playRegions.size() - visible);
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
        if (this.ttsDialogOpen
                && (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER
                    || keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER)) {
            submitTtsBroadcast();
            return true;
        }
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            if (this.contextMenuOpen) {
                closeContextMenu();
                return true;
            }
            if (this.detailOpen) {
                closeDetail();
                return true;
            }
            if (this.delayDialogOpen) {
                closeDelayDialog();
                return true;
            }
            if (this.bindDialogOpen) {
                closeBindDialog();
                return true;
            }
            if (this.broadcastDialogOpen) {
                closeBroadcastDialog();
                return true;
            }
            if (this.ttsDialogOpen) {
                closeTtsDialog();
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
        if (this.logPageOpen)
            drawLogPage(gui);
        else if (this.autoPlayPageOpen)
            drawAutoPlayPage(gui, mouseX, mouseY);
        else {
            drawTable(gui, mouseX, mouseY);
            drawLogPanel(gui);
        }
        drawStatusBar(gui);
        if (this.bindDialogOpen)
            drawBindDialog(gui);
        else if (this.broadcastDialogOpen)
            drawBroadcastDialog(gui, mouseX, mouseY);
        else if (this.delayDialogOpen)
            drawDelayDialog(gui);
        else if (this.ttsDialogOpen)
            drawTtsDialog(gui);
        if (this.detailOpen)
            drawDetail(gui);
        if (this.contextMenuOpen)
            drawContextMenu(gui, mouseX, mouseY);
        super.render(gui, mouseX, mouseY, partialTick);
        ClientToasts.render(gui, this.font, this.width, this.height, true);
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
        drawCentered(gui, clock, clockX + clockW / 2, top + 7, 0xFF6FE07A);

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

        int infoX = this.winX + 8 + (this.toolBtnW + 6) * 7 + 14;
        int infoW = this.winX + this.winW - 12 - infoX;
        if (infoW < 40)
            return;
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
            gui.drawString(this.font, fit("最近播报: " + lastLog, infoW), infoX, top + 20, TEXT_DIM, false);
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
            String empty = this.stationId.isEmpty() ? "未绑定站点" : "暂无列车数据";
            drawCentered(gui, empty, this.tableX + this.tableW / 2, this.bodyTop + 14, TEXT_DIM);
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
            if (i == 5 || i == 6)
                color = TEXT_BLUE;
            else if (i == 8 && anomaly)
                color = TEXT_RED;
            else if (i == 9 && row.delaySeconds() > 0)
                color = TEXT_RED;
            else if (i == 10 && !row.changeNote().isEmpty())
                color = TEXT_RED;
            else if (i == 1)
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

    /**
     * 独立的「广播日志」页：整块主区域显示，可滚动，保留最近 200 条。
     */
    private void drawLogPage(GuiGraphics gui) {
        int x = this.tableX;
        int w = this.tableW;
        int top = this.headerY;
        int bottom = this.winY + this.winH - STATUS_H - 2;
        gui.fill(x, top, x + w, bottom, 0xFFFFFFFF);
        gui.fill(x, top, x + w, top + 1, WIN_BORDER);
        gui.fill(x, top + bottom - top - 1, x + w, bottom, WIN_BORDER);
        gui.fill(x, top, x + 1, bottom, WIN_BORDER);
        gui.fill(x + w - 1, top, x + w, bottom, WIN_BORDER);

        gui.drawString(this.font, "广播日志", x + 8, top + 5, TEXT, false);
        String count = "最近 " + this.broadcastLog.size() + " 条 / 最多保留 200 条";
        gui.drawString(this.font, count, x + w - 10 - this.font.width(count), top + 5, TEXT_DIM, false);

        int listTop = top + 20;
        int textX = x + 10;
        int textW = w - 28;
        int lineH = 10;
        this.logPageScroll = Math.max(0, Math.min(this.logPageScroll, this.logPageMaxScroll));
        int y = listTop - this.logPageScroll;

        gui.enableScissor(x + 1, listTop, x + w - 9, bottom - 2);
        if (this.broadcastLog.isEmpty()) {
            gui.drawString(this.font, "暂无播报记录", textX, listTop, TEXT_DIM, false);
        } else {
            for (String entry : this.broadcastLog) {
                for (String line : TextWrap.wrap(this.font, entry, textW, 4)) {
                    if (y + lineH > listTop && y < bottom - 2)
                        gui.drawString(this.font, line, textX, y, TEXT_DIM, false);
                    y += lineH;
                }
                y += 2;
            }
        }
        gui.disableScissor();

        int contentHeight = y - (listTop - this.logPageScroll);
        int viewHeight = bottom - 2 - listTop;
        this.logPageMaxScroll = Math.max(0, contentHeight - viewHeight);
        if (this.logPageMaxScroll > 0) {
            int trackTop = listTop + 2;
            int trackH = viewHeight - 4;
            int thumbH = Math.max(20, trackH * trackH / (trackH + this.logPageMaxScroll));
            int thumbY = trackTop + (trackH - thumbH) * this.logPageScroll / this.logPageMaxScroll;
            gui.fill(x + w - 7, trackTop, x + w - 3, trackTop + trackH, 0xFFE8E8E8);
            gui.fill(x + w - 7, thumbY, x + w - 3, thumbY + thumbH, 0xFFB4B8BC);
        }
    }

    // ------------------------------------------------------------------
    // 自动播放页
    // ------------------------------------------------------------------

    private void initAutoPlayWidgets() {
        int headerY = apTop() + 4;
        this.apToggleBtn = this.addRenderableWidget(ToolButton.toolBuilder(
                Component.literal(this.apEnabled ? "自动播放: 开" : "自动播放: 关"),
                b -> toggleAutoPlayEnabled()).bounds(apX() + 118, headerY, 92, 18)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.apIntervalBox = new EditBox(this.font, apX() + 254, headerY + 1, 40, 16,
            Component.literal("空闲间隔"));
        this.apIntervalBox.setMaxLength(3);
        this.apIntervalBox.setValue(String.valueOf(this.apIntervalSeconds));
        this.addRenderableWidget(this.apIntervalBox);
        this.apSaveBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("保存"),
                b -> saveAutoPlay()).bounds(apX() + apW() - 68, headerY, 60, 18)
            .build(b -> new ToolButton(b, ICON_NONE)));

        int cy = apControlsY();
        this.apDeleteBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("删除"),
                b -> deleteSelectedAutoPlayEntry()).bounds(apRightX(), cy, 42, 18)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.apUpBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("上移"),
                b -> moveSelectedAutoPlayEntry(-1)).bounds(apRightX() + 46, cy, 42, 18)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.apDownBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("下移"),
                b -> moveSelectedAutoPlayEntry(1)).bounds(apRightX() + 92, cy, 42, 18)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.apClearBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("清空"),
                b -> clearAutoPlayEntries()).bounds(apRightX() + 138, cy, 42, 18)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.apTestBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("试播"),
                b -> testSelectedAutoPlayEntry()).bounds(apRightX() + 184, cy, 42, 18)
            .build(b -> new ToolButton(b, ICON_NONE)));
        this.apAddBtn = this.addRenderableWidget(ToolButton.toolBuilder(Component.literal("加入列表 →"),
                b -> addSelectedPresetToAutoPlay()).bounds(apLeftX(), apAddY(), apLeftW(), 18)
            .build(b -> new ToolButton(b, ICON_NONE)));
    }

    private int apX() {
        return this.tableX;
    }

    private int apTop() {
        return this.headerY;
    }

    private int apW() {
        return this.tableW;
    }

    private int apBottom() {
        return this.winY + this.winH - STATUS_H - 2;
    }

    private int apContentTop() {
        return apTop() + 48;
    }

    private int apLeftX() {
        return apX() + 8;
    }

    private int apLeftW() {
        return Math.max(130, (apW() - 24) / 3);
    }

    private int apLeftBottom() {
        return apBottom() - 10;
    }

    private int apAddY() {
        return apLeftBottom() - 18;
    }

    private int apPresetListY() {
        return apContentTop() + 16;
    }

    private int apPresetListH() {
        return Math.max(20, apAddY() - 6 - apPresetListY());
    }

    private int apRightX() {
        return apLeftX() + apLeftW() + 10;
    }

    private int apRightW() {
        return apX() + apW() - 8 - apRightX();
    }

    private int apBeepPanelW() {
        return Math.min(150, Math.max(88, apRightW() / 3));
    }

    private int apRegionPanelW() {
        return Math.max(60, apRightW() - apBeepPanelW() - 6);
    }

    private int apBeepX() {
        return apRightX() + apRegionPanelW() + 6;
    }

    private int apControlsY() {
        return apContentTop() + 12;
    }

    private int apEntryListY() {
        return apContentTop() + 34;
    }

    private int apRegionPanelH() {
        return 78;
    }

    private int apRegionY() {
        return apBottom() - 10 - apRegionPanelH();
    }

    private int apEntryListH() {
        return Math.max(24, apRegionY() - 6 - apEntryListY());
    }

    private int apPresetMaxScroll() {
        int visible = Math.max(1, apPresetListH() / AP_ROW_H);
        return Math.max(0, this.presets.size() - visible);
    }

    private int apEntryMaxScroll() {
        int visible = Math.max(1, apEntryListH() / AP_ENTRY_ROW_H);
        return Math.max(0, this.apEntries.size() - visible);
    }

    private int apRegionMaxScroll() {
        int visible = Math.max(1, (apRegionPanelH() - 18) / AP_ROW_H);
        return Math.max(0, (this.playRegions.size() + 1) / 2 - visible);
    }

    private int apBeepMaxScroll() {
        int visible = Math.max(1, (apRegionPanelH() - 18) / AP_ROW_H);
        return Math.max(0, this.beepTokens.size() + 1 - visible);
    }

    /** 新条目的默认提示音：优先 fc1，音频库里没有时留空。 */
    private String defaultBeepToken() {
        for (String token : this.beepTokens) {
            if ("fc1".equalsIgnoreCase(token.trim()))
                return token;
        }
        return "";
    }

    /** 设置当前选中条目的提示音；空串表示不设置。 */
    private void setSelectedAutoPlayPrompt(String promptToken) {
        AutoPlayEntry entry = selectedAutoPlayEntry();
        if (entry == null)
            return;
        String prompt = promptToken == null ? "" : promptToken.trim();
        this.apEntries.set(this.apSelectedEntry,
            new AutoPlayEntry(entry.token(), prompt, entry.regions(), entry.enabled()));
        this.status = prompt.isEmpty() ? "已取消提示音" : "提示音已设为：" + prompt;
    }

    private AutoPlayEntry selectedAutoPlayEntry() {
        if (this.apSelectedEntry < 0 || this.apSelectedEntry >= this.apEntries.size())
            return null;
        return this.apEntries.get(this.apSelectedEntry);
    }

    private void toggleAutoPlayEnabled() {
        this.apEnabled = !this.apEnabled;
        this.status = this.apEnabled ? "自动播放已开启，记得保存" : "自动播放已关闭，记得保存";
        refreshWidgets();
    }

    private void addSelectedPresetToAutoPlay() {
        if (this.apSelectedPreset < 0 || this.apSelectedPreset >= this.presets.size()) {
            this.status = "请先在左侧音频库选中一条音频";
            return;
        }
        String token = this.presets.get(this.apSelectedPreset);
        List<String> regions = new ArrayList<>(this.coveredStations);
        if (regions.isEmpty())
            regions.add(StationDirectory.HALL_REGION);
        this.apEntries.add(new AutoPlayEntry(token, defaultBeepToken(), regions, true));
        this.apSelectedEntry = this.apEntries.size() - 1;
        this.apRegionScroll = 0;
        this.apBeepScroll = 0;
        int visible = Math.max(1, apEntryListH() / AP_ENTRY_ROW_H);
        this.apEntryScroll = Math.max(0, this.apEntries.size() - visible);
        this.status = "已加入：" + token + "，请确认播放区域后保存";
    }

    private void deleteSelectedAutoPlayEntry() {
        if (this.apSelectedEntry < 0 || this.apSelectedEntry >= this.apEntries.size()) {
            this.status = "请先在右侧列表选中一条";
            return;
        }
        this.apEntries.remove(this.apSelectedEntry);
        if (this.apEntries.isEmpty())
            this.apSelectedEntry = -1;
        else
            this.apSelectedEntry = Math.min(this.apSelectedEntry, this.apEntries.size() - 1);
        this.apEntryScroll = clamp(this.apEntryScroll, 0, apEntryMaxScroll());
        this.status = "已删除选中条目";
    }

    private void moveSelectedAutoPlayEntry(int delta) {
        int index = this.apSelectedEntry;
        int target = index + delta;
        if (index < 0 || index >= this.apEntries.size() || target < 0 || target >= this.apEntries.size())
            return;
        AutoPlayEntry entry = this.apEntries.remove(index);
        this.apEntries.add(target, entry);
        this.apSelectedEntry = target;
        this.status = "已调整播放顺序";
    }

    private void clearAutoPlayEntries() {
        this.apEntries.clear();
        this.apSelectedEntry = -1;
        this.apEntryScroll = 0;
        this.apRegionScroll = 0;
        this.status = "列表已清空，保存后生效";
    }

    private void toggleAutoPlayEntryEnabled(int index) {
        if (index < 0 || index >= this.apEntries.size())
            return;
        AutoPlayEntry entry = this.apEntries.get(index);
        this.apEntries.set(index, new AutoPlayEntry(entry.token(), entry.promptToken(),
            entry.regions(), !entry.enabled()));
        this.status = this.apEntries.get(index).enabled() ? "已启用该条" : "已停用该条";
    }

    private void toggleAutoPlayRegion(String region) {
        AutoPlayEntry entry = selectedAutoPlayEntry();
        if (entry == null)
            return;
        List<String> regions = new ArrayList<>(entry.regions());
        if (!regions.remove(region))
            regions.add(region);
        this.apEntries.set(this.apSelectedEntry,
            new AutoPlayEntry(entry.token(), entry.promptToken(), regions, entry.enabled()));
        this.status = "已更新：" + entry.token() + " 的播放区域";
    }

    private void testSelectedAutoPlayEntry() {
        AutoPlayEntry entry = selectedAutoPlayEntry();
        if (entry == null) {
            this.status = "请先在右侧列表选中一条";
            return;
        }
        if (entry.regions().isEmpty()) {
            this.status = "请先为该条目选择播放区域";
            return;
        }
        PacketDistributor.sendToServer(new BroadcastConsoleAutoPlayTestPacket(
            this.consolePos, entry.token(), entry.promptToken(), entry.regions()));
        this.status = "已请求试播：" + entry.token();
    }

    private void saveAutoPlay() {
        if (this.stationId.isEmpty()) {
            this.status = "请先绑定站点";
            return;
        }
        int interval = this.apIntervalSeconds;
        if (this.apIntervalBox != null) {
            try {
                interval = clamp(Integer.parseInt(this.apIntervalBox.getValue().trim()),
                    AP_MIN_INTERVAL, AP_MAX_INTERVAL);
            } catch (NumberFormatException ignored) {
                interval = this.apIntervalSeconds;
            }
        }
        this.apIntervalSeconds = interval;
        if (this.apIntervalBox != null)
            this.apIntervalBox.setValue(String.valueOf(interval));

        List<BroadcastConsoleAutoPlayPacket.Entry> entries = new ArrayList<>(this.apEntries.size());
        for (AutoPlayEntry entry : this.apEntries)
            entries.add(new BroadcastConsoleAutoPlayPacket.Entry(entry.token(), entry.promptToken(),
                entry.regions(), entry.enabled()));
        PacketDistributor.sendToServer(new BroadcastConsoleAutoPlayPacket(
            this.consolePos, this.apEnabled, interval, entries));
        this.status = "自动播放设置已保存";
    }

    private void drawAutoPlayPage(GuiGraphics gui, int mouseX, int mouseY) {
        int x = apX();
        int w = apW();
        int top = apTop();
        int bottom = apBottom();
        gui.fill(x, top, x + w, bottom, 0xFFFFFFFF);
        gui.fill(x, top, x + w, top + 1, WIN_BORDER);
        gui.fill(x, top, x + 1, bottom, WIN_BORDER);
        gui.fill(x + w - 1, top, x + w, bottom, WIN_BORDER);
        gui.fill(x, bottom - 1, x + w, bottom, WIN_BORDER);

        gui.drawString(this.font, "自动播放列表", x + 8, top + 5, TEXT, false);
        gui.drawString(this.font, fit("空闲时按顺序循环播放；每条可单独设置区域与提示音；被打断的条目下轮重播",
            w - 16), x + 8, top + 27, TEXT_DIM, false);
        gui.drawString(this.font, "空闲间隔", x + 216, top + 9, TEXT, false);
        gui.drawString(this.font, "秒", x + 300, top + 9, TEXT, false);
        gui.fill(x + 8, top + 42, x + w - 8, top + 43, GRID);

        // 左侧：音频库 presets
        int lx = apLeftX();
        int ly = apPresetListY();
        int lw = apLeftW();
        int lh = apPresetListH();
        gui.drawString(this.font, "音频库 presets", lx, apContentTop(), TEXT, false);
        drawListFrame(gui, lx, ly, lw, lh);
        this.apPresetScroll = clamp(this.apPresetScroll, 0, apPresetMaxScroll());
        gui.enableScissor(lx + 1, ly + 1, lx + lw - 1, ly + lh - 1);
        if (this.presets.isEmpty()) {
            gui.drawString(this.font, "音频库暂未同步", lx + 4, ly + 4, TEXT_DIM, false);
        } else {
            for (int i = 0; i < this.presets.size(); i++) {
                int rowY = ly + i * AP_ROW_H - this.apPresetScroll * AP_ROW_H;
                if (rowY + AP_ROW_H <= ly || rowY >= ly + lh)
                    continue;
                boolean selected = i == this.apSelectedPreset;
                boolean hovered = mouseX >= lx && mouseX < lx + lw
                    && mouseY >= rowY && mouseY < rowY + AP_ROW_H;
                if (selected)
                    gui.fill(lx + 1, rowY, lx + lw - 1, rowY + AP_ROW_H, ROW_SELECT);
                else if (hovered)
                    gui.fill(lx + 1, rowY, lx + lw - 1, rowY + AP_ROW_H, ROW_HOVER);
                String token = this.presets.get(i);
                gui.drawString(this.font, fit((selected ? "▶ " : "   ") + token, lw - 8),
                    lx + 4, rowY + 3, selected ? TEXT_BLUE : TEXT, false);
            }
        }
        gui.disableScissor();
        drawListScrollbar(gui, lx + lw - 5, ly + 2, lh - 4, this.apPresetScroll, apPresetMaxScroll());

        // 右侧：播放列表 + 区域
        int rx = apRightX();
        int rw = apRightW();
        gui.drawString(this.font, "播放列表（" + this.apEntries.size() + " 条）", rx, apContentTop(), TEXT, false);
        int ey = apEntryListY();
        int eh = apEntryListH();
        drawListFrame(gui, rx, ey, rw, eh);
        this.apEntryScroll = clamp(this.apEntryScroll, 0, apEntryMaxScroll());
        gui.enableScissor(rx + 1, ey + 1, rx + rw - 1, ey + eh - 1);
        if (this.apEntries.isEmpty()) {
            gui.drawString(this.font, "请从左侧音频库加入音频", rx + 6, ey + 6, TEXT_DIM, false);
        } else {
            for (int i = 0; i < this.apEntries.size(); i++) {
                int rowY = ey + i * AP_ENTRY_ROW_H - this.apEntryScroll * AP_ENTRY_ROW_H;
                if (rowY + AP_ENTRY_ROW_H <= ey || rowY >= ey + eh)
                    continue;
                AutoPlayEntry entry = this.apEntries.get(i);
                boolean selected = i == this.apSelectedEntry;
                boolean hovered = mouseX >= rx && mouseX < rx + rw
                    && mouseY >= rowY && mouseY < rowY + AP_ENTRY_ROW_H;
                if (selected)
                    gui.fill(rx + 1, rowY, rx + rw - 1, rowY + AP_ENTRY_ROW_H, ROW_SELECT);
                else if (hovered)
                    gui.fill(rx + 1, rowY, rx + rw - 1, rowY + AP_ENTRY_ROW_H, ROW_HOVER);
                drawCheckBox(gui, rx + 4, rowY + 3, entry.enabled());
                gui.drawString(this.font, (i + 1) + ".", rx + 17, rowY + 4, TEXT_DIM, false);
                String summary = (entry.promptToken().isEmpty() ? "" : "♪ ")
                    + (entry.regions().isEmpty() ? "未选区域" : entry.regions().size() + " 个区域");
                int summaryWidth = this.font.width(summary);
                int summaryColor = entry.regions().isEmpty() ? TEXT_RED : TEXT_DIM;
                gui.drawString(this.font, summary, rx + rw - 8 - summaryWidth, rowY + 4, summaryColor, false);
                int nameWidth = rw - 34 - summaryWidth - 8;
                gui.drawString(this.font, fit(entry.token(), Math.max(20, nameWidth)), rx + 28, rowY + 4,
                    entry.enabled() ? TEXT : TEXT_DIM, false);
            }
        }
        gui.disableScissor();
        drawListScrollbar(gui, rx + rw - 5, ey + 2, eh - 4, this.apEntryScroll, apEntryMaxScroll());

        int ry = apRegionY();
        int rh = apRegionPanelH();
        int regionW = apRegionPanelW();
        drawListFrame(gui, rx, ry, regionW, rh);
        AutoPlayEntry selected = selectedAutoPlayEntry();
        String regionTitle = selected == null
            ? "播放区域（请先选中一条）"
            : "播放区域（已选 " + selected.regions().size() + "）";
        gui.drawString(this.font, fit(regionTitle, regionW - 8), rx + 4, ry + 4, TEXT, false);
        if (selected != null) {
            this.apRegionScroll = clamp(this.apRegionScroll, 0, apRegionMaxScroll());
            int listTop = ry + 16;
            gui.enableScissor(rx + 1, listTop, rx + regionW - 1, ry + rh - 1);
            int columnWidth = Math.max(1, regionW / 2);
            for (int i = 0; i < this.playRegions.size(); i++) {
                int column = i % 2;
                int row = i / 2;
                int rowY = listTop + 2 + row * AP_ROW_H - this.apRegionScroll * AP_ROW_H;
                if (rowY + AP_ROW_H <= listTop || rowY >= ry + rh - 1)
                    continue;
                String region = this.playRegions.get(i);
                boolean checked = selected.regions().contains(region);
                int boxX = rx + 4 + column * columnWidth;
                drawCheckBox(gui, boxX, rowY + 2, checked);
                gui.drawString(this.font, fit(region, columnWidth - 20), boxX + 14, rowY + 3, TEXT, false);
            }
            gui.disableScissor();
            drawListScrollbar(gui, rx + regionW - 5, listTop + 2, rh - 18,
                this.apRegionScroll, apRegionMaxScroll());
        }

        // 右下：提示音（音频库自动同步，无需额外配置）
        int bx = apBeepX();
        int bw = apBeepPanelW();
        drawListFrame(gui, bx, ry, bw, rh);
        gui.drawString(this.font, "提示音", bx + 4, ry + 4, TEXT, false);
        int beepListTop = ry + 16;
        if (this.beepTokens.isEmpty()) {
            gui.drawString(this.font, "音频库暂无提示音", bx + 4, beepListTop + 2, TEXT_DIM, false);
        } else {
            this.apBeepScroll = clamp(this.apBeepScroll, 0, apBeepMaxScroll());
            gui.enableScissor(bx + 1, beepListTop, bx + bw - 1, ry + rh - 1);
            for (int i = 0; i <= this.beepTokens.size(); i++) {
                int rowY = beepListTop + 2 + i * AP_ROW_H - this.apBeepScroll * AP_ROW_H;
                if (rowY + AP_ROW_H <= beepListTop || rowY >= ry + rh - 1)
                    continue;
                boolean selectedRow = selected != null && (i == 0
                    ? selected.promptToken().isEmpty()
                    : selected.promptToken().equals(this.beepTokens.get(i - 1)));
                String label = i == 0 ? "不设置" : this.beepTokens.get(i - 1);
                if (selectedRow)
                    gui.fill(bx + 1, rowY, bx + bw - 1, rowY + AP_ROW_H, ROW_SELECT);
                gui.drawString(this.font, fit((selectedRow ? "▶ " : "   ") + label, bw - 12),
                    bx + 4, rowY + 3, selectedRow ? TEXT_BLUE : TEXT, false);
            }
            gui.disableScissor();
            drawListScrollbar(gui, bx + bw - 5, beepListTop + 2, rh - 18,
                this.apBeepScroll, apBeepMaxScroll());
        }
    }

    /** 自动播放页内的点击：音频库 / 列表条目 / 区域勾选。 */
    private boolean handleAutoPlayPageClick(double mouseX, double mouseY) {
        int lx = apLeftX();
        int ly = apPresetListY();
        if (inside(mouseX, mouseY, lx, ly, apLeftW(), apPresetListH())) {
            int index = (int) ((mouseY - ly) / AP_ROW_H) + this.apPresetScroll;
            if (index >= 0 && index < this.presets.size())
                this.apSelectedPreset = index;
            return true;
        }
        int rx = apRightX();
        int ey = apEntryListY();
        int rw = apRightW();
        if (inside(mouseX, mouseY, rx, ey, rw, apEntryListH())) {
            int index = (int) ((mouseY - ey) / AP_ENTRY_ROW_H) + this.apEntryScroll;
            if (index >= 0 && index < this.apEntries.size()) {
                if (mouseX >= rx + 3 && mouseX < rx + 16) {
                    toggleAutoPlayEntryEnabled(index);
                } else {
                    this.apSelectedEntry = index;
                    this.apRegionScroll = 0;
                    this.apBeepScroll = 0;
                }
            }
            return true;
        }
        AutoPlayEntry selected = selectedAutoPlayEntry();
        int listTop = apRegionY() + 16;
        if (inside(mouseX, mouseY, apBeepX(), listTop, apBeepPanelW(), apRegionPanelH() - 17)) {
            if (selected == null) {
                this.status = "请先在右侧列表选中一条音频";
                return true;
            }
            int row = (int) ((mouseY - listTop - 2) / AP_ROW_H) + this.apBeepScroll;
            if (row == 0)
                setSelectedAutoPlayPrompt("");
            else if (row >= 1 && row <= this.beepTokens.size())
                setSelectedAutoPlayPrompt(this.beepTokens.get(row - 1));
            return true;
        }
        if (selected == null)
            return false;
        if (inside(mouseX, mouseY, rx, listTop, apRegionPanelW(), apRegionPanelH() - 17)) {
            int columnWidth = Math.max(1, apRegionPanelW() / 2);
            int column = (int) ((mouseX - rx) / columnWidth);
            int row = (int) ((mouseY - listTop - 2) / AP_ROW_H) + this.apRegionScroll;
            int index = row * 2 + column;
            if (index >= 0 && index < this.playRegions.size())
                toggleAutoPlayRegion(this.playRegions.get(index));
            return true;
        }
        return false;
    }

    private static void drawListFrame(GuiGraphics gui, int x, int y, int w, int h) {
        gui.fill(x, y, x + w, y + h, 0xFFFFFFFF);
        gui.fill(x, y, x + w, y + 1, WIN_BORDER);
        gui.fill(x, y + h - 1, x + w, y + h, WIN_BORDER);
        gui.fill(x, y, x + 1, y + h, WIN_BORDER);
        gui.fill(x + w - 1, y, x + w, y + h, WIN_BORDER);
    }

    private static void drawCheckBox(GuiGraphics gui, int x, int y, boolean checked) {
        gui.fill(x, y, x + 9, y + 9, 0xFFFFFFFF);
        gui.fill(x, y, x + 9, y + 1, BTN_BORDER);
        gui.fill(x, y + 8, x + 9, y + 9, BTN_BORDER);
        gui.fill(x, y, x + 1, y + 9, BTN_BORDER);
        gui.fill(x + 8, y, x + 9, y + 9, BTN_BORDER);
        if (checked) {
            gui.fill(x + 2, y + 4, x + 4, y + 6, ACCENT_BLUE);
            gui.fill(x + 3, y + 5, x + 6, y + 8, ACCENT_BLUE);
            gui.fill(x + 6, y + 3, x + 8, y + 6, ACCENT_BLUE);
        }
    }

    private static void drawListScrollbar(GuiGraphics gui, int x, int top, int height, int scroll, int max) {
        if (max <= 0 || height <= 0)
            return;
        int thumbH = Math.max(16, height * height / (height + max));
        int thumbY = top + (height - thumbH) * Math.max(0, Math.min(scroll, max)) / max;
        gui.fill(x, top, x + 4, top + height, 0xFFE8E8E8);
        gui.fill(x, thumbY, x + 4, thumbY + thumbH, 0xFFB4B8BC);
    }

    private void drawTtsDialog(GuiGraphics gui) {
        gui.fill(0, 0, this.width, this.height, 0x55000000);
        drawDialogFrame(gui, this.ttsDlgX, this.ttsDlgY, TTS_W, TTS_H, "文本播报");
        gui.drawString(this.font, "日文", this.ttsDlgX + 16, this.ttsDlgY + 45, TEXT, false);
        gui.drawString(this.font, "中文", this.ttsDlgX + 16, this.ttsDlgY + 75, TEXT, false);
        gui.drawString(this.font, "播放区域（已选 " + this.ttsRegions.size() + "）",
            this.ttsDlgX + 16, this.ttsDlgY + 98, TEXT, false);

        int listX = ttsListX();
        int listY = ttsListY();
        int listW = ttsListW();
        int listH = ttsListH();
        gui.fill(listX, listY, listX + listW, listY + listH, 0xFFFFFFFF);
        gui.fill(listX, listY, listX + listW, listY + 1, WIN_BORDER);
        gui.fill(listX, listY + listH - 1, listX + listW, listY + listH, WIN_BORDER);
        gui.fill(listX, listY, listX + 1, listY + listH, WIN_BORDER);
        gui.fill(listX + listW - 1, listY, listX + listW, listY + listH, WIN_BORDER);

        this.ttsStationScroll = clamp(this.ttsStationScroll, 0, ttsMaxScrollRows());
        int colW = listW / 2;
        gui.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);
        for (int i = 0; i < this.playRegions.size(); i++) {
            int col = i % 2;
            int row = i / 2;
            int rowY = listY + 3 + row * TTS_ROW_H - this.ttsStationScroll * TTS_ROW_H;
            if (rowY + TTS_ROW_H <= listY || rowY >= listY + listH)
                continue;
            String region = this.playRegions.get(i);
            int boxX = listX + 6 + col * colW;
            int boxY = rowY + 3;
            boolean checked = this.ttsRegions.contains(region);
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
            gui.drawString(this.font, fit(region, colW - 24), boxX + 14, rowY + 3,
                checked ? TEXT_BLUE : TEXT, false);
        }
        gui.disableScissor();

        if (ttsMaxScrollRows() > 0) {
            int trackTop = listY + 2;
            int trackH = listH - 4;
            int thumbH = Math.max(20, trackH * trackH / (trackH + ttsMaxScrollRows() * TTS_ROW_H));
            int thumbY = trackTop + (trackH - thumbH) * this.ttsStationScroll / ttsMaxScrollRows();
            gui.fill(listX + listW - 6, trackTop, listX + listW - 2, trackTop + trackH, 0xFFE8E8E8);
            gui.fill(listX + listW - 6, thumbY, listX + listW - 2, thumbY + thumbH, 0xFFB4B8BC);
        }
    }

    /**
     * 表格下方的「广播日志」：自动换行、裁剪到面板内，绝不超出窗口。
     * 最新一条在最上面，行数或高度不够时自动截断。
     */
    private void drawLogPanel(GuiGraphics gui) {
        gui.fill(this.logX, this.logY, this.logX + this.logW, this.logY + this.logH, ROW_A);
        gui.fill(this.logX, this.logY, this.logX + this.logW, this.logY + 1, WIN_BORDER);
        gui.fill(this.logX, this.logY + this.logH - 1, this.logX + this.logW,
            this.logY + this.logH, WIN_BORDER);
        gui.fill(this.logX, this.logY, this.logX + 1, this.logY + this.logH, WIN_BORDER);
        gui.fill(this.logX + this.logW - 1, this.logY, this.logX + this.logW,
            this.logY + this.logH, WIN_BORDER);

        gui.drawString(this.font, "广播日志", this.logX + 6, this.logY + 4, TEXT, false);
        String count = "最近 " + this.broadcastLog.size() + " 条";
        gui.drawString(this.font, count, this.logX + this.logW - 6 - this.font.width(count),
            this.logY + 4, TEXT_DIM, false);

        int textX = this.logX + 8;
        int textW = this.logW - 16;
        int lineH = 10;
        int top = this.logY + 16;
        int bottom = this.logY + this.logH - 4;
        gui.enableScissor(this.logX + 2, top, this.logX + this.logW - 2, bottom);
        int y = top;
        if (this.broadcastLog.isEmpty()) {
            gui.drawString(this.font, "暂无播报记录", textX, y, TEXT_DIM, false);
        } else {
            outer:
            for (String entry : this.broadcastLog) {
                for (String line : TextWrap.wrap(this.font, entry, textW, 4)) {
                    if (y + lineH > bottom)
                        break outer;
                    gui.drawString(this.font, line, textX, y, TEXT_DIM, false);
                    y += lineH;
                }
                y += 2;
            }
        }
        gui.disableScissor();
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
    }

    private void drawBroadcastDialog(GuiGraphics gui, int mouseX, int mouseY) {
        gui.fill(0, 0, this.width, this.height, 0x55000000);
        drawDialogFrame(gui, this.bcDlgX, this.bcDlgY, this.bcDlgW, this.bcDlgH, "手动广播");

        int listX = this.bcDlgX + 12;
        int listY = this.bcDlgY + 52;
        int listW = this.bcDlgW / 2 - 16;
        int listH = this.bcListH();

        gui.drawString(this.font, "音频预设", listX, this.bcDlgY + 34, TEXT, false);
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
        for (int i = 0; i < this.playRegions.size(); i++) {
            int rowY = listY + i * PRESET_ROW_H - this.stationScroll;
            if (rowY + PRESET_ROW_H <= listY || rowY >= listY + listH)
                continue;
            String station = this.playRegions.get(i);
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

        int beepX = this.bcBeepX();
        int beepY = this.bcBeepY();
        int beepW = this.bcBeepW();
        int beepH = this.bcBeepH();
        gui.drawString(this.font, "提示音（播放前先响）", beepX, beepY - 13, TEXT, false);
        gui.fill(beepX, beepY, beepX + beepW, beepY + beepH, 0xFFFFFFFF);
        gui.fill(beepX, beepY, beepX + beepW, beepY + 1, WIN_BORDER);
        gui.fill(beepX, beepY + beepH - 1, beepX + beepW, beepY + beepH, WIN_BORDER);
        gui.fill(beepX, beepY, beepX + 1, beepY + beepH, WIN_BORDER);
        gui.fill(beepX + beepW - 1, beepY, beepX + beepW, beepY + beepH, WIN_BORDER);

        gui.enableScissor(beepX, beepY, beepX + beepW, beepY + beepH);
        for (int i = 0; i <= this.beepTokens.size(); i++) {
            int rowY = beepY + i * PRESET_ROW_H - this.beepScroll;
            if (rowY + PRESET_ROW_H <= beepY || rowY >= beepY + beepH)
                continue;
            boolean selected = i == 0 ? this.selectedBeep < 0 : this.selectedBeep == i - 1;
            boolean hovered = mouseX >= beepX && mouseX < beepX + beepW
                && mouseY >= rowY && mouseY < rowY + PRESET_ROW_H;
            if (selected)
                gui.fill(beepX + 1, rowY, beepX + beepW - 1, rowY + PRESET_ROW_H, ROW_SELECT);
            else if (hovered)
                gui.fill(beepX + 1, rowY, beepX + beepW - 1, rowY + PRESET_ROW_H, ROW_HOVER);
            String label = i == 0 ? "不设置" : this.beepTokens.get(i - 1);
            gui.drawString(this.font, fit((selected ? "▶ " : "   ") + label, beepW - 8),
                beepX + 4, rowY + 3, selected ? TEXT_BLUE : TEXT, false);
        }
        gui.disableScissor();

        int prioX = bcPriorityX();
        int prioY = bcPriorityY();
        int prioW = bcPriorityW();
        int prioBtnW = Math.max(1, bcPriorityBtnW());
        gui.drawString(this.font, "广播优先级", prioX, prioY - 13, TEXT, false);
        for (int i = 0; i < PRIORITY_LABELS.length; i++) {
            int x = prioX + i * (prioBtnW + PRIORITY_GAP);
            boolean selected = i == this.manualPriority;
            boolean hovered = mouseX >= x && mouseX < x + prioBtnW
                && mouseY >= prioY && mouseY < prioY + PRIORITY_H;
            gui.fill(x, prioY, x + prioBtnW, prioY + PRIORITY_H,
                selected ? ROW_SELECT : (hovered ? ROW_HOVER : 0xFFFFFFFF));
            gui.fill(x, prioY, x + prioBtnW, prioY + 1, BTN_BORDER);
            gui.fill(x, prioY + PRIORITY_H - 1, x + prioBtnW, prioY + PRIORITY_H, BTN_BORDER);
            gui.fill(x, prioY, x + 1, prioY + PRIORITY_H, BTN_BORDER);
            gui.fill(x + prioBtnW - 1, prioY, x + prioBtnW, prioY + PRIORITY_H, BTN_BORDER);
            gui.drawString(this.font, PRIORITY_LABELS[i],
                x + (prioBtnW - this.font.width(PRIORITY_LABELS[i])) / 2, prioY + 4,
                selected ? TEXT_BLUE : TEXT, false);
        }
        gui.drawString(this.font, fit("高优先级可打断正在播放的低优先级广播", prioW),
            prioX, prioY + PRIORITY_H + 6, TEXT_DIM, false);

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

    private void drawDelayDialog(GuiGraphics gui) {
        gui.fill(0, 0, this.width, this.height, 0x55000000);
        drawDialogFrame(gui, this.delayDlgX, this.delayDlgY, DELAY_W, DELAY_H, "晚点广播");

        int trainX = delayTrainListX();
        int trainY = delayTrainListY();
        int trainW = delayTrainListW();
        int trainH = delayTrainListH();
        gui.drawString(this.font, "车次", trainX, this.delayDlgY + 20, TEXT, false);
        gui.fill(trainX, trainY, trainX + trainW, trainY + trainH, 0xFFFFFFFF);
        gui.fill(trainX, trainY, trainX + trainW, trainY + 1, WIN_BORDER);
        gui.fill(trainX, trainY + trainH - 1, trainX + trainW, trainY + trainH, WIN_BORDER);
        gui.fill(trainX, trainY, trainX + 1, trainY + trainH, WIN_BORDER);
        gui.fill(trainX + trainW - 1, trainY, trainX + trainW, trainY + trainH, WIN_BORDER);

        this.delayTrainScroll = clamp(this.delayTrainScroll, 0, delayTrainMaxScroll());
        gui.enableScissor(trainX, trainY, trainX + trainW, trainY + trainH);
        for (int i = 0; i <= this.rows.size(); i++) {
            int rowY = trainY + i * DELAY_ROW_H - this.delayTrainScroll;
            if (rowY + DELAY_ROW_H <= trainY || rowY >= trainY + trainH)
                continue;
            boolean selected = i == this.delayTrainSel;
            if (selected)
                gui.fill(trainX + 1, rowY, trainX + trainW - 1, rowY + DELAY_ROW_H - 1, ROW_SELECT);
            String text = i == 0 ? "不指定" : this.rows.get(i - 1).name();
            gui.drawString(this.font, fit(text, trainW - 12), trainX + 6, rowY + 3,
                selected ? TEXT_BLUE : TEXT, false);
        }
        gui.disableScissor();

        int listX = delayListX();
        int listY = delayListY();
        int listW = delayListW();
        int listH = delayListH();
        gui.drawString(this.font, "线路", listX, this.delayDlgY + 20, TEXT, false);
        gui.fill(listX, listY, listX + listW, listY + listH, 0xFFFFFFFF);
        gui.fill(listX, listY, listX + listW, listY + 1, WIN_BORDER);
        gui.fill(listX, listY + listH - 1, listX + listW, listY + listH, WIN_BORDER);
        gui.fill(listX, listY, listX + 1, listY + listH, WIN_BORDER);
        gui.fill(listX + listW - 1, listY, listX + listW, listY + listH, WIN_BORDER);

        gui.enableScissor(listX, listY, listX + listW, listY + listH);
        for (int i = 0; i <= this.lines.size(); i++) {
            int rowY = listY + i * DELAY_ROW_H - this.delayLineScroll;
            if (rowY + DELAY_ROW_H <= listY || rowY >= listY + listH)
                continue;
            boolean selected = i == this.delayLineSel;
            if (selected)
                gui.fill(listX + 1, rowY, listX + listW - 1, rowY + DELAY_ROW_H - 1, ROW_SELECT);
            String text = i == 0 ? "不指定" : this.lines.get(i - 1);
            gui.drawString(this.font, fit(text, listW - 12), listX + 6, rowY + 3,
                selected ? TEXT_BLUE : TEXT, false);
        }
        gui.disableScissor();

        int rightX = this.delayDlgX + 368;
        gui.drawString(this.font, "涉及站台", rightX, this.delayDlgY + 20, TEXT, false);
        if (this.platforms.isEmpty())
            gui.drawString(this.font, "未配置站台", rightX, this.delayDlgY + 42, TEXT_DIM, false);
        for (int i = 0; i < this.platforms.size() && i < 8; i++) {
            int px = delayPlatformX(i);
            int py = delayPlatformY(i);
            boolean selected = Integer.parseInt(this.platforms.get(i)) == this.delayPlatformSel;
            int face = selected ? ACCENT_BLUE : 0xFFFFFFFF;
            int border = selected ? ACCENT_BLUE : WIN_BORDER;
            gui.fill(px, py, px + 34, py + 18, face);
            gui.fill(px, py, px + 34, py + 1, border);
            gui.fill(px, py + 17, px + 34, py + 18, border);
            gui.fill(px, py, px + 1, py + 18, border);
            gui.fill(px + 33, py, px + 34, py + 18, border);
            drawCentered(gui, this.platforms.get(i), px + 17, py + 5,
                selected ? 0xFFFFFFFF : TEXT);
        }

        gui.drawString(this.font, "晚点原因", rightX, this.delayDlgY + 84, TEXT, false);
        if (this.delayReasons.isEmpty())
            gui.drawString(this.font, "音频库未同步", rightX, this.delayDlgY + 100, TEXT_DIM, false);
        for (int i = 0; i < this.delayReasons.size(); i++) {
            String key = this.delayReasons.get(i);
            int rx = delayReasonX(i);
            int ry = delayReasonY(i);
            boolean selected = key.equals(this.delayReason);
            int border = selected ? ACCENT_BLUE : WIN_BORDER;
            gui.fill(rx, ry, rx + 84, ry + 16, selected ? ROW_SELECT : 0xFFFFFFFF);
            gui.fill(rx, ry, rx + 84, ry + 1, border);
            gui.fill(rx, ry + 15, rx + 84, ry + 16, border);
            gui.fill(rx, ry, rx + 1, ry + 16, border);
            gui.fill(rx + 83, ry, rx + 84, ry + 16, border);
            gui.drawString(this.font, fit(delayReasonLabel(key), 72), rx + 6, ry + 4,
                selected ? TEXT_BLUE : TEXT, false);
        }
        gui.drawString(this.font, "晚点时间(分钟)", rightX, this.delayDlgY + 190, TEXT, false);
    }

    /** 晚点原因 token → 界面中文名。 */
    private static String delayReasonLabel(String key) {
        return switch (key) {
            case "default_delay" -> "其他原因";
            case "delaytrain" -> "列车晚点";
            case "prev" -> "前车晚点";
            case "prio" -> "优先待避";
            case "signal" -> "红灯信号";
            case "track" -> "线路故障";
            case "staff" -> "人员不足";
            case "ops" -> "运营调整";
            case "special" -> "特殊列车";
            case "oos" -> "列车停运";
            default -> key;
        };
    }

    private void drawDetail(GuiGraphics gui) {
        gui.fill(0, 0, this.width, this.height, 0x66000000);
        drawDialogFrame(gui, this.detailDlgX, this.detailDlgY, DETAIL_W, DETAIL_H, "车次详情");
        int x = this.detailDlgX + 16;
        int y = this.detailDlgY + 28;
        if (this.detailRow < 0 || this.detailRow >= this.rows.size()) {
            gui.drawString(this.font, "该车次数据已刷新，请重新选择", x, y, TEXT_DIM, false);
            return;
        }
        BroadcastHostTrainStatusPacket.TrainRow row = this.rows.get(this.detailRow);
        int col2 = x + 212;
        int lineH = 17;

        gui.drawString(this.font, "车次: " + value(row.name(), "—"), x, y, TEXT, false);
        gui.drawString(this.font, "状态: " + value(row.state(), "—"), col2, y, TEXT, false);
        y += lineH;
        gui.drawString(this.font, "线路: " + value(row.line(), "—"), x, y, TEXT, false);
        gui.drawString(this.font, "列车类型: " + value(row.category(), "—"), col2, y, TEXT, false);
        y += lineH;
        gui.drawString(this.font, "发站: " + value(row.fromStation(), "—"), x, y, TEXT, false);
        gui.drawString(this.font, "到站: " + value(row.toStation(), "—"), col2, y, TEXT, false);
        y += lineH;
        gui.drawString(this.font, "终到站: " + value(row.terminal(), "—"), x, y, TEXT, false);
        gui.drawString(this.font, "站台: " + value(row.platform(), "—"), col2, y, TEXT, false);
        y += lineH;
        gui.drawString(this.font, "到点: " + value(row.arrivalClock(), "—"), x, y, TEXT, false);
        gui.drawString(this.font, "开点: " + value(row.departureClock(), "—"), col2, y, TEXT, false);
        y += lineH;
        String delay = row.delaySeconds() > 0
            ? "晚点 " + row.delaySeconds() + " 分" : "正点";
        String reason = delayReasonText(row.delayReason());
        if (!reason.isEmpty() && row.delaySeconds() > 0)
            delay += "（" + reason + "）";
        gui.drawString(this.font, "运行: " + delay, x, y, row.delaySeconds() > 0 ? TEXT_RED : TEXT_GREEN, false);
        gui.drawString(this.font, "变更: " + value(row.changeNote(), "无"), col2, y,
            row.changeNote().isEmpty() ? TEXT_DIM : TEXT_RED, false);
        y += lineH;
        String eta = row.etaSeconds() >= 0 ? "约 " + (row.etaSeconds() / 60) + " 分 " + (row.etaSeconds() % 60) + " 秒"
            : "—";
        gui.drawString(this.font, "预计到站: " + eta, x, y, TEXT_DIM, false);
        gui.drawString(this.font, "距下一站: " + (row.distance() > 0 ? row.distance() + " 格" : "—"),
            col2, y, TEXT_DIM, false);
        y += lineH + 6;
        gui.drawString(this.font, "广播: " + (this.nowPlaying.isEmpty() ? "空闲" : this.nowPlaying),
            x, y, TEXT_DIM, false);
    }

    private void drawContextMenu(GuiGraphics gui, int mouseX, int mouseY) {
        int x = this.contextX;
        int y = this.contextY;
        gui.fill(x + 2, y + 2, x + CONTEXT_W + 3, y + CONTEXT_H + 3, 0x40000000);
        gui.fill(x, y, x + CONTEXT_W, y + CONTEXT_H, 0xFFFFFFFF);
        gui.fill(x, y, x + CONTEXT_W, y + 1, WIN_BORDER);
        gui.fill(x, y + CONTEXT_H - 1, x + CONTEXT_W, y + CONTEXT_H, WIN_BORDER);
        gui.fill(x, y, x + 1, y + CONTEXT_H, WIN_BORDER);
        gui.fill(x + CONTEXT_W - 1, y, x + CONTEXT_W, y + CONTEXT_H, WIN_BORDER);

        gui.fill(x + 1, y + 1, x + CONTEXT_W - 1, y + 16, 0xFFF0F3F7);
        gui.drawString(this.font, "广播操作", x + 8, y + 5, TEXT_DIM, false);

        boolean hover1 = inside(mouseX, mouseY, x + 1, y + 16, CONTEXT_W - 2, 16);
        boolean hover2 = inside(mouseX, mouseY, x + 1, y + 32, CONTEXT_W - 2, 16);
        boolean hover3 = inside(mouseX, mouseY, x + 1, y + 48, CONTEXT_W - 2, 16);
        boolean hover4 = inside(mouseX, mouseY, x + 1, y + 68, CONTEXT_W - 2, 16);
        if (hover1)
            gui.fill(x + 1, y + 16, x + CONTEXT_W - 1, y + 32, ROW_HOVER);
        if (hover2)
            gui.fill(x + 1, y + 32, x + CONTEXT_W - 1, y + 48, ROW_HOVER);
        if (hover3)
            gui.fill(x + 1, y + 48, x + CONTEXT_W - 1, y + 64, ROW_HOVER);
        if (hover4)
            gui.fill(x + 1, y + 68, x + CONTEXT_W - 1, y + 84, ROW_HOVER);

        gui.drawString(this.font, "进站预告", x + 20, y + 20, TEXT, false);
        gui.drawString(this.font, "关门提示", x + 20, y + 36, TEXT, false);
        gui.drawString(this.font, "晚点广播", x + 20, y + 52, TEXT, false);
        gui.fill(x + 6, y + 66, x + CONTEXT_W - 6, y + 67, GRID);
        gui.drawString(this.font, "查看详情", x + 8, y + 72, TEXT, false);
    }

    /** 把 CRN 的延误原因翻译键转成本地化文本；键不存在时返回空串。 */
    private static String delayReasonText(String key) {
        if (key == null || key.isBlank())
            return "";
        try {
            String text = Component.translatable(key).getString();
            return text.equals(key) ? "" : text;
        } catch (RuntimeException e) {
            return "";
        }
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
                drawCentered(gui, label, left + this.width / 2, top + (this.height - 8) / 2 + 1, TEXT);
            } else {
                drawIcon(gui, this.icon, left + this.width / 2 - 8, top + 4);
                String label = getMessage().getString();
                drawCentered(gui, label, left + this.width / 2, top + 26, TEXT);
            }
        }
    }

    /** 无阴影居中文字：避免 GUI 文字看起来发粗。 */
    private static void drawCentered(GuiGraphics gui, String text, int centerX, int y, int color) {
        var font = Minecraft.getInstance().font;
        gui.drawString(font, text, centerX - font.width(text) / 2, y, color, false);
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
            case ICON_DELAY -> {
                int color = 0xFFB4553F;
                for (int angle = 0; angle < 360; angle += 20) {
                    int px = x + 8 + (int) Math.round(5.0 * Math.cos(Math.toRadians(angle)));
                    int py = y + 8 + (int) Math.round(5.0 * Math.sin(Math.toRadians(angle)));
                    gui.fill(px, py, px + 2, py + 2, color);
                }
                gui.fill(x + 7, y + 4, x + 9, y + 8, color);
                gui.fill(x + 8, y + 7, x + 12, y + 9, color);
            }
            case ICON_LOG -> {
                int color = 0xFF4A6E9C;
                for (int i = 0; i < 4; i++)
                    gui.fill(x + 2, y + 3 + i * 3, x + 14, y + 4 + i * 3, color);
                gui.fill(x + 2, y + 3, x + 4, y + 6, 0xFFE7A85C);
                gui.fill(x + 2, y + 9, x + 4, y + 12, 0xFFE7A85C);
            }
            case ICON_AUTOPLAY -> {
                int color = 0xFF4A6E9C;
                for (int i = 0; i < 3; i++)
                    gui.fill(x + 2, y + 3 + i * 4, x + 10, y + 4 + i * 4, color);
                gui.fill(x + 12, y + 4, x + 15, y + 5, 0xFF2D8A4A);
                gui.fill(x + 12, y + 6, x + 14, y + 7, 0xFF2D8A4A);
                gui.fill(x + 12, y + 8, x + 15, y + 9, 0xFF2D8A4A);
            }
            default -> {
                // 无图标
            }
        }
    }
}

