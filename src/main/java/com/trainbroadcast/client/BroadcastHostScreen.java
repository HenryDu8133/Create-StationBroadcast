package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.trainbroadcast.network.BroadcastHostAudioIndexDataPacket;
import com.trainbroadcast.network.BroadcastHostAudioIndexRequestPacket;
import com.trainbroadcast.network.BroadcastHostBindSpeakersPacket;
import com.trainbroadcast.network.BroadcastHostOpenPacket;
import com.trainbroadcast.network.BroadcastHostPlayPacket;
import com.trainbroadcast.network.BroadcastHostUpdateConfigPacket;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.network.PacketDistributor;

@OnlyIn(Dist.CLIENT)
public class BroadcastHostScreen extends Screen {

    private static final int PAGE_SIZE = 6;
    private static final int SCREEN_BG = 0xFF0B0B0F;
    private static final int PANEL_BG = 0xFF14161C;
    private static final int PANEL_BORDER = 0xFF3A3F4A;
    private static final int TEXT_MAIN = 0xFFD6D9E0;
    private static final int TEXT_DIM = 0xFF8A8F9A;
    private static final int TEXT_ACCENT = 0xFF8A8F9A;
    private static final int TEXT_WARN = 0xFFE0A040;
    private static final int TEXT_GREEN = 0xFF5FBF7F;
    private static final int TEXT_ERROR = 0xFFE05050;

    private enum Tab {
        ALLOCATION("音箱分配"),
        PLAYBACK("音频播控"),
        STATUS("状态显示");

        final String title;
        Tab(String title) { this.title = title; }
    }

    private final BlockPos hostPos;
    private final List<BroadcastHostOpenPacket.SpeakerEntry> speakers;
    private final List<String> allCreateStations;
    private final String remoteAudioUrl;
    private final boolean canConfigureRemoteAudio;

    private String hostStationId;
    private String hostChineseName;

    private Tab currentTab = Tab.ALLOCATION;

    // Data for Page 1
    private String selectedStationPage1 = "";
    private int p1StationPage = 0;
    private int p1MiddlePage = 0;
    private int p1RightPage = 0;

    // Data for Page 2
    private Set<String> selectedStationsPage2 = new LinkedHashSet<>();
    private int p2StationPage = 0;
    private int p2PresetPage = 0;
    private Map<String, List<String>> audioTokens = Map.of();
    private List<String> presetTokens = List.of();
    private int presetIndex = 0;
    private String audioVersion = "";
    private boolean autoSynced = false;

    // UI Widgets
    private EditBox hostStationIdBox;
    private EditBox hostChineseNameBox;
    private Button saveConfigBtn;
    
    private final List<Button> tabButtons = new ArrayList<>();
    private final List<Button> p1StationBtns = new ArrayList<>();
    private final List<Button> p1MiddleBtns = new ArrayList<>();
    private final List<Button> p1RightBtns = new ArrayList<>();
    private final List<Button> p2StationBtns = new ArrayList<>();

    private Button p1StationPrev, p1StationNext;
    private Button p1MiddlePrev, p1MiddleNext;
    private Button p1RightPrev, p1RightNext;
    private Button p2StationPrev, p2StationNext;
    
    private EditBox audioUrlBox;
    private Button syncButton;
    private Button prevPresetBtn, nextPresetBtn;
    private Button currentPresetBtn;
    private Button playBtn, stopBtn;

    private String status = "";

    public BroadcastHostScreen(BroadcastHostOpenPacket packet) {
        super(Component.literal("广播主机"));
        this.hostPos = packet.hostPos();
        this.speakers = new ArrayList<>(packet.speakers());
        this.remoteAudioUrl = packet.remoteAudioUrl();
        this.canConfigureRemoteAudio = packet.canConfigureRemoteAudio();
        this.hostStationId = packet.hostStationId() == null ? "" : packet.hostStationId();
        this.hostChineseName = packet.hostChineseName() == null ? "" : packet.hostChineseName();

        LinkedHashSet<String> stations = new LinkedHashSet<>(packet.createStations());
        if (stations.isEmpty()) {
            packet.speakers().stream()
                .flatMap(entry -> entry.stations().stream())
                .sorted(Comparator.naturalOrder())
                .forEach(stations::add);
        }
        this.allCreateStations = new ArrayList<>(stations);
    }

    public static void open(BroadcastHostOpenPacket packet) {
        Minecraft.getInstance().setScreen(new BroadcastHostScreen(packet));
    }

    public static void receiveAudioIndex(BroadcastHostAudioIndexDataPacket packet) {
        if (Minecraft.getInstance().screen instanceof BroadcastHostScreen screen)
            screen.applyAudioIndex(packet);
    }

    public static void receiveTemplate(Object ignored) {}

    @Override
    protected void init() {
        this.clearWidgets();
        this.tabButtons.clear();
        this.p1StationBtns.clear();
        this.p1MiddleBtns.clear();
        this.p1RightBtns.clear();
        this.p2StationBtns.clear();

        // Top Section: Host Config
        int topY = 16;
        
        this.hostStationIdBox = new EditBox(this.font, 85, topY, 100, 20, Component.literal("站点编号"));
        this.hostStationIdBox.setMaxLength(64);
        this.hostStationIdBox.setValue(this.hostStationId);
        this.addRenderableWidget(this.hostStationIdBox);

        this.hostChineseNameBox = new EditBox(this.font, 225, topY, 100, 20, Component.literal("中文名称"));
        this.hostChineseNameBox.setMaxLength(64);
        this.hostChineseNameBox.setValue(this.hostChineseName);
        this.addRenderableWidget(this.hostChineseNameBox);

        this.saveConfigBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("保存配置"), btn -> saveHostConfig())
            .bounds(335, topY, 60, 20).build(TerminalButton::new));

        // Tabs
        int tabY = topY + 28;
        int tabWidth = 80;
        for (int i = 0; i < Tab.values().length; i++) {
            Tab tab = Tab.values()[i];
            Button btn = TerminalButton.builder(Component.literal(tab.title), b -> switchTab(tab))
                .bounds(20 + i * (tabWidth + 5), tabY, tabWidth, 20)
                .build(TerminalButton::new);
            this.tabButtons.add(btn);
            this.addRenderableWidget(btn);
        }

        int contentY = tabY + 28;
        int contentHeight = this.height - contentY - 24;
        
        initPage1(contentY, contentHeight);
        initPage2(contentY, contentHeight);
        initPage3(contentY, contentHeight);

        refreshWidgets();

        if (!this.autoSynced && !this.remoteAudioUrl.isEmpty() && this.audioTokens.isEmpty()) {
            this.autoSynced = true;
            refreshAudioIndex();
        }
    }

    private void initPage1(int y, int height) {
        int w = (this.width - 40 - 20) / 3;
        int x1 = 20;
        int x2 = 20 + w + 10;
        int x3 = 20 + w * 2 + 20;

        // Left: Stations
        for (int i = 0; i < PAGE_SIZE; i++) {
            final int row = i;
            Button btn = TerminalButton.builder(Component.empty(), b -> selectP1Station(row))
                .bounds(x1 + 8, y + 24 + i * 22, w - 16, 20).build(TerminalButton::new);
            this.p1StationBtns.add(btn);
            this.addRenderableWidget(btn);
        }
        this.p1StationPrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { p1StationPage--; refreshWidgets(); })
            .bounds(x1 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1StationNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { p1StationPage++; refreshWidgets(); })
            .bounds(x1 + w - 32, y + height - 26, 24, 20).build(TerminalButton::new));

        // Middle: Bound Speakers
        for (int i = 0; i < PAGE_SIZE; i++) {
            final int row = i;
            Button btn = TerminalButton.builder(Component.empty(), b -> unbindP1Speaker(row))
                .bounds(x2 + 8, y + 24 + i * 22, w - 16, 20).build(TerminalButton::new);
            this.p1MiddleBtns.add(btn);
            this.addRenderableWidget(btn);
        }
        this.p1MiddlePrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { p1MiddlePage--; refreshWidgets(); })
            .bounds(x2 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1MiddleNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { p1MiddlePage++; refreshWidgets(); })
            .bounds(x2 + w - 32, y + height - 26, 24, 20).build(TerminalButton::new));

        // Right: All Speakers
        for (int i = 0; i < PAGE_SIZE; i++) {
            final int row = i;
            Button btn = TerminalButton.builder(Component.empty(), b -> bindP1Speaker(row))
                .bounds(x3 + 8, y + 24 + i * 22, w - 16, 20).build(TerminalButton::new);
            this.p1RightBtns.add(btn);
            this.addRenderableWidget(btn);
        }
        this.p1RightPrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { p1RightPage--; refreshWidgets(); })
            .bounds(x3 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1RightNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { p1RightPage++; refreshWidgets(); })
            .bounds(x3 + w - 32, y + height - 26, 24, 20).build(TerminalButton::new));
    }

    private void initPage2(int y, int height) {
        int leftW = 140;
        int x1 = 20;
        int x2 = x1 + leftW + 16;
        int rightW = this.width - x2 - 20;

        for (int i = 0; i < PAGE_SIZE; i++) {
            final int row = i;
            Button btn = TerminalButton.builder(Component.empty(), b -> toggleP2Station(row))
                .bounds(x1 + 8, y + 24 + i * 22, leftW - 16, 20).build(TerminalButton::new);
            this.p2StationBtns.add(btn);
            this.addRenderableWidget(btn);
        }
        this.p2StationPrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { p2StationPage--; refreshWidgets(); })
            .bounds(x1 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p2StationNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { p2StationPage++; refreshWidgets(); })
            .bounds(x1 + leftW - 32, y + height - 26, 24, 20).build(TerminalButton::new));

        // Right side
        int audioY = y + 50;
        this.audioUrlBox = new EditBox(this.font, x2 + 8, audioY, rightW - 80, 20, Component.literal("音频服务地址"));
        this.audioUrlBox.setMaxLength(512);
        this.audioUrlBox.setValue(this.remoteAudioUrl);
        this.audioUrlBox.setEditable(this.canConfigureRemoteAudio);
        if (!this.canConfigureRemoteAudio)
            this.audioUrlBox.setTooltip(Tooltip.create(Component.literal("需 OP 2 级以上权限才能同步远端音频库")));
        this.addRenderableWidget(this.audioUrlBox);

        this.syncButton = this.addRenderableWidget(TerminalButton.builder(Component.literal("同步"), btn -> refreshAudioIndex())
            .bounds(x2 + rightW - 68, audioY, 60, 20).build(TerminalButton::new));

        int presetY = audioY + 30;
        this.prevPresetBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), btn -> shiftPreset(-1))
            .bounds(x2 + 8, presetY, 24, 20).build(TerminalButton::new));
        this.currentPresetBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("当前选中: " + currentPresetToken()), btn -> {})
            .bounds(x2 + 36, presetY, rightW - 72, 20).build(TerminalButton::new));
        this.currentPresetBtn.active = false;
        this.nextPresetBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), btn -> shiftPreset(1))
            .bounds(x2 + rightW - 32, presetY, 24, 20).build(TerminalButton::new));

        int controlY = presetY + 30;
        this.playBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("▶ 即点即播"), btn -> play())
            .bounds(x2 + 8, controlY, rightW / 2 - 12, 24).build(TerminalButton::new));
        this.stopBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("■ 停止播放"), btn -> stopPlay())
            .bounds(x2 + rightW / 2 + 4, controlY, rightW / 2 - 12, 24).build(TerminalButton::new));
    }

    private void initPage3(int y, int height) {
        // Just placeholders, no interactive widgets yet.
    }

    private void switchTab(Tab tab) {
        this.currentTab = tab;
        this.status = "";
        refreshWidgets();
    }

    @Override
    public void onClose() {
        if (!this.hostStationId.equals(this.hostStationIdBox.getValue().trim()) || 
            !this.hostChineseName.equals(this.hostChineseNameBox.getValue().trim())) {
            saveHostConfig();
        }
        super.onClose();
    }

    private void saveHostConfig() {
        this.hostStationId = this.hostStationIdBox.getValue().trim();
        this.hostChineseName = this.hostChineseNameBox.getValue().trim();
        PacketDistributor.sendToServer(new BroadcastHostUpdateConfigPacket(this.hostPos, this.hostStationId, this.hostChineseName));
        this.status = "配置已保存";
        this.selectedStationPage1 = "";
        this.selectedStationsPage2.clear();
        refreshWidgets();
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.fill(0, 0, this.width, this.height, SCREEN_BG);

        // Render Tabs
        for (Button btn : this.tabButtons) {
            btn.render(guiGraphics, mouseX, mouseY, partialTick);
        }

        // Render Top Config
        guiGraphics.drawString(this.font, "广播主机", 20, 22, TEXT_MAIN, false);
        guiGraphics.drawString(this.font, "编号:", 55, 22, TEXT_DIM, false);
        guiGraphics.drawString(this.font, "名称:", 195, 22, TEXT_DIM, false);
        this.hostStationIdBox.render(guiGraphics, mouseX, mouseY, partialTick);
        this.hostChineseNameBox.render(guiGraphics, mouseX, mouseY, partialTick);
        this.saveConfigBtn.render(guiGraphics, mouseX, mouseY, partialTick);

        int contentY = 44 + 28;
        int contentHeight = this.height - contentY - 24;

        if (this.currentTab == Tab.ALLOCATION) {
            renderPage1(guiGraphics, contentY, contentHeight, mouseX, mouseY, partialTick);
        } else if (this.currentTab == Tab.PLAYBACK) {
            renderPage2(guiGraphics, contentY, contentHeight, mouseX, mouseY, partialTick);
        } else if (this.currentTab == Tab.STATUS) {
            renderPage3(guiGraphics, contentY, contentHeight, mouseX, mouseY, partialTick);
        }

        if (!this.status.isEmpty())
            guiGraphics.drawString(this.font, this.status, 20, this.height - 18, TEXT_WARN, false);
    }

    private void renderPage1(GuiGraphics gui, int y, int height, int mx, int my, float pt) {
        int w = (this.width - 40 - 20) / 3;
        int x1 = 20;
        int x2 = 20 + w + 10;
        int x3 = 20 + w * 2 + 20;

        drawPanel(gui, x1, y, w, height);
        drawPanel(gui, x2, y, w, height);
        drawPanel(gui, x3, y, w, height);

        gui.drawString(this.font, "匹配的列车站", x1 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, "已绑定音箱", x2 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, "所有可用音箱", x3 + 8, y + 8, TEXT_MAIN, false);

        for (Button btn : this.p1StationBtns) btn.render(gui, mx, my, pt);
        this.p1StationPrev.render(gui, mx, my, pt);
        this.p1StationNext.render(gui, mx, my, pt);

        for (Button btn : this.p1MiddleBtns) btn.render(gui, mx, my, pt);
        this.p1MiddlePrev.render(gui, mx, my, pt);
        this.p1MiddleNext.render(gui, mx, my, pt);

        for (Button btn : this.p1RightBtns) btn.render(gui, mx, my, pt);
        this.p1RightPrev.render(gui, mx, my, pt);
        this.p1RightNext.render(gui, mx, my, pt);
    }

    private void renderPage2(GuiGraphics gui, int y, int height, int mx, int my, float pt) {
        int leftW = 140;
        int x1 = 20;
        int x2 = x1 + leftW + 16;
        int rightW = this.width - x2 - 20;

        drawPanel(gui, x1, y, leftW, height);
        drawPanel(gui, x2, y, rightW, height);

        gui.drawString(this.font, "播放区域 (多选)", x1 + 8, y + 8, TEXT_MAIN, false);

        // Stats
        int spkCount = 0;
        for (var spk : this.speakers) {
            for (String st : this.selectedStationsPage2) {
                if (spk.stations().contains(st)) {
                    spkCount++;
                    break;
                }
            }
        }
        gui.drawString(this.font, "已选范围: " + this.selectedStationsPage2.size() + " 个站点, " + spkCount + " 个音箱", x2 + 8, y + 8, TEXT_GREEN, false);
        
        gui.drawString(this.font, "库版本: " + (this.audioVersion.isEmpty() ? "未同步" : this.audioVersion), x2 + 8, y + 26, TEXT_DIM, false);

        for (Button btn : this.p2StationBtns) btn.render(gui, mx, my, pt);
        this.p2StationPrev.render(gui, mx, my, pt);
        this.p2StationNext.render(gui, mx, my, pt);

        this.audioUrlBox.render(gui, mx, my, pt);
        this.syncButton.render(gui, mx, my, pt);
        this.prevPresetBtn.render(gui, mx, my, pt);
        this.nextPresetBtn.render(gui, mx, my, pt);
        this.playBtn.render(gui, mx, my, pt);
        this.stopBtn.render(gui, mx, my, pt);
    }

    private void renderPage3(GuiGraphics gui, int y, int height, int mx, int my, float pt) {
        drawPanel(gui, 20, y, this.width - 40, height);
        gui.drawString(this.font, "拓补图与状态显示 (WIP)", 30, y + 10, TEXT_MAIN, false);
        gui.drawString(this.font, "此页面将用于展示站台与音箱的物理拓补连接及列车实时进出站状态。", 30, y + 30, TEXT_DIM, false);
    }

    private void drawPanel(GuiGraphics gui, int x, int y, int width, int height) {
        gui.fill(x, y, x + width, y + height, PANEL_BG);
        gui.fill(x, y, x + width, y + 1, PANEL_BORDER);
        gui.fill(x, y + height - 1, x + width, y + height, PANEL_BORDER);
        gui.fill(x, y, x + 1, y + height, PANEL_BORDER);
        gui.fill(x + width - 1, y, x + width, y + height, PANEL_BORDER);
    }

    private List<String> getFilteredStations() {
        if (this.hostStationId.isEmpty()) return this.allCreateStations;
        return this.allCreateStations.stream()
            .filter(s -> s.contains(this.hostStationId))
            .toList();
    }

    private void refreshWidgets() {
        boolean isP1 = this.currentTab == Tab.ALLOCATION;
        boolean isP2 = this.currentTab == Tab.PLAYBACK;

        for (Button b : this.tabButtons) b.active = true;
        if (this.currentTab.ordinal() >= 0 && this.currentTab.ordinal() < this.tabButtons.size()) {
            this.tabButtons.get(this.currentTab.ordinal()).active = false;
        }

        // Hide all page specific widgets first
        this.p1StationBtns.forEach(b -> b.visible = false);
        this.p1MiddleBtns.forEach(b -> b.visible = false);
        this.p1RightBtns.forEach(b -> b.visible = false);
        this.p1StationPrev.visible = this.p1StationNext.visible = false;
        this.p1MiddlePrev.visible = this.p1MiddleNext.visible = false;
        this.p1RightPrev.visible = this.p1RightNext.visible = false;

        this.p2StationBtns.forEach(b -> b.visible = false);
        this.p2StationPrev.visible = this.p2StationNext.visible = false;
        this.audioUrlBox.visible = this.syncButton.visible = false;
        this.prevPresetBtn.visible = this.nextPresetBtn.visible = this.currentPresetBtn.visible = false;
        this.playBtn.visible = this.stopBtn.visible = false;

        List<String> stations = getFilteredStations();

        if (isP1) {
            // P1 Left: Stations
            this.p1StationPage = Math.max(0, Math.min(this.p1StationPage, (stations.size() - 1) / PAGE_SIZE));
            int stStart = this.p1StationPage * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE; i++) {
                Button btn = this.p1StationBtns.get(i);
                btn.visible = true;
                if (stStart + i < stations.size()) {
                    String st = stations.get(stStart + i);
                    btn.setMessage(Component.literal((st.equals(this.selectedStationPage1) ? ">> " : "   ") + st));
                    btn.active = true;
                } else {
                    btn.setMessage(Component.empty());
                    btn.active = false;
                }
            }
            this.p1StationPrev.visible = this.p1StationNext.visible = true;
            this.p1StationPrev.active = this.p1StationPage > 0;
            this.p1StationNext.active = (this.p1StationPage + 1) * PAGE_SIZE < stations.size();

            // P1 Middle: Bound Speakers
            List<BroadcastHostOpenPacket.SpeakerEntry> boundSpks = this.speakers.stream()
                .filter(s -> s.stations().contains(this.selectedStationPage1))
                .toList();
            this.p1MiddlePage = Math.max(0, Math.min(this.p1MiddlePage, (boundSpks.size() - 1) / PAGE_SIZE));
            int mdStart = this.p1MiddlePage * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE; i++) {
                Button btn = this.p1MiddleBtns.get(i);
                btn.visible = true;
                if (mdStart + i < boundSpks.size() && !this.selectedStationPage1.isEmpty()) {
                    var spk = boundSpks.get(mdStart + i);
                    String dispName = spk.customName() != null && !spk.customName().isEmpty() ? spk.customName() : spk.pos().toShortString();
                    btn.setMessage(Component.literal("解绑 [-] " + dispName));
                    btn.active = true;
                } else {
                    btn.setMessage(Component.empty());
                    btn.active = false;
                }
            }
            this.p1MiddlePrev.visible = this.p1MiddleNext.visible = true;
            this.p1MiddlePrev.active = this.p1MiddlePage > 0;
            this.p1MiddleNext.active = (this.p1MiddlePage + 1) * PAGE_SIZE < boundSpks.size();

            // P1 Right: Unbound Speakers
            List<BroadcastHostOpenPacket.SpeakerEntry> unboundSpks = this.speakers.stream()
                .filter(s -> !s.stations().contains(this.selectedStationPage1))
                .toList();
            this.p1RightPage = Math.max(0, Math.min(this.p1RightPage, (unboundSpks.size() - 1) / PAGE_SIZE));
            int rtStart = this.p1RightPage * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE; i++) {
                Button btn = this.p1RightBtns.get(i);
                btn.visible = true;
                if (rtStart + i < unboundSpks.size() && !this.selectedStationPage1.isEmpty()) {
                    var spk = unboundSpks.get(rtStart + i);
                    String dispName = spk.customName() != null && !spk.customName().isEmpty() ? spk.customName() : spk.pos().toShortString();
                    btn.setMessage(Component.literal("绑定 [+] " + dispName));
                    btn.active = true;
                } else {
                    btn.setMessage(Component.empty());
                    btn.active = false;
                }
            }
            this.p1RightPrev.visible = this.p1RightNext.visible = true;
            this.p1RightPrev.active = this.p1RightPage > 0;
            this.p1RightNext.active = (this.p1RightPage + 1) * PAGE_SIZE < unboundSpks.size();

        } else if (isP2) {
            // P2 Left: Stations (Checkboxes)
            this.p2StationPage = Math.max(0, Math.min(this.p2StationPage, (stations.size() - 1) / PAGE_SIZE));
            int stStart = this.p2StationPage * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE; i++) {
                Button btn = this.p2StationBtns.get(i);
                btn.visible = true;
                if (stStart + i < stations.size()) {
                    String st = stations.get(stStart + i);
                    boolean checked = this.selectedStationsPage2.contains(st);
                    btn.setMessage(Component.literal((checked ? "[x] " : "[ ] ") + st));
                    btn.active = true;
                } else {
                    btn.setMessage(Component.empty());
                    btn.active = false;
                }
            }
            this.p2StationPrev.visible = this.p2StationNext.visible = true;
            this.p2StationPrev.active = this.p2StationPage > 0;
            this.p2StationNext.active = (this.p2StationPage + 1) * PAGE_SIZE < stations.size();

            this.audioUrlBox.visible = this.syncButton.visible = true;
            this.prevPresetBtn.visible = this.nextPresetBtn.visible = this.currentPresetBtn.visible = true;
            this.playBtn.visible = this.stopBtn.visible = true;

            this.presetTokens = lookupPresets(this.audioTokens);
            this.presetIndex = Math.max(0, Math.min(this.presetIndex, this.presetTokens.size() - 1));
            this.prevPresetBtn.active = this.presetTokens.size() > 1;
            this.nextPresetBtn.active = this.presetTokens.size() > 1;
            this.currentPresetBtn.setMessage(Component.literal("当前选中: " + currentPresetToken()));
        }
    }

    private void selectP1Station(int row) {
        List<String> stations = getFilteredStations();
        int idx = this.p1StationPage * PAGE_SIZE + row;
        if (idx < stations.size()) {
            this.selectedStationPage1 = stations.get(idx);
            this.p1MiddlePage = 0;
            this.p1RightPage = 0;
            refreshWidgets();
        }
    }

    private void unbindP1Speaker(int row) {
        if (this.selectedStationPage1.isEmpty()) return;
        List<BroadcastHostOpenPacket.SpeakerEntry> boundSpks = this.speakers.stream()
            .filter(s -> s.stations().contains(this.selectedStationPage1)).toList();
        int idx = this.p1MiddlePage * PAGE_SIZE + row;
        if (idx < boundSpks.size()) {
            toggleSpeakerBind(boundSpks.get(idx), false);
        }
    }

    private void bindP1Speaker(int row) {
        if (this.selectedStationPage1.isEmpty()) return;
        List<BroadcastHostOpenPacket.SpeakerEntry> unboundSpks = this.speakers.stream()
            .filter(s -> !s.stations().contains(this.selectedStationPage1)).toList();
        int idx = this.p1RightPage * PAGE_SIZE + row;
        if (idx < unboundSpks.size()) {
            toggleSpeakerBind(unboundSpks.get(idx), true);
        }
    }

    private void toggleSpeakerBind(BroadcastHostOpenPacket.SpeakerEntry entry, boolean bind) {
        List<BroadcastHostPlayPacket.SpeakerTarget> targets = List.of(
            new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos())
        );
        PacketDistributor.sendToServer(new BroadcastHostBindSpeakersPacket(this.hostPos, this.selectedStationPage1, bind, targets));
        
        List<String> newStations = new ArrayList<>(entry.stations());
        if (bind) newStations.add(this.selectedStationPage1);
        else newStations.remove(this.selectedStationPage1);
        
        this.speakers.set(this.speakers.indexOf(entry),
            new BroadcastHostOpenPacket.SpeakerEntry(entry.dimension(), entry.pos(), entry.customName(), newStations));
        
        refreshWidgets();
    }

    private void toggleP2Station(int row) {
        List<String> stations = getFilteredStations();
        int idx = this.p2StationPage * PAGE_SIZE + row;
        if (idx < stations.size()) {
            String st = stations.get(idx);
            if (this.selectedStationsPage2.contains(st)) this.selectedStationsPage2.remove(st);
            else this.selectedStationsPage2.add(st);
            refreshWidgets();
        }
    }

    private void shiftPreset(int delta) {
        if (this.presetTokens.isEmpty()) return;
        int size = this.presetTokens.size();
        this.presetIndex = (this.presetIndex + delta + size) % size;
        this.currentPresetBtn.setMessage(Component.literal("当前选中: " + currentPresetToken()));
    }

    private void refreshAudioIndex() {
        if (!this.canConfigureRemoteAudio) {
            this.status = "只有管理员可以同步";
            return;
        }
        String url = this.audioUrlBox.getValue().trim();
        if (url.isEmpty()) {
            this.status = "请填写地址";
            return;
        }
        this.status = "同步中...";
        PacketDistributor.sendToServer(new BroadcastHostAudioIndexRequestPacket(this.hostPos, url));
    }

    private void play() {
        if (this.selectedStationsPage2.isEmpty()) {
            this.status = "请先选择播放区域";
            return;
        }
        String preset = currentPresetToken();
        if (preset.isEmpty()) {
            this.status = "请先选择预设音频";
            return;
        }
        
        List<BroadcastHostPlayPacket.SpeakerTarget> targets = new ArrayList<>();
        for (BroadcastHostOpenPacket.SpeakerEntry entry : this.speakers) {
            for (String st : this.selectedStationsPage2) {
                if (entry.stations().contains(st)) {
                    targets.add(new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos()));
                    break;
                }
            }
        }
        if (targets.isEmpty()) {
            this.status = "当前选择的区域没有绑定任何音箱";
            return;
        }

        // Use the first selected station as the primary context for the play packet
        String primaryStation = this.selectedStationsPage2.iterator().next();
        PacketDistributor.sendToServer(new BroadcastHostPlayPacket(this.hostPos, primaryStation, preset, targets));
        this.status = "▶ 正在播放: " + preset;
    }

    private void stopPlay() {
        AnnouncementSequencer.stop();
        this.status = "■ 播放已停止";
    }

    private void applyAudioIndex(BroadcastHostAudioIndexDataPacket packet) {
        if (!this.hostPos.equals(packet.hostPos())) return;
        this.status = packet.notice();
        if (!packet.success()) {
            this.audioTokens = Map.of();
            this.init();
            return;
        }
        this.audioUrlBox.setValue(packet.sourceUrl());
        this.audioVersion = packet.version();
        this.audioTokens = packet.categorizedTokens();
        this.init();
        if (!this.presetTokens.isEmpty())
            this.status = "已识别 " + this.presetTokens.size() + " 个音频";
    }

    private String currentPresetToken() {
        if (this.presetTokens.isEmpty()) return "";
        int idx = Math.max(0, Math.min(this.presetIndex, this.presetTokens.size() - 1));
        return this.presetTokens.get(idx);
    }

    private static List<String> lookupPresets(Map<String, List<String>> categorizedTokens) {
        for (Map.Entry<String, List<String>> entry : categorizedTokens.entrySet()) {
            if ("presets".equalsIgnoreCase(entry.getKey()) || "preset".equalsIgnoreCase(entry.getKey()))
                return entry.getValue().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        return List.of();
    }

    public String getTemplateValue() { return ""; }
    public void setTemplateValue(String value) {}
    public void setStatus(String status) { this.status = status == null ? "" : status; }
    protected void saveTemplate() { this.status = "此功能已废弃"; }
    public static String eventName(Object ignored) { return "预设音频"; }

    @Override public boolean isPauseScreen() { return false; }
}