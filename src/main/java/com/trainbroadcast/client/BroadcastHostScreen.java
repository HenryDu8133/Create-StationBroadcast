package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.trainbroadcast.network.BroadcastHostAudioIndexDataPacket;
import com.trainbroadcast.network.BroadcastHostAudioIndexRequestPacket;
import com.trainbroadcast.network.BroadcastHostBindSpeakersPacket;
import com.trainbroadcast.network.BroadcastHostConfigDataPacket;
import com.trainbroadcast.network.BroadcastHostOpenPacket;
import com.trainbroadcast.network.BroadcastHostPlayPacket;
import com.trainbroadcast.network.BroadcastHostUpdateConfigPacket;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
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
    private static final int PRESET_PAGE_SIZE = 12; // 更紧凑的文件列表
    private static final int SCREEN_BG = 0xFF0B0B0F;
    private static final int PANEL_BG = 0xFF14161C;
    private static final int PANEL_BORDER = 0xFF3A3F4A;
    private static final int TEXT_MAIN = 0xFFD6D9E0;
    private static final int TEXT_DIM = 0xFF8A8F9A;
    private static final int TEXT_WARN = 0xFFE0A040;
    private static final int TEXT_GREEN = 0xFF5FBF7F;
    private static final int TEXT_ERROR = 0xFFE05050;

    private enum Tab {
        ALLOCATION("音箱分配"),
        PLAYBACK("音频播控"),
        TOPOLOGY("拓补图"),
        TRAIN_STATUS("列车状态");

        final String title;

        Tab(String title) {
            this.title = title;
        }
    }

    private final BlockPos hostPos;
    private final List<BroadcastHostOpenPacket.SpeakerEntry> speakers;
    private final List<String> allCreateStations;
    private final String remoteAudioUrl;
    private final boolean canConfigureRemoteAudio;

    private String hostStationId;
    private String hostChineseName;
    private String savedHostStationId;
    private String savedHostChineseName;
    private String savedRemoteAudioUrl;
    private final Set<String> savedSelectedStations = new LinkedHashSet<>();
    private String savedSelectedPresetToken;
    private String status = "";
    private Tab currentTab = Tab.ALLOCATION;
    private int topologyScroll = 0;
    private int trainStatusScroll = 0;

    private String selectedStationPage1 = "";
    private int p1StationPage = 0;
    private int p1MiddlePage = 0;
    private int p1RightPage = 0;

    private final Set<String> selectedStationsPage2 = new LinkedHashSet<>();
    private int p2StationPage = 0;
    private int presetPage = 0;
    private Map<String, List<String>> audioTokens = Map.of();
    private List<String> presetTokens = List.of();
    private String selectedPresetToken = "";
    private String audioVersion = "";
    private boolean autoSynced = false;

    private boolean suppressHostResponders;

    private EditBox hostStationIdBox;
    private EditBox hostChineseNameBox;
    private Button saveConfigBtn;
    private EditBox audioUrlBox;
    private Button syncButton;
    private Button playBtn;
    private Button stopBtn;

    private final List<Button> tabButtons = new ArrayList<>();
    private final List<Button> p1StationBtns = new ArrayList<>();
    private final List<Button> p1MiddleBtns = new ArrayList<>();
    private final List<Button> p1RightBtns = new ArrayList<>();
    private final List<Button> p2StationBtns = new ArrayList<>();
    private final List<Button> presetBtns = new ArrayList<>();

    private Button p1StationPrev;
    private Button p1StationNext;
    private Button p1MiddlePrev;
    private Button p1MiddleNext;
    private Button p1RightPrev;
    private Button p1RightNext;
    private Button p2StationPrev;
    private Button p2StationNext;
    private Button presetPrevBtn;
    private Button presetNextBtn;

    public BroadcastHostScreen(BroadcastHostOpenPacket packet) {
        super(Component.literal("广播主机"));
        this.hostPos = packet.hostPos();
        this.speakers = new ArrayList<>(packet.speakers());
        this.remoteAudioUrl = packet.remoteAudioUrl();
        this.canConfigureRemoteAudio = packet.canConfigureRemoteAudio();
        this.hostStationId = packet.hostStationId() == null ? "" : packet.hostStationId();
        this.hostChineseName = packet.hostChineseName() == null ? "" : packet.hostChineseName();
        this.savedHostStationId = this.hostStationId;
        this.savedHostChineseName = this.hostChineseName;
        this.savedRemoteAudioUrl = this.remoteAudioUrl == null ? "" : this.remoteAudioUrl;
        this.savedSelectedStations.addAll(packet.selectedStations());
        this.savedSelectedPresetToken = packet.selectedPresetToken() == null ? "" : packet.selectedPresetToken();
        this.selectedStationsPage2.addAll(packet.selectedStations());
        this.selectedPresetToken = this.savedSelectedPresetToken;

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

    public static void receiveHostConfig(BroadcastHostConfigDataPacket packet) {
        if (Minecraft.getInstance().screen instanceof BroadcastHostScreen screen)
            screen.applyHostConfig(packet);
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
        this.presetBtns.clear();

        int topY = 16;
        this.suppressHostResponders = true;

        this.hostStationIdBox = new EditBox(this.font, 85, topY, 100, 20, Component.literal("站点编号"));
        this.hostStationIdBox.setMaxLength(64);
        this.hostStationIdBox.setValue(this.hostStationId);
        this.hostStationIdBox.setResponder(value -> onHostConfigEdited());
        this.addRenderableWidget(this.hostStationIdBox);

        this.hostChineseNameBox = new EditBox(this.font, 225, topY, 100, 20, Component.literal("中文名称"));
        this.hostChineseNameBox.setMaxLength(64);
        this.hostChineseNameBox.setValue(this.hostChineseName);
        this.hostChineseNameBox.setResponder(value -> onHostConfigEdited());
        this.addRenderableWidget(this.hostChineseNameBox);

        this.saveConfigBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("保存配置"), btn -> saveHostConfig())
            .bounds(335, topY, 70, 20).build(TerminalButton::new));

        this.suppressHostResponders = false;

        int tabY = topY + 28;
        int tabWidth = 72;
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
        refreshWidgets();

        if (!this.autoSynced && this.canConfigureRemoteAudio && !this.remoteAudioUrl.isEmpty() && this.audioTokens.isEmpty()) {
            this.autoSynced = true;
            refreshAudioIndex();
        }
    }

    private void initPage1(int y, int height) {
        int w = (this.width - 60) / 3;
        int x1 = 20;
        int x2 = x1 + w + 10;
        int x3 = x2 + w + 10;

        for (int i = 0; i < PAGE_SIZE; i++) {
            final int row = i;
            Button stationBtn = TerminalButton.builder(Component.empty(), b -> selectP1Station(row))
                .bounds(x1 + 8, y + 24 + i * 22, w - 16, 20).build(TerminalButton::new);
            Button middleBtn = TerminalButton.builder(Component.empty(), b -> unbindP1Speaker(row))
                .bounds(x2 + 8, y + 24 + i * 22, w - 16, 20).build(TerminalButton::new);
            Button rightBtn = TerminalButton.builder(Component.empty(), b -> bindP1Speaker(row))
                .bounds(x3 + 8, y + 24 + i * 22, w - 16, 20).build(TerminalButton::new);
            this.p1StationBtns.add(stationBtn);
            this.p1MiddleBtns.add(middleBtn);
            this.p1RightBtns.add(rightBtn);
            this.addRenderableWidget(stationBtn);
            this.addRenderableWidget(middleBtn);
            this.addRenderableWidget(rightBtn);
        }

        this.p1StationPrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.p1StationPage--; refreshWidgets(); })
            .bounds(x1 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1StationNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.p1StationPage++; refreshWidgets(); })
            .bounds(x1 + w - 32, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1MiddlePrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.p1MiddlePage--; refreshWidgets(); })
            .bounds(x2 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1MiddleNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.p1MiddlePage++; refreshWidgets(); })
            .bounds(x2 + w - 32, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1RightPrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.p1RightPage--; refreshWidgets(); })
            .bounds(x3 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p1RightNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.p1RightPage++; refreshWidgets(); })
            .bounds(x3 + w - 32, y + height - 26, 24, 20).build(TerminalButton::new));
    }

    private void initPage2(int y, int height) {
        int leftW = 150;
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
        this.p2StationPrev = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.p2StationPage--; refreshWidgets(); })
            .bounds(x1 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.p2StationNext = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.p2StationPage++; refreshWidgets(); })
            .bounds(x1 + leftW - 32, y + height - 26, 24, 20).build(TerminalButton::new));

        int audioY = y + 48;
        this.audioUrlBox = new EditBox(this.font, x2 + 8, audioY, rightW - 80, 20, Component.literal("音频服务地址"));
        this.audioUrlBox.setMaxLength(512);
        this.audioUrlBox.setValue(this.remoteAudioUrl);
        this.audioUrlBox.setEditable(this.canConfigureRemoteAudio);
        if (!this.canConfigureRemoteAudio)
            this.audioUrlBox.setTooltip(Tooltip.create(Component.literal("需 OP 2 级以上权限才能同步远端音频库")));
        this.addRenderableWidget(this.audioUrlBox);

        this.syncButton = this.addRenderableWidget(TerminalButton.builder(Component.literal("同步"), btn -> refreshAudioIndex())
            .bounds(x2 + rightW - 68, audioY, 60, 20).build(TerminalButton::new));

        int listY = audioY + 34;
        this.presetPrevBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.presetPage--; refreshWidgets(); })
            .bounds(x2 + 8, listY + PRESET_PAGE_SIZE * 12 + 4, 24, 20).build(TerminalButton::new));
        this.presetNextBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.presetPage++; refreshWidgets(); })
            .bounds(x2 + rightW - 32, listY + PRESET_PAGE_SIZE * 12 + 4, 24, 20).build(TerminalButton::new));

        int controlY = y + height - 34;
        this.playBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("▶ 即点即播"), btn -> play())
            .bounds(x2 + 8, controlY, rightW / 2 - 12, 24).build(TerminalButton::new));
        this.stopBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("■ 停止播放"), btn -> stopPlay())
            .bounds(x2 + rightW / 2 + 4, controlY, rightW / 2 - 12, 24).build(TerminalButton::new));
    }

    public static BroadcastHostOpenPacket.SpeakerEntry hoveredSpeaker = null;

    @Override
    public void onClose() {
        flushHostConfigSave(false);
        hoveredSpeaker = null;
        super.onClose();
    }

    private void onHostConfigEdited() {
        if (this.suppressHostResponders)
            return;
        flushHostConfigSave(false);
    }

    private void switchTab(Tab tab) {
        this.currentTab = tab;
        refreshWidgets();
    }

    private void saveHostConfig() {
        flushHostConfigSave(true);
    }

    private void flushHostConfigSave(boolean manual) {
        if (this.hostStationIdBox == null || this.hostChineseNameBox == null)
            return;
        String stationId = this.hostStationIdBox.getValue().trim();
        String chineseName = this.hostChineseNameBox.getValue().trim();
        String sourceUrl = currentAudioSourceUrl();
        String selectedPreset = this.selectedPresetToken == null ? "" : this.selectedPresetToken;
        if (stationId.equals(this.savedHostStationId)
            && chineseName.equals(this.savedHostChineseName)
            && sourceUrl.equals(this.savedRemoteAudioUrl)
            && this.savedSelectedStations.equals(this.selectedStationsPage2)
            && selectedPreset.equals(this.savedSelectedPresetToken))
            return;

        this.hostStationId = stationId;
        this.hostChineseName = chineseName;
        this.selectedStationPage1 = "";
        
        final String lowerHostId = this.hostStationId.toLowerCase(java.util.Locale.ROOT);
        this.selectedStationsPage2.removeIf(station -> !station.toLowerCase(java.util.Locale.ROOT).contains(lowerHostId));
        
        this.status = manual ? "正在保存配置..." : "正在自动保存配置...";
        PacketDistributor.sendToServer(new BroadcastHostUpdateConfigPacket(
            this.hostPos,
            this.hostStationId,
            this.hostChineseName,
            sourceUrl,
            List.copyOf(this.selectedStationsPage2),
            selectedPreset));
        refreshWidgets();
    }

    private void applyHostConfig(BroadcastHostConfigDataPacket packet) {
        if (!this.hostPos.equals(packet.hostPos()))
            return;
        this.hostStationId = packet.stationId() == null ? "" : packet.stationId();
        this.hostChineseName = packet.chineseName() == null ? "" : packet.chineseName();
        this.savedHostStationId = this.hostStationId;
        this.savedHostChineseName = this.hostChineseName;
        this.savedRemoteAudioUrl = packet.sourceUrl() == null ? "" : packet.sourceUrl();
        this.savedSelectedStations.clear();
        this.savedSelectedStations.addAll(packet.selectedStations());
        this.savedSelectedPresetToken = packet.selectedPresetToken() == null ? "" : packet.selectedPresetToken();
        this.selectedStationsPage2.clear();
        this.selectedStationsPage2.addAll(packet.selectedStations());
        this.selectedPresetToken = this.savedSelectedPresetToken;
        this.suppressHostResponders = true;
        if (this.hostStationIdBox != null && !this.hostStationIdBox.isFocused())
            this.hostStationIdBox.setValue(this.hostStationId);
        if (this.hostChineseNameBox != null && !this.hostChineseNameBox.isFocused())
            this.hostChineseNameBox.setValue(this.hostChineseName);
        if (this.audioUrlBox != null && !this.audioUrlBox.isFocused())
            this.audioUrlBox.setValue(this.savedRemoteAudioUrl);
        this.suppressHostResponders = false;
        this.status = packet.notice();
        refreshWidgets();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.currentTab == Tab.TOPOLOGY) {
            this.topologyScroll -= (int) (scrollY * 10);
            this.topologyScroll = Math.max(0, this.topologyScroll);
            return true;
        } else if (this.currentTab == Tab.TRAIN_STATUS) {
            this.trainStatusScroll -= (int) (scrollY * 10);
            this.trainStatusScroll = Math.max(0, this.trainStatusScroll);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.currentTab == Tab.PLAYBACK) {
            int y = 72;
            int leftW = 150;
            int x1 = 20;
            int x2 = x1 + leftW + 16;
            int rightW = this.width - x2 - 20;
            int audioY = y + 48;
            int listY = audioY + 34;

            if (mouseX >= x2 + 8 && mouseX <= x2 + rightW - 8 && mouseY >= listY && mouseY < listY + PRESET_PAGE_SIZE * 12) {
                int row = ((int) mouseY - listY) / 12;
                selectPreset(row);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        gui.fill(0, 0, this.width, this.height, SCREEN_BG);

        gui.drawString(this.font, "广播主机", 20, 22, TEXT_MAIN, false);
        gui.drawString(this.font, "编号:", 55, 22, TEXT_DIM, false);
        gui.drawString(this.font, "名称:", 195, 22, TEXT_DIM, false);

        this.hostStationIdBox.render(gui, mouseX, mouseY, partialTick);
        this.hostChineseNameBox.render(gui, mouseX, mouseY, partialTick);
        this.saveConfigBtn.render(gui, mouseX, mouseY, partialTick);

        for (Button btn : this.tabButtons)
            btn.render(gui, mouseX, mouseY, partialTick);

        int contentY = 72;
        int contentHeight = this.height - contentY - 24;
        switch (this.currentTab) {
            case ALLOCATION -> renderPage1(gui, contentY, contentHeight, mouseX, mouseY, partialTick);
            case PLAYBACK -> renderPage2(gui, contentY, contentHeight, mouseX, mouseY, partialTick);
            case TOPOLOGY -> renderTopologyPage(gui, contentY, contentHeight, mouseX, mouseY);
            case TRAIN_STATUS -> renderTrainStatusPage(gui, contentY, contentHeight);
        }

        if (!this.status.isEmpty()) {
            int color = this.status.contains("失败") || this.status.contains("没有") ? TEXT_ERROR
                : this.status.contains("保存") || this.status.contains("同步") ? TEXT_WARN
                : TEXT_GREEN;
            gui.drawString(this.font, this.status, 20, this.height - 18, color, false);
        }
    }

    private void renderPage1(GuiGraphics gui, int y, int height, int mouseX, int mouseY, float partialTick) {
        int w = (this.width - 60) / 3;
        int x1 = 20;
        int x2 = x1 + w + 10;
        int x3 = x2 + w + 10;

        drawPanel(gui, x1, y, w, height);
        drawPanel(gui, x2, y, w, height);
        drawPanel(gui, x3, y, w, height);

        gui.drawString(this.font, "匹配的列车站", x1 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, "当前绑定", x2 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, "可选音箱", x3 + 8, y + 8, TEXT_MAIN, false);

        renderButtons(gui, this.p1StationBtns, mouseX, mouseY, partialTick);
        renderButtons(gui, this.p1MiddleBtns, mouseX, mouseY, partialTick);
        renderButtons(gui, this.p1RightBtns, mouseX, mouseY, partialTick);
        this.p1StationPrev.render(gui, mouseX, mouseY, partialTick);
        this.p1StationNext.render(gui, mouseX, mouseY, partialTick);
        this.p1MiddlePrev.render(gui, mouseX, mouseY, partialTick);
        this.p1MiddleNext.render(gui, mouseX, mouseY, partialTick);
        this.p1RightPrev.render(gui, mouseX, mouseY, partialTick);
        this.p1RightNext.render(gui, mouseX, mouseY, partialTick);
    }

    private void renderPage2(GuiGraphics gui, int y, int height, int mouseX, int mouseY, float partialTick) {
        int leftW = 150;
        int x1 = 20;
        int x2 = x1 + leftW + 16;
        int rightW = this.width - x2 - 20;

        drawPanel(gui, x1, y, leftW, height);
        drawPanel(gui, x2, y, rightW, height);

        gui.drawString(this.font, "播放区域", x1 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, "当前范围: " + selectedStationsSummary(), x2 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, "覆盖音箱: " + selectedSpeakerCount() + " 个", x2 + 8, y + 24, TEXT_GREEN, false);
        gui.drawString(this.font, "presets 音频库", x2 + 8, y + 56, TEXT_MAIN, false);
        gui.drawString(this.font, "库版本: " + (this.audioVersion.isEmpty() ? "未同步" : this.audioVersion), x2 + 110, y + 56, TEXT_DIM, false);

        renderButtons(gui, this.p2StationBtns, mouseX, mouseY, partialTick);

        // 渲染 preset 文件列表
        int listY = y + 82;
        int start = this.presetPage * PRESET_PAGE_SIZE;
        for (int i = 0; i < PRESET_PAGE_SIZE; i++) {
            int index = start + i;
            if (index >= this.presetTokens.size()) break;
            String token = this.presetTokens.get(index);
            int rowY = listY + i * 12;
            
            boolean hovered = mouseX >= x2 + 8 && mouseX <= x2 + rightW - 8 && mouseY >= rowY && mouseY < rowY + 12;
            boolean selected = token.equals(currentPresetToken());

            if (selected) {
                gui.fill(x2 + 8, rowY, x2 + rightW - 8, rowY + 12, 0x40E0A040); // 选中高亮
            } else if (hovered) {
                gui.fill(x2 + 8, rowY, x2 + rightW - 8, rowY + 12, 0x408A8F9A); // 悬停高亮
            }

            gui.drawString(this.font, (selected ? "▶ " : "  ") + token + ".wav", x2 + 12, rowY + 2, selected ? TEXT_WARN : TEXT_MAIN, false);
        }

        this.p2StationPrev.render(gui, mouseX, mouseY, partialTick);
        this.p2StationNext.render(gui, mouseX, mouseY, partialTick);
        this.audioUrlBox.render(gui, mouseX, mouseY, partialTick);
        this.syncButton.render(gui, mouseX, mouseY, partialTick);
        this.presetPrevBtn.render(gui, mouseX, mouseY, partialTick);
        this.presetNextBtn.render(gui, mouseX, mouseY, partialTick);
        this.playBtn.render(gui, mouseX, mouseY, partialTick);
        this.stopBtn.render(gui, mouseX, mouseY, partialTick);

        if (AnnouncementSequencer.isPlaying()) {
            float progress = AnnouncementSequencer.getProgress();
            String currentToken = AnnouncementSequencer.getCurrentToken();
            int controlY = y + height - 34;
            int barY = controlY - 10;
            
            String displayTxt = currentToken.isEmpty() ? "正在播放" : "正在播放: " + currentToken;
            gui.drawString(this.font, displayTxt, x2 + 8, barY - 12, TEXT_GREEN, false);

            gui.fill(x2 + 8, barY, x2 + rightW - 8, barY + 4, 0xFF1E222B);
            if (progress >= 0.0F) {
                gui.fill(x2 + 8, barY, x2 + 8 + (int)((rightW - 16) * progress), barY + 4, 0xFFE0A040);
            } else {
                long time = net.minecraft.Util.getMillis();
                int offset = (int) ((time / 10L) % (rightW - 16));
                int w = 20;
                int startX = x2 + 8 + offset;
                if (startX + w > x2 + rightW - 8) {
                    gui.fill(startX, barY, x2 + rightW - 8, barY + 4, 0xFFE0A040);
                    gui.fill(x2 + 8, barY, x2 + 8 + (startX + w - (x2 + rightW - 8)), barY + 4, 0xFFE0A040);
                } else {
                    gui.fill(startX, barY, startX + w, barY + 4, 0xFFE0A040);
                }
            }
        }
    }

    private void renderTopologyPage(GuiGraphics gui, int y, int height, int mouseX, int mouseY) {
        drawPanel(gui, 20, y, this.width - 40, height);
        gui.enableScissor(22, y + 2, this.width - 22, y + height - 2);

        int rowY = y + 10 - this.topologyScroll;
        gui.drawString(this.font, "网络拓补图", 30, rowY, TEXT_WARN, false);
        rowY += 20;

        hoveredSpeaker = null;

        List<String> stations = getFilteredStations();
        if (stations.isEmpty()) {
            gui.drawString(this.font, "当前无匹配站点", 30, rowY, TEXT_DIM, false);
        } else {
            for (String station : stations) {
                gui.drawString(this.font, "▼ 站点: " + station, 30, rowY, TEXT_GREEN, false);
                rowY += 16;
                
                boolean hasSpeaker = false;
                for (BroadcastHostOpenPacket.SpeakerEntry speaker : this.speakers) {
                    if (containsIgnoreCase(speaker.stations(), station)) {
                        hasSpeaker = true;
                        String name = speaker.customName() != null && !speaker.customName().isBlank() ? " - " + speaker.customName() : "";
                        int dx = speaker.maxCorner().getX() - speaker.minCorner().getX() + 1;
                        int dy = speaker.maxCorner().getY() - speaker.minCorner().getY() + 1;
                        int dz = speaker.maxCorner().getZ() - speaker.minCorner().getZ() + 1;
                        String text = String.format("  └─ 音箱 [%d, %d, %d]%s (范围: %dx%dx%d)", 
                            speaker.pos().getX(), speaker.pos().getY(), speaker.pos().getZ(), name, dx, dy, dz);
                        
                        boolean hovered = mouseX >= 30 && mouseX <= 30 + this.font.width(text) && mouseY >= rowY && mouseY < rowY + 14;
                        if (hovered && mouseY >= y && mouseY < y + height) {
                            hoveredSpeaker = speaker;
                            gui.drawString(this.font, text, 30, rowY, TEXT_WARN, false);
                        } else {
                            gui.drawString(this.font, text, 30, rowY, TEXT_MAIN, false);
                        }
                        
                        rowY += 14;
                    }
                }
                if (!hasSpeaker) {
                    gui.drawString(this.font, "  └─ (无绑定音箱)", 30, rowY, TEXT_DIM, false);
                    rowY += 14;
                }
                rowY += 6;
            }
        }

        gui.disableScissor();
        
        // 限制最大滚动高度
        int contentHeight = rowY + this.topologyScroll - y;
        int maxScroll = Math.max(0, contentHeight - height + 20);
        this.topologyScroll = Math.min(this.topologyScroll, maxScroll);
    }

    private void renderTrainStatusPage(GuiGraphics gui, int y, int height) {
        drawPanel(gui, 20, y, this.width - 40, height);
        gui.enableScissor(22, y + 2, this.width - 22, y + height - 2);

        int rowY = y + 10 - this.trainStatusScroll;
        gui.drawString(this.font, "各站点列车运行状态", 30, rowY, TEXT_MAIN, false);
        gui.drawString(this.font, "后续会在这里列出当前筛选站点的进站、待发、晚点和通过状态。", 30, rowY + 20, TEXT_DIM, false);
        rowY += 50;

        List<String> stations = getFilteredStations();
        if (stations.isEmpty()) {
            gui.drawString(this.font, "当前无匹配站点", 30, rowY, TEXT_DIM, false);
            rowY += 16;
        } else {
            for (String station : stations) {
                gui.drawString(this.font, "▶ " + station, 30, rowY, TEXT_MAIN, false);
                gui.drawString(this.font, "暂无列车数据 (Create API 待接入)", 150, rowY, TEXT_DIM, false);
                rowY += 16;
            }
        }

        gui.disableScissor();

        int contentHeight = rowY + this.trainStatusScroll - y;
        int maxScroll = Math.max(0, contentHeight - height + 20);
        this.trainStatusScroll = Math.min(this.trainStatusScroll, maxScroll);
    }

    private static void renderButtons(GuiGraphics gui, List<Button> buttons, int mouseX, int mouseY, float partialTick) {
        for (Button button : buttons)
            button.render(gui, mouseX, mouseY, partialTick);
    }

    private void drawPanel(GuiGraphics gui, int x, int y, int width, int height) {
        gui.fill(x, y, x + width, y + height, PANEL_BG);
        gui.fill(x, y, x + width, y + 1, PANEL_BORDER);
        gui.fill(x, y + height - 1, x + width, y + height, PANEL_BORDER);
        gui.fill(x, y, x + 1, y + height, PANEL_BORDER);
        gui.fill(x + width - 1, y, x + width, y + height, PANEL_BORDER);
    }

    private void refreshWidgets() {
        boolean isP1 = this.currentTab == Tab.ALLOCATION;
        boolean isP2 = this.currentTab == Tab.PLAYBACK;

        for (Button button : this.tabButtons)
            button.active = true;
        this.tabButtons.get(this.currentTab.ordinal()).active = false;

        this.p1StationBtns.forEach(button -> button.visible = false);
        this.p1MiddleBtns.forEach(button -> button.visible = false);
        this.p1RightBtns.forEach(button -> button.visible = false);
        this.p2StationBtns.forEach(button -> button.visible = false);
        this.presetBtns.forEach(button -> button.visible = false);

        this.p1StationPrev.visible = this.p1StationNext.visible = false;
        this.p1MiddlePrev.visible = this.p1MiddleNext.visible = false;
        this.p1RightPrev.visible = this.p1RightNext.visible = false;
        this.p2StationPrev.visible = this.p2StationNext.visible = false;
        this.presetPrevBtn.visible = this.presetNextBtn.visible = false;
        this.audioUrlBox.visible = this.syncButton.visible = false;
        this.playBtn.visible = this.stopBtn.visible = false;

        List<String> stations = getFilteredStations();
        if (!stations.contains(this.selectedStationPage1))
            this.selectedStationPage1 = "";
        // 不要在这里清理 selectedStationsPage2，因为过滤列表变化不代表用户的选择要被强制清除

        if (isP1) {
            this.p1StationPage = clampPage(this.p1StationPage, stations.size(), PAGE_SIZE);
            applyTextPage(this.p1StationBtns, stations, this.p1StationPage, PAGE_SIZE,
                station -> Component.literal((station.equals(this.selectedStationPage1) ? ">> " : "   ") + station));
            setPager(this.p1StationPrev, this.p1StationNext, this.p1StationPage, stations.size(), PAGE_SIZE);

            List<BroadcastHostOpenPacket.SpeakerEntry> bound = this.speakers.stream()
                .filter(speaker -> !this.selectedStationPage1.isEmpty() && containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
                .toList();
            this.p1MiddlePage = clampPage(this.p1MiddlePage, bound.size(), PAGE_SIZE);
            applySpeakerPage(this.p1MiddleBtns, bound, this.p1MiddlePage, false);
            setPager(this.p1MiddlePrev, this.p1MiddleNext, this.p1MiddlePage, bound.size(), PAGE_SIZE);

            List<BroadcastHostOpenPacket.SpeakerEntry> unbound = this.speakers.stream()
                .filter(speaker -> this.selectedStationPage1.isEmpty() || !containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
                .toList();
            this.p1RightPage = clampPage(this.p1RightPage, unbound.size(), PAGE_SIZE);
            applySpeakerPage(this.p1RightBtns, unbound, this.p1RightPage, true);
            setPager(this.p1RightPrev, this.p1RightNext, this.p1RightPage, unbound.size(), PAGE_SIZE);
        }

        if (isP2) {
            this.p2StationPage = clampPage(this.p2StationPage, stations.size(), PAGE_SIZE);
            applyTextPage(this.p2StationBtns, stations, this.p2StationPage, PAGE_SIZE,
                station -> Component.literal((this.selectedStationsPage2.contains(station) ? "[x] " : "[ ] ") + station));
            setPager(this.p2StationPrev, this.p2StationNext, this.p2StationPage, stations.size(), PAGE_SIZE);

            this.audioUrlBox.visible = true;
            this.syncButton.visible = true;
            this.playBtn.visible = true;
            this.stopBtn.visible = true;

            this.presetTokens = lookupPresets(this.audioTokens);
            ensureSelectedPreset();
            this.presetPage = clampPage(this.presetPage, this.presetTokens.size(), PRESET_PAGE_SIZE);
            setPager(this.presetPrevBtn, this.presetNextBtn, this.presetPage, this.presetTokens.size(), PRESET_PAGE_SIZE);
        }
    }

    private void applySpeakerPage(List<Button> buttons, List<BroadcastHostOpenPacket.SpeakerEntry> speakers, int page, boolean bind) {
        int start = page * PAGE_SIZE;
        for (int i = 0; i < buttons.size(); i++) {
            Button button = buttons.get(i);
            button.visible = true;
            int index = start + i;
            if (index < speakers.size() && !this.selectedStationPage1.isEmpty()) {
                BroadcastHostOpenPacket.SpeakerEntry speaker = speakers.get(index);
                button.setMessage(Component.literal((bind ? "[+] " : "[-] ") + displaySpeakerName(speaker)));
                button.active = true;
            } else {
                button.setMessage(Component.empty());
                button.active = false;
            }
        }
    }

    private void applyTextPage(List<Button> buttons, List<String> values, int page, int pageSize,
                               java.util.function.Function<String, Component> messageFactory) {
        int start = page * pageSize;
        for (int i = 0; i < buttons.size(); i++) {
            Button button = buttons.get(i);
            button.visible = true;
            int index = start + i;
            if (index < values.size()) {
                button.setMessage(messageFactory.apply(values.get(index)));
                button.active = true;
            } else {
                button.setMessage(Component.empty());
                button.active = false;
            }
        }
    }

    private static void setPager(Button prev, Button next, int page, int total, int pageSize) {
        prev.visible = true;
        next.visible = true;
        prev.active = page > 0;
        next.active = (page + 1) * pageSize < total;
    }

    private static int clampPage(int page, int total, int pageSize) {
        if (total <= 0)
            return 0;
        return Math.max(0, Math.min(page, (total - 1) / pageSize));
    }

    private List<String> getFilteredStations() {
        String filter = this.hostStationIdBox != null ? this.hostStationIdBox.getValue().trim() : this.hostStationId;
        if (filter.isEmpty())
            return List.of();
        String lowerFilter = filter.toLowerCase(java.util.Locale.ROOT);
        return this.allCreateStations.stream()
            .filter(station -> station.toLowerCase(java.util.Locale.ROOT).contains(lowerFilter))
            .toList();
    }

    private void selectP1Station(int row) {
        List<String> stations = getFilteredStations();
        int index = this.p1StationPage * PAGE_SIZE + row;
        if (index < stations.size()) {
            this.selectedStationPage1 = stations.get(index);
            this.p1MiddlePage = 0;
            this.p1RightPage = 0;
            refreshWidgets();
        }
    }

    private void unbindP1Speaker(int row) {
        if (this.selectedStationPage1.isEmpty())
            return;
        List<BroadcastHostOpenPacket.SpeakerEntry> bound = this.speakers.stream()
            .filter(speaker -> containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
            .toList();
        int index = this.p1MiddlePage * PAGE_SIZE + row;
        if (index < bound.size())
            toggleSpeakerBind(bound.get(index), false);
    }

    private void bindP1Speaker(int row) {
        if (this.selectedStationPage1.isEmpty())
            return;
        List<BroadcastHostOpenPacket.SpeakerEntry> unbound = this.speakers.stream()
            .filter(speaker -> !containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
            .toList();
        int index = this.p1RightPage * PAGE_SIZE + row;
        if (index < unbound.size())
            toggleSpeakerBind(unbound.get(index), true);
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        if (value == null) return false;
        for (String s : list) {
            if (s != null && s.equalsIgnoreCase(value)) return true;
        }
        return false;
    }

    private void toggleSpeakerBind(BroadcastHostOpenPacket.SpeakerEntry entry, boolean bind) {
        PacketDistributor.sendToServer(new BroadcastHostBindSpeakersPacket(
            this.hostPos,
            this.selectedStationPage1,
            !bind, // if bind is true, remove is false
            List.of(new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos()))));

        List<String> updatedStations = new ArrayList<>(entry.stations());
        if (bind && !containsIgnoreCase(updatedStations, this.selectedStationPage1))
            updatedStations.add(this.selectedStationPage1);
        if (!bind)
            updatedStations.removeIf(s -> s.equalsIgnoreCase(this.selectedStationPage1));

        int replaceIndex = this.speakers.indexOf(entry);
        if (replaceIndex >= 0) {
            this.speakers.set(replaceIndex, new BroadcastHostOpenPacket.SpeakerEntry(
                entry.dimension(), entry.pos(), entry.customName(), updatedStations, entry.minCorner(), entry.maxCorner()));
        }
        refreshWidgets();
    }

    private void toggleP2Station(int row) {
        List<String> stations = getFilteredStations();
        int index = this.p2StationPage * PAGE_SIZE + row;
        if (index < stations.size()) {
            String station = stations.get(index);
            if (!this.selectedStationsPage2.add(station))
                this.selectedStationsPage2.remove(station);
            flushHostConfigSave(false);
            refreshWidgets();
        }
    }

    private void selectPreset(int row) {
        int index = this.presetPage * PRESET_PAGE_SIZE + row;
        if (index < this.presetTokens.size()) {
            this.selectedPresetToken = this.presetTokens.get(index);
            flushHostConfigSave(false);
            refreshWidgets();
        }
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
        this.status = "正在同步音频库...";
        PacketDistributor.sendToServer(new BroadcastHostAudioIndexRequestPacket(this.hostPos, url));
    }

    private void play() {
        if (this.selectedStationsPage2.isEmpty()) {
            this.status = "请先选择播放区域";
            return;
        }
        String preset = currentPresetToken();
        if (preset.isEmpty()) {
            this.status = "请先在文件列表中选择 preset 音频";
            return;
        }

        List<BroadcastHostPlayPacket.SpeakerTarget> targets = new ArrayList<>();
        for (BroadcastHostOpenPacket.SpeakerEntry entry : this.speakers) {
            for (String station : this.selectedStationsPage2) {
                if (containsIgnoreCase(entry.stations(), station)) {
                    targets.add(new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos()));
                    break;
                }
            }
        }

        PacketDistributor.sendToServer(new BroadcastHostPlayPacket(
            this.hostPos,
            List.copyOf(this.selectedStationsPage2),
            preset,
            targets));

        this.status = targets.isEmpty()
            ? "当前选区无音箱，已请求主机本地试听: " + preset
            : "▶ 正在请求播放: " + preset;
    }

    private void stopPlay() {
        AnnouncementSequencer.stop();
        this.status = "■ 播放已停止";
    }

    private void applyAudioIndex(BroadcastHostAudioIndexDataPacket packet) {
        if (!this.hostPos.equals(packet.hostPos()))
            return;
        this.status = packet.notice();
        this.audioVersion = packet.version();
        if (packet.success()) {
            this.audioTokens = packet.categorizedTokens();
            if (this.audioUrlBox != null)
                this.audioUrlBox.setValue(packet.sourceUrl());
            ensureSelectedPreset();
            flushHostConfigSave(false);
            if (!this.presetTokens.isEmpty())
                this.status = "已识别 " + this.presetTokens.size() + " 个 preset 音频";
        } else {
            this.audioTokens = Map.of();
            this.selectedPresetToken = "";
        }
        refreshWidgets();
    }

    private void ensureSelectedPreset() {
        this.presetTokens = lookupPresets(this.audioTokens);
        if (this.presetTokens.isEmpty()) {
            return;
        }
        if (this.selectedPresetToken.isEmpty() || !this.presetTokens.contains(this.selectedPresetToken)) {
            this.selectedPresetToken = this.presetTokens.contains(this.savedSelectedPresetToken) 
                ? this.savedSelectedPresetToken 
                : this.presetTokens.get(0);
        }
    }

    private String currentPresetToken() {
        ensureSelectedPreset();
        return this.selectedPresetToken;
    }

    private int selectedSpeakerCount() {
        int count = 0;
        for (BroadcastHostOpenPacket.SpeakerEntry entry : this.speakers) {
            for (String station : this.selectedStationsPage2) {
                if (containsIgnoreCase(entry.stations(), station)) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    private String selectedStationsSummary() {
        if (this.selectedStationsPage2.isEmpty())
            return "未选择";
        if (this.selectedStationsPage2.size() <= 3)
            return String.join(", ", this.selectedStationsPage2);
        return this.selectedStationsPage2.size() + " 个站点";
    }

    private String displaySpeakerName(BroadcastHostOpenPacket.SpeakerEntry speaker) {
        return speaker.customName() != null && !speaker.customName().isBlank()
            ? speaker.customName()
            : speaker.pos().toShortString();
    }

    private String currentAudioSourceUrl() {
        if (this.audioUrlBox != null)
            return this.audioUrlBox.getValue().trim();
        return this.savedRemoteAudioUrl == null ? "" : this.savedRemoteAudioUrl.trim();
    }

    private static List<String> lookupPresets(Map<String, List<String>> categorizedTokens) {
        for (Map.Entry<String, List<String>> entry : categorizedTokens.entrySet()) {
            if ("presets".equalsIgnoreCase(entry.getKey()) || "preset".equalsIgnoreCase(entry.getKey()))
                return entry.getValue().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        return List.of();
    }

    private static List<String> paginate(List<String> values, int page, int size) {
        int from = Math.min(page * size, values.size());
        int to = Math.min(from + size, values.size());
        return values.subList(from, to);
    }

    public String getTemplateValue() { return ""; }
    public void setTemplateValue(String value) {}
    public void setStatus(String status) { this.status = status == null ? "" : status; }
    protected void saveTemplate() { this.status = "此功能已废弃"; }
    public static String eventName(Object ignored) { return "预设音频"; }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
