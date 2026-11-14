package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.trainbroadcast.network.BroadcastHostAudioIndexDataPacket;
import com.trainbroadcast.network.BroadcastHostAudioIndexRequestPacket;
import com.trainbroadcast.network.BroadcastHostOpenPacket;
import com.trainbroadcast.network.BroadcastHostPlayPacket;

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

    private static final int PAGE_SIZE = 8;
    private static final int ROW_HEIGHT = 24;
    private static final int SCREEN_BG = 0xFF081018;
    private static final int PANEL_BG = 0xFF0D1822;
    private static final int PANEL_BORDER = 0xFF233848;
    private static final int TEXT_DIM = 0x9FB1C0;
    private static final int TEXT_MAIN = 0xF2F7FB;
    private static final int TEXT_ACCENT = 0x7ED7FF;

    private final BlockPos hostPos;
    private final List<BroadcastHostOpenPacket.SpeakerEntry> speakers;
    private final List<String> stations;
    private final String remoteAudioUrl;
    private final boolean canConfigureRemoteAudio;
    private final Set<String> selectedSpeakers = new HashSet<>();
    private final List<Button> speakerRows = new ArrayList<>();

    private Map<String, List<String>> audioTokens = Map.of();
    private List<String> presetTokens = List.of();

    private int page;
    private int presetIndex;
    private EditBox audioUrlBox;
    private EditBox stationBox;
    private Button previousButton;
    private Button nextButton;
    private Button syncButton;
    private Button presetButton;
    private Button presetPrevButton;
    private Button presetNextButton;
    private Button playBtn;
    private String audioVersion = "";
    private String legacyTemplateValue = "";
    private String status = "";

    public BroadcastHostScreen(BroadcastHostOpenPacket packet) {
        super(Component.literal("广播主机"));
        this.hostPos = packet.hostPos();
        this.speakers = packet.speakers();
        this.remoteAudioUrl = packet.remoteAudioUrl();
        this.canConfigureRemoteAudio = packet.canConfigureRemoteAudio();
        this.stations = packet.speakers().stream()
            .flatMap(entry -> entry.stations().stream())
            .distinct()
            .sorted(Comparator.naturalOrder())
            .toList();
    }

    public static void open(BroadcastHostOpenPacket packet) {
        Minecraft.getInstance().setScreen(new BroadcastHostScreen(packet));
    }

    public static void receiveAudioIndex(BroadcastHostAudioIndexDataPacket packet) {
        if (Minecraft.getInstance().screen instanceof BroadcastHostScreen screen)
            screen.applyAudioIndex(packet);
    }

    public static void receiveTemplate(Object ignored) {
        // 手动播放已切到 Presets 直放，保留空方法仅兼容旧网络包注册。
    }

    @Override
    protected void init() {
        this.clearWidgets();
        this.speakerRows.clear();

        int leftX = 20;
        int gap = 16;
        int leftWidth = this.width / 2 - 30;
        int rightX = leftX + leftWidth + gap;
        int rightWidth = this.width - rightX - 20;

        this.audioUrlBox = new EditBox(this.font, rightX + 12, 46, rightWidth - 24, 20,
            Component.literal("音频服务根地址"));
        this.audioUrlBox.setMaxLength(512);
        this.audioUrlBox.setValue(this.remoteAudioUrl);
        this.audioUrlBox.setEditable(this.canConfigureRemoteAudio);
        if (!this.canConfigureRemoteAudio) {
            this.audioUrlBox.setTooltip(Tooltip.create(Component.literal("需 OP 2 级以上权限才能同步远端音频库")));
        }
        this.addRenderableWidget(this.audioUrlBox);

        this.syncButton = this.addRenderableWidget(TerminalButton.builder(Component.literal("同步音频库"), button -> refreshAudioIndex())
            .bounds(rightX + 12, 74, rightWidth - 24, 22).build(TerminalButton::new));

        this.stationBox = new EditBox(this.font, rightX + 12, 126, rightWidth - 24, 20, Component.literal("车站编号"));
        this.stationBox.setMaxLength(128);
        this.stationBox.setValue(this.stations.isEmpty() ? "" : this.stations.get(0));
        this.stationBox.setResponder(value -> refreshSpeakerRows());
        this.addRenderableWidget(this.stationBox);

        int listTop = 66;
        for (int row = 0; row < PAGE_SIZE; row++) {
            final int rowIndex = row;
            Button button = TerminalButton.builder(Component.empty(), ignored -> toggleSpeaker(rowIndex))
                .bounds(leftX + 12, listTop + row * ROW_HEIGHT, leftWidth - 24, 20)
                .build(TerminalButton::new);
            this.speakerRows.add(button);
            this.addRenderableWidget(button);
        }

        int pageY = listTop + PAGE_SIZE * ROW_HEIGHT + 8;
        this.previousButton = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), button -> {
            this.page = Math.max(0, this.page - 1);
            refreshSpeakerRows();
        }).bounds(leftX + 12, pageY, 24, 20).build(TerminalButton::new));
        this.addRenderableWidget(TerminalButton.builder(Component.literal("全选本页"), button -> toggleCurrentPage())
            .bounds(leftX + 42, pageY, leftWidth - 108, 20).build(TerminalButton::new));
        this.nextButton = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), button -> {
            this.page = Math.min(pageCount() - 1, this.page + 1);
            refreshSpeakerRows();
        }).bounds(leftX + leftWidth - 36, pageY, 24, 20).build(TerminalButton::new));

        int presetY = 184;
        this.presetPrevButton = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), button -> shiftPreset(-1))
            .bounds(rightX + 12, presetY, 24, 20).build(TerminalButton::new));
        this.presetButton = this.addRenderableWidget(TerminalButton.builder(Component.literal("未同步 Presets"), button -> shiftPreset(1))
            .bounds(rightX + 42, presetY, rightWidth - 108, 20).build(TerminalButton::new));
        this.presetNextButton = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), button -> shiftPreset(1))
            .bounds(rightX + rightWidth - 36, presetY, 24, 20).build(TerminalButton::new));

        this.playBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("测试播放"), button -> play())
            .bounds(rightX + 12, this.height - 56, rightWidth - 24, 24).build(TerminalButton::new));

        refreshSpeakerRows();
        refreshPresetWidgets();
        if (!this.remoteAudioUrl.isBlank() && this.canConfigureRemoteAudio) {
            this.status = "正在读取远端音频库...";
            refreshAudioIndex();
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        guiGraphics.fill(0, 0, this.width, this.height, SCREEN_BG);

        int leftX = 20;
        int gap = 16;
        int leftWidth = this.width / 2 - 30;
        int rightX = leftX + leftWidth + gap;
        int rightWidth = this.width - rightX - 20;

        drawPanel(guiGraphics, leftX, 24, leftWidth, this.height - 48);
        drawPanel(guiGraphics, rightX, 24, rightWidth, this.height - 48);

        guiGraphics.drawString(this.font, this.title, leftX + 12, 34, TEXT_MAIN, false);
        guiGraphics.drawString(this.font, "选择要接收测试广播的音箱", leftX + 12, 50, TEXT_DIM, false);
        guiGraphics.drawString(this.font, "远端音频与手动试播", rightX + 12, 34, TEXT_MAIN, false);
        guiGraphics.drawString(this.font, "只从 presets 分类直放，不再经过模板拼接", rightX + 12, 50, TEXT_DIM, false);

        guiGraphics.drawString(this.font, "目标音箱", leftX + 12, 66 - 16, TEXT_DIM, false);
        guiGraphics.drawString(this.font, "音频服务根地址", rightX + 12, 32 + 16, TEXT_DIM, false);
        guiGraphics.drawString(this.font, "车站编号", rightX + 12, 112, TEXT_DIM, false);
        guiGraphics.drawString(this.font, "预设音频（presets）", rightX + 12, 168, TEXT_DIM, false);

        guiGraphics.drawString(this.font,
            "已选 " + selectedCount() + " / " + matchedSpeakerCount() + " 个音箱",
            leftX + 12, this.height - 86, TEXT_ACCENT, false);

        String versionText = this.audioVersion.isBlank() ? "未同步" : this.audioVersion;
        guiGraphics.drawString(this.font,
            "音频库版本: " + versionText + "  |  Presets: " + this.presetTokens.size(),
            rightX + 12, 214, TEXT_ACCENT, false);

        String selectedPreset = currentPresetToken();
        guiGraphics.drawString(this.font,
            selectedPreset.isEmpty() ? "当前未选中预设音频" : "当前预设: " + selectedPreset,
            rightX + 12, 228, TEXT_MAIN, false);

        if (!this.status.isEmpty()) {
            guiGraphics.drawString(this.font, this.status, rightX + 12, this.height - 82, 0xFFD37E, false);
        }

        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    private void drawPanel(GuiGraphics guiGraphics, int x, int y, int width, int height) {
        guiGraphics.fill(x, y, x + width, y + height, PANEL_BG);
        guiGraphics.fill(x, y, x + width, y + 1, PANEL_BORDER);
        guiGraphics.fill(x, y + height - 1, x + width, y + height, PANEL_BORDER);
        guiGraphics.fill(x, y, x + 1, y + height, PANEL_BORDER);
        guiGraphics.fill(x + width - 1, y, x + width, y + height, PANEL_BORDER);
    }

    private void refreshSpeakerRows() {
        String station = currentStation();
        int start = this.page * PAGE_SIZE;
        for (int row = 0; row < PAGE_SIZE; row++) {
            int index = start + row;
            Button button = this.speakerRows.get(row);
            if (index >= this.speakers.size()) {
                button.visible = false;
                button.active = false;
                continue;
            }
            button.visible = true;
            BroadcastHostOpenPacket.SpeakerEntry entry = this.speakers.get(index);
            String key = speakerKey(entry);
            boolean matchesStation = entry.stations().contains(station);
            button.active = matchesStation;
            String marker = this.selectedSpeakers.contains(key) ? "● " : "○ ";
            String coords = entry.pos().getX() + " " + entry.pos().getY() + " " + entry.pos().getZ();
            String channels = String.join(",", entry.stations());
            if (channels.isEmpty())
                channels = "(无名称)";
            button.setMessage(Component.literal(marker + channels + " @ " + coords));
        }
        this.previousButton.active = this.page > 0;
        this.nextButton.active = this.page + 1 < pageCount();
    }

    private void refreshPresetWidgets() {
        this.presetTokens = lookupPresets(this.audioTokens);
        if (this.presetTokens.isEmpty()) {
            this.presetIndex = 0;
            this.presetButton.setMessage(Component.literal("未检测到 presets"));
            this.presetButton.active = false;
            this.presetPrevButton.active = false;
            this.presetNextButton.active = false;
            return;
        }

        this.presetIndex = Math.max(0, Math.min(this.presetIndex, this.presetTokens.size() - 1));
        String token = this.presetTokens.get(this.presetIndex);
        this.presetButton.setMessage(Component.literal((this.presetIndex + 1) + "/" + this.presetTokens.size() + "  " + token));
        this.presetButton.active = true;
        this.presetPrevButton.active = this.presetTokens.size() > 1;
        this.presetNextButton.active = this.presetTokens.size() > 1;
    }

    private void shiftPreset(int delta) {
        if (this.presetTokens.isEmpty())
            return;
        int size = this.presetTokens.size();
        this.presetIndex = (this.presetIndex + delta + size) % size;
        refreshPresetWidgets();
    }

    private void toggleSpeaker(int row) {
        int index = this.page * PAGE_SIZE + row;
        if (index >= this.speakers.size())
            return;
        BroadcastHostOpenPacket.SpeakerEntry entry = this.speakers.get(index);
        if (!entry.stations().contains(currentStation()))
            return;
        String key = speakerKey(entry);
        if (!this.selectedSpeakers.add(key))
            this.selectedSpeakers.remove(key);
        refreshSpeakerRows();
    }

    private void toggleCurrentPage() {
        int start = this.page * PAGE_SIZE;
        int end = Math.min(start + PAGE_SIZE, this.speakers.size());
        boolean allSelected = true;
        for (int i = start; i < end; i++) {
            BroadcastHostOpenPacket.SpeakerEntry entry = this.speakers.get(i);
            if (entry.stations().contains(currentStation())
                    && !this.selectedSpeakers.contains(speakerKey(entry))) {
                allSelected = false;
                break;
            }
        }
        for (int i = start; i < end; i++) {
            BroadcastHostOpenPacket.SpeakerEntry entry = this.speakers.get(i);
            if (!entry.stations().contains(currentStation()))
                continue;
            if (allSelected)
                this.selectedSpeakers.remove(speakerKey(entry));
            else
                this.selectedSpeakers.add(speakerKey(entry));
        }
        refreshSpeakerRows();
    }

    private void refreshAudioIndex() {
        if (!this.canConfigureRemoteAudio) {
            this.status = "只有管理员可以同步远端音频库";
            return;
        }
        String url = this.audioUrlBox.getValue().trim();
        if (url.isEmpty()) {
            this.status = "请填写管理台服务端根地址";
            return;
        }
        this.status = "正在读取 /api/mod/audio-index...";
        PacketDistributor.sendToServer(new BroadcastHostAudioIndexRequestPacket(this.hostPos, url));
    }

    private void play() {
        String station = currentStation();
        String preset = currentPresetToken();
        if (station.isEmpty()) {
            this.status = "请先输入车站编号";
            return;
        }
        if (preset.isEmpty()) {
            this.status = "请先同步音频库并选择一个 preset";
            return;
        }

        List<BroadcastHostPlayPacket.SpeakerTarget> targets = new ArrayList<>();
        for (BroadcastHostOpenPacket.SpeakerEntry entry : this.speakers) {
            if (this.selectedSpeakers.contains(speakerKey(entry))
                    && entry.stations().contains(station)) {
                targets.add(new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos()));
            }
        }
        if (targets.isEmpty()) {
            this.status = "请选择至少一个绑定该车站编号的音箱";
            return;
        }
        PacketDistributor.sendToServer(new BroadcastHostPlayPacket(this.hostPos, station, preset, targets));
        this.status = "已发送预设音频播放请求: " + preset;
    }

    private void applyAudioIndex(BroadcastHostAudioIndexDataPacket packet) {
        if (!this.hostPos.equals(packet.hostPos()))
            return;
        this.status = packet.notice();
        if (!packet.success()) {
            this.audioTokens = Map.of();
            refreshPresetWidgets();
            return;
        }
        this.audioUrlBox.setValue(packet.sourceUrl());
        this.audioVersion = packet.version();
        this.audioTokens = packet.categorizedTokens();
        refreshPresetWidgets();
        if (!this.presetTokens.isEmpty())
            this.status = packet.notice() + "，已识别 " + this.presetTokens.size() + " 个 preset";
    }

    private String currentStation() {
        return this.stationBox == null ? "" : this.stationBox.getValue().trim();
    }

    private String currentPresetToken() {
        if (this.presetTokens.isEmpty())
            return "";
        int idx = Math.max(0, Math.min(this.presetIndex, this.presetTokens.size() - 1));
        return this.presetTokens.get(idx);
    }

    private int pageCount() {
        return Math.max(1, (this.speakers.size() + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private int matchedSpeakerCount() {
        String station = currentStation();
        return (int) this.speakers.stream()
            .filter(entry -> entry.stations().contains(station))
            .count();
    }

    private int selectedCount() {
        String station = currentStation();
        return (int) this.speakers.stream()
            .filter(entry -> entry.stations().contains(station))
            .filter(entry -> this.selectedSpeakers.contains(speakerKey(entry)))
            .count();
    }

    private static List<String> lookupPresets(Map<String, List<String>> categorizedTokens) {
        for (Map.Entry<String, List<String>> entry : categorizedTokens.entrySet()) {
            if ("presets".equalsIgnoreCase(entry.getKey()) || "preset".equalsIgnoreCase(entry.getKey())) {
                return entry.getValue().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
            }
        }
        return List.of();
    }

    private static String speakerKey(BroadcastHostOpenPacket.SpeakerEntry entry) {
        return entry.dimension() + "|" + entry.pos().asLong();
    }

    public String getTemplateValue() {
        return this.legacyTemplateValue;
    }

    public void setTemplateValue(String value) {
        this.legacyTemplateValue = value == null ? "" : value;
    }

    public void setStatus(String status) {
        this.status = status == null ? "" : status;
    }

    protected void saveTemplate() {
        this.status = "模板手动播放已停用，请改用 Presets 直放";
    }

    public static String eventName(Object ignored) {
        return "预设音频";
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
