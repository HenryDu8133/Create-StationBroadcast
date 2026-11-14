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
import com.trainbroadcast.network.BroadcastHostOpenPacket;
import com.trainbroadcast.network.BroadcastHostPlayPacket;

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

    private static final int PAGE_SIZE = 5;
    private static final int STATION_PAGE_SIZE = 8;
    private static final int SCREEN_BG = 0xFF081018;
    private static final int PANEL_BG = 0xFF0D1822;
    private static final int PANEL_BORDER = 0xFF233848;
    private static final int TEXT_DIM = 0x9FB1C0;
    private static final int TEXT_MAIN = 0xF2F7FB;
    private static final int TEXT_ACCENT = 0x7ED7FF;
    private static final int TEXT_WARN = 0xFFD37E;
    private static final int TEXT_GREEN = 0x7EFF8E;

    private final BlockPos hostPos;
    private final List<BroadcastHostOpenPacket.SpeakerEntry> speakers;
    private final List<String> createStations;
    private final String remoteAudioUrl;
    private final boolean canConfigureRemoteAudio;

    private Map<String, List<String>> audioTokens = Map.of();
    private List<String> presetTokens = List.of();

    private int speakerPage;
    private int stationPage;
    private int presetIndex;
    private String selectedStation = "";

    private final List<Button> stationRows = new ArrayList<>();
    private final List<Button> speakerRows = new ArrayList<>();
    private EditBox audioUrlBox;
    
    private Button prevStationBtn;
    private Button nextStationBtn;
    private Button prevSpeakerBtn;
    private Button nextSpeakerBtn;
    private Button prevPresetBtn;
    private Button nextPresetBtn;
    private Button syncButton;
    private Button playBtn;
    private Button stopBtn;

    private String audioVersion = "";
    private String status = "";
    private String legacyTemplateValue = "";

    public BroadcastHostScreen(BroadcastHostOpenPacket packet) {
        super(Component.literal("广播主机 - 站务台"));
        this.hostPos = packet.hostPos();
        this.speakers = new ArrayList<>(packet.speakers());
        this.remoteAudioUrl = packet.remoteAudioUrl();
        this.canConfigureRemoteAudio = packet.canConfigureRemoteAudio();

        LinkedHashSet<String> stations = new LinkedHashSet<>(packet.createStations());
        if (stations.isEmpty()) {
            packet.speakers().stream()
                .flatMap(entry -> entry.stations().stream())
                .sorted(Comparator.naturalOrder())
                .forEach(stations::add);
        }
        this.createStations = new ArrayList<>(stations);
        if (!this.createStations.isEmpty()) {
            this.selectedStation = this.createStations.get(0);
        }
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
        this.stationRows.clear();
        this.speakerRows.clear();

        int leftX = 20;
        int topY = 24;
        int gap = 16;
        int panelHeight = this.height - 48;
        int leftWidth = 140;
        int rightX = leftX + leftWidth + gap;
        int rightWidth = this.width - rightX - 20;

        // Left Panel: Stations
        int listTop = topY + 30;
        for (int row = 0; row < STATION_PAGE_SIZE; row++) {
            final int rowIndex = row;
            Button button = TerminalButton.builder(Component.empty(), btn -> selectStation(rowIndex))
                .bounds(leftX + 8, listTop + row * 22, leftWidth - 16, 20)
                .build(TerminalButton::new);
            this.stationRows.add(button);
            this.addRenderableWidget(button);
        }
        int pageY = listTop + STATION_PAGE_SIZE * 22 + 4;
        this.prevStationBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), btn -> {
            this.stationPage = Math.max(0, this.stationPage - 1);
            refreshWidgets();
        }).bounds(leftX + 8, pageY, 24, 20).build(TerminalButton::new));
        this.nextStationBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), btn -> {
            this.stationPage++;
            refreshWidgets();
        }).bounds(leftX + leftWidth - 32, pageY, 24, 20).build(TerminalButton::new));

        // Right Panel: Speakers
        int speakerTop = topY + 30;
        for (int row = 0; row < PAGE_SIZE; row++) {
            final int rowIndex = row;
            Button button = TerminalButton.builder(Component.empty(), btn -> toggleSpeakerBind(rowIndex))
                .bounds(rightX + 8, speakerTop + row * 22, rightWidth - 16, 20)
                .build(TerminalButton::new);
            this.speakerRows.add(button);
            this.addRenderableWidget(button);
        }
        int spkPageY = speakerTop + PAGE_SIZE * 22 + 4;
        this.prevSpeakerBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), btn -> {
            this.speakerPage = Math.max(0, this.speakerPage - 1);
            refreshWidgets();
        }).bounds(rightX + 8, spkPageY, 24, 20).build(TerminalButton::new));
        this.nextSpeakerBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), btn -> {
            this.speakerPage++;
            refreshWidgets();
        }).bounds(rightX + rightWidth - 32, spkPageY, 24, 20).build(TerminalButton::new));

        // Right Panel: Audio Sync & Preset
        int audioY = spkPageY + 36;
        this.audioUrlBox = new EditBox(this.font, rightX + 8, audioY, rightWidth - 80, 20, Component.literal("音频服务地址"));
        this.audioUrlBox.setMaxLength(512);
        this.audioUrlBox.setValue(this.remoteAudioUrl);
        this.audioUrlBox.setEditable(this.canConfigureRemoteAudio);
        if (!this.canConfigureRemoteAudio)
            this.audioUrlBox.setTooltip(Tooltip.create(Component.literal("需 OP 2 级以上权限才能同步远端音频库")));
        this.addRenderableWidget(this.audioUrlBox);

        this.syncButton = this.addRenderableWidget(TerminalButton.builder(Component.literal("同步"), btn -> refreshAudioIndex())
            .bounds(rightX + rightWidth - 68, audioY, 60, 20).build(TerminalButton::new));

        int presetY = audioY + 30;
        this.prevPresetBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), btn -> shiftPreset(-1))
            .bounds(rightX + 8, presetY, 24, 20).build(TerminalButton::new));
        this.addRenderableWidget(TerminalButton.builder(Component.literal("当前选中: " + currentPresetToken()), btn -> {})
            .bounds(rightX + 36, presetY, rightWidth - 72, 20).build(TerminalButton::new)).active = false;
        this.nextPresetBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), btn -> shiftPreset(1))
            .bounds(rightX + rightWidth - 32, presetY, 24, 20).build(TerminalButton::new));

        int controlY = presetY + 30;
        this.playBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("▶ 即点即播"), btn -> play())
            .bounds(rightX + 8, controlY, rightWidth / 2 - 12, 24).build(TerminalButton::new));
        this.stopBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("■ 停止播放"), btn -> stopPlay())
            .bounds(rightX + rightWidth / 2 + 4, controlY, rightWidth / 2 - 12, 24).build(TerminalButton::new));

        refreshWidgets();
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.fill(0, 0, this.width, this.height, SCREEN_BG);

        int leftX = 20;
        int topY = 24;
        int gap = 16;
        int panelHeight = this.height - 48;
        int leftWidth = 140;
        int rightX = leftX + leftWidth + gap;
        int rightWidth = this.width - rightX - 20;

        drawPanel(guiGraphics, leftX, topY, leftWidth, panelHeight);
        drawPanel(guiGraphics, rightX, topY, rightWidth, panelHeight);

        guiGraphics.drawString(this.font, "列车站点", leftX + 12, topY + 10, TEXT_MAIN, false);
        guiGraphics.drawString(this.font, "音箱分配 (编组)", rightX + 12, topY + 10, TEXT_MAIN, false);
        
        guiGraphics.drawString(this.font, "音频播控", rightX + 12, topY + 158, TEXT_MAIN, false);
        String versionText = this.audioVersion.isBlank() ? "未同步" : this.audioVersion;
        guiGraphics.drawString(this.font, "库版本: " + versionText, rightX + 80, topY + 158, TEXT_DIM, false);

        if (!this.status.isEmpty())
            guiGraphics.drawString(this.font, this.status, rightX + 12, topY + panelHeight - 20, TEXT_WARN, false);

        for (Renderable renderable : this.renderables)
            renderable.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    private void drawPanel(GuiGraphics guiGraphics, int x, int y, int width, int height) {
        guiGraphics.fill(x, y, x + width, y + height, PANEL_BG);
        guiGraphics.fill(x, y, x + width, y + 1, PANEL_BORDER);
        guiGraphics.fill(x, y + height - 1, x + width, y + height, PANEL_BORDER);
        guiGraphics.fill(x, y, x + 1, y + height, PANEL_BORDER);
        guiGraphics.fill(x + width - 1, y, x + width, y + height, PANEL_BORDER);
    }

    private void refreshWidgets() {
        // Refresh Stations
        int stStart = this.stationPage * STATION_PAGE_SIZE;
        for (int i = 0; i < STATION_PAGE_SIZE; i++) {
            int idx = stStart + i;
            Button btn = this.stationRows.get(i);
            if (idx >= this.createStations.size()) {
                btn.visible = false;
                btn.active = false;
            } else {
                btn.visible = true;
                btn.active = true;
                String st = this.createStations.get(idx);
                String prefix = st.equals(this.selectedStation) ? ">> " : "   ";
                btn.setMessage(Component.literal(prefix + st));
            }
        }
        this.prevStationBtn.active = this.stationPage > 0;
        this.nextStationBtn.active = (this.stationPage + 1) * STATION_PAGE_SIZE < this.createStations.size();

        // Sort speakers: bound to selected station first
        List<BroadcastHostOpenPacket.SpeakerEntry> displaySpeakers = new ArrayList<>(this.speakers);
        displaySpeakers.sort(Comparator
            .comparing((BroadcastHostOpenPacket.SpeakerEntry e) -> !e.stations().contains(this.selectedStation))
            .thenComparing(e -> e.pos().getY())
            .thenComparing(e -> e.pos().getX()));

        int spStart = this.speakerPage * PAGE_SIZE;
        for (int i = 0; i < PAGE_SIZE; i++) {
            int idx = spStart + i;
            Button btn = this.speakerRows.get(i);
            if (idx >= displaySpeakers.size()) {
                btn.visible = false;
                btn.active = false;
            } else {
                btn.visible = true;
                btn.active = !this.selectedStation.isEmpty();
                BroadcastHostOpenPacket.SpeakerEntry entry = displaySpeakers.get(idx);
                boolean bound = entry.stations().contains(this.selectedStation);
                String mark = bound ? "[■]" : "[  ]";
                String coords = entry.pos().getX() + " " + entry.pos().getY() + " " + entry.pos().getZ();
                btn.setMessage(Component.literal(mark + " 音箱 @ " + coords));
            }
        }
        this.prevSpeakerBtn.active = this.speakerPage > 0;
        this.nextSpeakerBtn.active = (this.speakerPage + 1) * PAGE_SIZE < displaySpeakers.size();

        // Refresh Presets
        this.presetTokens = lookupPresets(this.audioTokens);
        this.presetIndex = Math.max(0, Math.min(this.presetIndex, this.presetTokens.size() - 1));
        this.prevPresetBtn.active = this.presetTokens.size() > 1;
        this.nextPresetBtn.active = this.presetTokens.size() > 1;
    }

    private void selectStation(int row) {
        int idx = this.stationPage * STATION_PAGE_SIZE + row;
        if (idx < this.createStations.size()) {
            this.selectedStation = this.createStations.get(idx);
            this.speakerPage = 0;
            refreshWidgets();
        }
    }

    private void toggleSpeakerBind(int row) {
        if (this.selectedStation.isEmpty()) return;
        List<BroadcastHostOpenPacket.SpeakerEntry> displaySpeakers = new ArrayList<>(this.speakers);
        displaySpeakers.sort(Comparator
            .comparing((BroadcastHostOpenPacket.SpeakerEntry e) -> !e.stations().contains(this.selectedStation))
            .thenComparing(e -> e.pos().getY())
            .thenComparing(e -> e.pos().getX()));

        int idx = this.speakerPage * PAGE_SIZE + row;
        if (idx >= displaySpeakers.size()) return;

        BroadcastHostOpenPacket.SpeakerEntry entry = displaySpeakers.get(idx);
        boolean isBound = entry.stations().contains(this.selectedStation);
        
        List<BroadcastHostPlayPacket.SpeakerTarget> targets = List.of(
            new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos())
        );

        // Send network packet
        PacketDistributor.sendToServer(new BroadcastHostBindSpeakersPacket(this.hostPos, this.selectedStation, isBound, targets));

        // Optimistically update UI
        List<String> newStations = new ArrayList<>(entry.stations());
        if (isBound) {
            newStations.remove(this.selectedStation);
        } else {
            newStations.add(this.selectedStation);
        }
        this.speakers.set(this.speakers.indexOf(entry),
            new BroadcastHostOpenPacket.SpeakerEntry(entry.dimension(), entry.pos(), newStations));
        
        this.status = isBound ? "已解绑该设备" : "已绑定到当前站台";
        refreshWidgets();
    }

    private void shiftPreset(int delta) {
        if (this.presetTokens.isEmpty()) return;
        int size = this.presetTokens.size();
        this.presetIndex = (this.presetIndex + delta + size) % size;
        this.init(); // Rebuild to update text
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
        if (this.selectedStation.isEmpty()) {
            this.status = "请先选择站点";
            return;
        }
        String preset = currentPresetToken();
        if (preset.isEmpty()) {
            this.status = "请先选择预设音频";
            return;
        }
        
        // Find all bound targets for this station
        List<BroadcastHostPlayPacket.SpeakerTarget> targets = new ArrayList<>();
        for (BroadcastHostOpenPacket.SpeakerEntry entry : this.speakers) {
            if (entry.stations().contains(this.selectedStation)) {
                targets.add(new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos()));
            }
        }
        if (targets.isEmpty()) {
            this.status = "当前站点没有绑定任何音箱";
            return;
        }

        PacketDistributor.sendToServer(new BroadcastHostPlayPacket(this.hostPos, this.selectedStation, preset, targets));
        this.status = "▶ 正在播放: " + preset;
    }

    private void stopPlay() {
        // Implementation for stopping sound: since we play it as a stream, we can clear the job.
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

    public String getTemplateValue() { return this.legacyTemplateValue; }
    public void setTemplateValue(String value) { this.legacyTemplateValue = value == null ? "" : value; }
    public void setStatus(String status) { this.status = status == null ? "" : status; }
    protected void saveTemplate() { this.status = "已废弃"; }
    public static String eventName(Object ignored) { return "预设音频"; }
    @Override public boolean isPauseScreen() { return false; }
}