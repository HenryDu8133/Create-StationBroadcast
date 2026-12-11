package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.trainbroadcast.StationDirectory;
import com.trainbroadcast.network.BroadcastHostAudioIndexDataPacket;
import com.trainbroadcast.network.BroadcastHostAudioIndexRequestPacket;
import com.trainbroadcast.network.BroadcastHostBindSpeakersPacket;
import com.trainbroadcast.network.BroadcastHostConfigDataPacket;
import com.trainbroadcast.network.BroadcastHostOpenPacket;
import com.trainbroadcast.network.BroadcastHostPlayPacket;
import com.trainbroadcast.network.BroadcastHostSetVolumePacket;
import com.trainbroadcast.network.BroadcastHostSpeakerStatusPacket;
import com.trainbroadcast.network.BroadcastHostSpeakerStatusRequestPacket;
import com.trainbroadcast.network.BroadcastHostTrainStatusPacket;
import com.trainbroadcast.network.BroadcastHostTrainStatusRequestPacket;
import com.trainbroadcast.network.BroadcastHostUpdateConfigPacket;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.network.PacketDistributor;

@OnlyIn(Dist.CLIENT)
public class BroadcastHostScreen extends Screen {

    private static final int PAGE_SIZE = 6;
    private static final int PRESET_PAGE_SIZE = 12;
    private static final int MAPPING_PAGE_SIZE = 6;
    private static final int P1_ROW_H = 14;
    private static final int SCREEN_BG = 0xFF0B0B0F;
    private static final int PANEL_BG = 0xFF14161C;
    private static final int PANEL_BORDER = 0xFF3A3F4A;
    private static final int TEXT_MAIN = 0xFFD6D9E0;
    private static final int TEXT_DIM = 0xFF8A8F9A;
    private static final int TEXT_WARN = 0xFFE0A040;
    private static final int TEXT_GREEN = 0xFF5FBF7F;
    private static final int TEXT_ERROR = 0xFFE05050;
    private static final int SPEAKER_TOGGLE_W = 92;

    private enum Tab {
        ALLOCATION("create_stationbroadcast.host.tab.allocation"),
        PLAYBACK("create_stationbroadcast.host.tab.playback"),
        TOPOLOGY("create_stationbroadcast.host.tab.topology"),
        MIXER("create_stationbroadcast.host.tab.mixer"),
        TRAIN_STATUS("create_stationbroadcast.host.tab.train_status"),
        LOG("create_stationbroadcast.host.tab.log");

        final String titleKey;

        Tab(String titleKey) {
            this.titleKey = titleKey;
        }

        Component title() {
            return Component.translatable(this.titleKey);
        }
    }

    private enum StatusKind {
        INFO, OK, WARN, ERROR
    }

    private static class TopologyNode {
        String id;
        String name;
        int x, y;
        net.minecraft.world.item.ItemStack icon;
        List<TopologyNode> children = new ArrayList<>();
        BroadcastHostOpenPacket.SpeakerEntry speakerEntry;
    }

    private final BlockPos hostPos;
    private final List<BroadcastHostOpenPacket.SpeakerEntry> speakers;
    private final List<BroadcastHostOpenPacket.ConsoleEntry> consoles;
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
    private Component status = Component.empty();
    private StatusKind statusKind = StatusKind.INFO;
    private Tab currentTab = Tab.ALLOCATION;
    private boolean defaultTabResolved;
    private int topologyScroll = 0;
    private int trainStatusScroll = 0;
    private int logPageScroll = 0;
    private int logPageMaxScroll = 0;
    private List<BroadcastHostTrainStatusPacket.TrainRow> trainRows = List.of();
    private List<Component> broadcastLog = List.of();
    private String nowPlayingAudio = "";

    private final Map<String, String> stationTokens = new java.util.LinkedHashMap<>();
    private String mappingStation = "";
    private int mappingStationPage = 0;
    private int mappingPresetPage = 0;
    private final List<Button> mappingStationBtns = new ArrayList<>();
    private Button mappingPrevBtn;
    private Button mappingNextBtn;
    private Button mappingPresetPrevBtn;
    private Button mappingPresetNextBtn;
    private Button mappingClearBtn;

    private String selectedStationPage1 = "";
    private int p1StationScroll = 0;
    private int p1MiddleScroll = 0;
    private int p1RightScroll = 0;

    private final Set<String> selectedStationsPage2 = new LinkedHashSet<>();
    private int p2StationPage = 0;
    private int presetPage = 0;
    private Map<String, List<String>> audioTokens = Map.of();
    private List<String> presetTokens = List.of();
    private String selectedPresetToken = "";
    private String audioVersion = "";
    private boolean autoSynced = false;

    private double topologyPanX = 0;
    private double topologyPanY = 0;
    private double topologyZoom = 1.0;
    private TopologyNode topologyRoot;
    private int statusPollTicks = 0;
    private float masterVolume = 1.0F;
    private BlockPos selectedSpeakerPos;

    private boolean suppressHostResponders;

    private EditBox hostStationIdBox;
    private EditBox hostChineseNameBox;
    private Button saveConfigBtn;
    private EditBox audioUrlBox;
    private Button syncButton;
    private Button playBtn;
    private Button stopBtn;
    private MixerChannelStrip masterStrip;
    private MixerChannelStrip draggingStrip;
    private final List<MixerChannelStrip> mixerStrips = new ArrayList<>();
    private int mixerPage = 0;
    private int mixerPages = 1;
    private int mixerStripY;
    private int mixerStripH;
    private int mixerAreaX;
    private int mixerAreaW;
    private int mixerStripW;
    private int mixerMasterX;
    private int mixerMasterW;
    private Button mixerPrevBtn;
    private Button mixerNextBtn;
    private Button mixerModeBtn;
    private boolean mixerZoneMode = true;

    private final List<Button> tabButtons = new ArrayList<>();
    private final List<Button> p2StationBtns = new ArrayList<>();
    private final List<Button> presetBtns = new ArrayList<>();

    private Button p2StationPrev;
    private Button p2StationNext;
    private Button presetPrevBtn;
    private Button presetNextBtn;

    public BroadcastHostScreen(BroadcastHostOpenPacket packet) {
        super(Component.translatable("create_stationbroadcast.host.title"));
        this.hostPos = packet.hostPos();
        this.speakers = new ArrayList<>(packet.speakers());
        this.consoles = new ArrayList<>(packet.consoles());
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
        this.masterVolume = packet.masterVolume();
        this.stationTokens.putAll(packet.stationTokens());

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

    public static void receiveSpeakerStatus(BroadcastHostSpeakerStatusPacket packet) {
        if (!(Minecraft.getInstance().screen instanceof BroadcastHostScreen screen))
            return;
        Set<BlockPos> playing = new java.util.HashSet<>(packet.playingPositions());
        List<BroadcastHostOpenPacket.SpeakerEntry> updated = new ArrayList<>(screen.speakers.size());
        for (BroadcastHostOpenPacket.SpeakerEntry entry : screen.speakers) {
            boolean isPlaying = playing.contains(entry.pos());
            if (isPlaying == entry.isPlaying()) {
                updated.add(entry);
            } else {
                updated.add(new BroadcastHostOpenPacket.SpeakerEntry(
                    entry.dimension(), entry.pos(), entry.customName(), entry.stations(),
                    isPlaying, entry.volume(), entry.enabled()));
            }
        }
        screen.speakers.clear();
        screen.speakers.addAll(updated);
        screen.topologyRoot = null;
        screen.syncMixerState();
    }

    private void syncMixerState() {
        for (MixerChannelStrip strip : this.mixerStrips) {
            if (!strip.group().isEmpty()) {
                float sum = 0.0F;
                boolean playing = false;
                int count = 0;
                for (BlockPos pos : strip.group()) {
                    BroadcastHostOpenPacket.SpeakerEntry entry = findSpeaker(pos);
                    if (entry == null)
                        continue;
                    sum += entry.volume();
                    playing |= entry.isPlaying();
                    count++;
                }
                strip.setPlaying(playing);
                if (strip != this.draggingStrip && count > 0)
                    strip.setValue(MixerChannelStrip.volumeToFader(sum / count));
                continue;
            }
            BroadcastHostOpenPacket.SpeakerEntry entry = findSpeaker(strip.speakerPos());
            if (entry == null)
                continue;
            strip.setPlaying(entry.isPlaying());
            if (strip != this.draggingStrip)
                strip.setValue(MixerChannelStrip.volumeToFader(entry.volume()));
        }
        if (this.masterStrip != null)
            this.masterStrip.setPlaying(managedSpeakers().stream()
                .anyMatch(BroadcastHostOpenPacket.SpeakerEntry::isPlaying));
    }

    public static void receiveTrainStatus(BroadcastHostTrainStatusPacket packet) {
        if (!(Minecraft.getInstance().screen instanceof BroadcastHostScreen screen))
            return;
        if (!screen.hostPos.equals(packet.hostPos()))
            return;
        screen.trainRows = packet.rows();
        screen.broadcastLog = packet.log();
        screen.nowPlayingAudio = packet.nowPlaying() == null ? "" : packet.nowPlaying();
    }

    @Override
    public void tick() {
        super.tick();
        this.statusPollTicks++;
        if ((this.currentTab == Tab.TOPOLOGY || this.currentTab == Tab.MIXER)
                && this.statusPollTicks % 10 == 0) {
            PacketDistributor.sendToServer(new BroadcastHostSpeakerStatusRequestPacket());
        }
        if (this.currentTab == Tab.TRAIN_STATUS && this.statusPollTicks % 20 == 0) {
            PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(this.hostPos, false));
        }
        if (this.currentTab == Tab.LOG && this.statusPollTicks % 40 == 0) {
            PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(this.hostPos, true));
        }
    }

    public static void receiveTemplate(Object ignored) {}

    @Override
    protected void init() {
        this.clearWidgets();
        this.tabButtons.clear();
        this.p2StationBtns.clear();
        this.presetBtns.clear();

        int topY = 16;
        this.suppressHostResponders = true;

        this.hostStationIdBox = new EditBox(this.font, 85, topY, 100, 20, Component.translatable("create_stationbroadcast.host.label.station_id"));
        this.hostStationIdBox.setMaxLength(64);
        this.hostStationIdBox.setValue(this.hostStationId);
        this.hostStationIdBox.setResponder(value -> onHostConfigEdited());
        this.addRenderableWidget(this.hostStationIdBox);

        this.hostChineseNameBox = new EditBox(this.font, 225, topY, 100, 20, Component.translatable("create_stationbroadcast.host.label.chinese_name"));
        this.hostChineseNameBox.setMaxLength(64);
        this.hostChineseNameBox.setValue(this.hostChineseName);
        this.hostChineseNameBox.setResponder(value -> onHostConfigEdited());
        this.addRenderableWidget(this.hostChineseNameBox);

        this.saveConfigBtn = this.addRenderableWidget(TerminalButton.builder(Component.translatable("create_stationbroadcast.host.button.save_config"), btn -> saveHostConfig())
            .bounds(335, topY, 70, 20).build(TerminalButton::new));

        this.suppressHostResponders = false;

        int tabY = topY + 28;
        int tabCount = Tab.values().length;
        int tabWidth = Math.min(68, (this.width - 40 - (tabCount - 1) * 4) / tabCount);
        for (int i = 0; i < tabCount; i++) {
            Tab tab = Tab.values()[i];
            Button btn = TerminalButton.builder(tab.title(), b -> switchTab(tab))
                .bounds(20 + i * (tabWidth + 4), tabY, tabWidth, 20)
                .build(TerminalButton::new);
            this.tabButtons.add(btn);
            this.addRenderableWidget(btn);
        }

        int contentY = tabY + 28;
        int contentHeight = this.height - contentY - 24;
        initPage2(contentY, contentHeight);
        initMappingPage(contentY, contentHeight);

        this.mixerPrevBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.mixerPage--; refreshWidgets(); })
            .bounds(0, 0, 24, 18).build(TerminalButton::new));
        this.mixerNextBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.mixerPage++; refreshWidgets(); })
            .bounds(0, 0, 24, 18).build(TerminalButton::new));
        this.mixerModeBtn = this.addRenderableWidget(TerminalButton.builder(Component.translatable("create_stationbroadcast.host.button.mode_single"), b -> {
            this.mixerZoneMode = !this.mixerZoneMode;
            this.mixerPage = 0;
            refreshWidgets();
        }).bounds(0, 0, 68, 18).build(TerminalButton::new));

        if (!this.defaultTabResolved) {
            this.defaultTabResolved = true;
            this.currentTab = managedSpeakers().isEmpty() ? Tab.ALLOCATION : Tab.MIXER;
        }

        refreshWidgets();

        if (!this.autoSynced && this.canConfigureRemoteAudio && !this.remoteAudioUrl.isEmpty() && this.audioTokens.isEmpty()) {
            this.autoSynced = true;
            refreshAudioIndex();
        }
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
        this.audioUrlBox = new EditBox(this.font, x2 + 8, audioY, rightW - 80, 20, Component.translatable("create_stationbroadcast.host.label.audio_url"));
        this.audioUrlBox.setMaxLength(512);
        this.audioUrlBox.setValue(this.remoteAudioUrl);
        this.audioUrlBox.setEditable(this.canConfigureRemoteAudio);
        if (!this.canConfigureRemoteAudio)
            this.audioUrlBox.setTooltip(Tooltip.create(Component.translatable("create_stationbroadcast.host.tip.op_required")));
        this.addRenderableWidget(this.audioUrlBox);

        this.syncButton = this.addRenderableWidget(TerminalButton.builder(Component.translatable("create_stationbroadcast.host.button.sync"), btn -> refreshAudioIndex())
            .bounds(x2 + rightW - 68, audioY, 60, 20).build(TerminalButton::new));

        int listY = audioY + 34;
        this.presetPrevBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.presetPage--; refreshWidgets(); })
            .bounds(x2 + 8, listY + PRESET_PAGE_SIZE * 12 + 4, 24, 20).build(TerminalButton::new));
        this.presetNextBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.presetPage++; refreshWidgets(); })
            .bounds(x2 + rightW - 32, listY + PRESET_PAGE_SIZE * 12 + 4, 24, 20).build(TerminalButton::new));

        int controlY = y + height - 34;
        this.playBtn = this.addRenderableWidget(TerminalButton.builder(Component.translatable("create_stationbroadcast.host.button.play"), btn -> play())
            .bounds(x2 + 8, controlY, rightW / 2 - 12, 24).build(TerminalButton::new));
        this.stopBtn = this.addRenderableWidget(TerminalButton.builder(Component.translatable("create_stationbroadcast.host.button.stop"), btn -> stopPlay())
            .bounds(x2 + rightW / 2 + 4, controlY, rightW / 2 - 12, 24).build(TerminalButton::new));
    }

    private void initMappingPage(int y, int height) {
        int leftW = (this.width - 60) * 2 / 5;
        int x1 = 20;
        int x2 = x1 + leftW + 10;
        int rightW = this.width - x2 - 20;

        this.mappingStationBtns.clear();
        for (int i = 0; i < PAGE_SIZE; i++) {
            final int row = i;
            Button btn = TerminalButton.builder(Component.empty(), b -> selectMappingStation(row))
                .bounds(x1 + 8, y + 24 + i * 22, leftW - 16, 20).build(TerminalButton::new);
            this.mappingStationBtns.add(btn);
            this.addRenderableWidget(btn);
        }
        this.mappingPrevBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.mappingStationPage--; refreshWidgets(); })
            .bounds(x1 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.mappingNextBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.mappingStationPage++; refreshWidgets(); })
            .bounds(x1 + leftW - 32, y + height - 26, 24, 20).build(TerminalButton::new));

        this.mappingPresetPrevBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal("<"), b -> { this.mappingPresetPage--; refreshWidgets(); })
            .bounds(x2 + 8, y + height - 26, 24, 20).build(TerminalButton::new));
        this.mappingPresetNextBtn = this.addRenderableWidget(TerminalButton.builder(Component.literal(">"), b -> { this.mappingPresetPage++; refreshWidgets(); })
            .bounds(x2 + rightW - 32, y + height - 26, 24, 20).build(TerminalButton::new));
        this.mappingClearBtn = this.addRenderableWidget(TerminalButton.builder(Component.translatable("create_stationbroadcast.host.button.clear_mapping"), b -> clearMapping())
            .bounds(x2 + rightW / 2 - 40, y + height - 26, 80, 20).build(TerminalButton::new));
    }

    private void selectMappingStation(int row) {
        List<String> stations = getFilteredStations();
        int index = this.mappingStationPage * PAGE_SIZE + row;
        if (index < stations.size()) {
            this.mappingStation = stations.get(index);
            refreshWidgets();
        }
    }

    private void assignMapping(int row) {
        if (this.mappingStation.isEmpty()) {
            setStatus("create_stationbroadcast.host.mapping.select_left_first", StatusKind.OK);
            return;
        }
        int index = this.mappingPresetPage * MAPPING_PAGE_SIZE + row;
        if (index >= this.presetTokens.size())
            return;
        String token = this.presetTokens.get(index);
        this.stationTokens.put(this.mappingStation, token);
        PacketDistributor.sendToServer(
            new com.trainbroadcast.network.BroadcastHostSetMappingPacket(this.hostPos, this.mappingStation, token));
        setStatus("create_stationbroadcast.host.mapping.mapped", StatusKind.OK, this.mappingStation, token);
        refreshWidgets();
    }

    private void clearMapping() {
        if (this.mappingStation.isEmpty())
            return;
        this.stationTokens.remove(this.mappingStation);
        PacketDistributor.sendToServer(
            new com.trainbroadcast.network.BroadcastHostSetMappingPacket(this.hostPos, this.mappingStation, ""));
        setStatus("create_stationbroadcast.host.mapping.cleared", StatusKind.OK, this.mappingStation);
        refreshWidgets();
    }

    private void renderMappingPage(GuiGraphics gui, int y, int height, int mouseX, int mouseY, float partialTick) {
        int leftW = (this.width - 60) * 2 / 5;
        int x1 = 20;
        int x2 = x1 + leftW + 10;
        int rightW = this.width - x2 - 20;

        drawPanel(gui, x1, y, leftW, height);
        drawPanel(gui, x2, y, rightW, height);

        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.mapping.station"), x1 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.mapping.select_audio"), x2 + 8, y + 8, TEXT_MAIN, false);

        renderButtons(gui, this.mappingStationBtns, mouseX, mouseY, partialTick);
        this.mappingPrevBtn.render(gui, mouseX, mouseY, partialTick);
        this.mappingNextBtn.render(gui, mouseX, mouseY, partialTick);

        gui.drawString(this.font, this.mappingStation.isEmpty()
                ? Component.translatable("create_stationbroadcast.host.mapping.none_selected")
                : Component.translatable("create_stationbroadcast.host.mapping.current", this.mappingStation),
            x2 + 8, y + 22, TEXT_WARN, false);

        int listY = y + 34;
        int start = this.mappingPresetPage * MAPPING_PAGE_SIZE;
        String mapped = this.mappingStation.isEmpty() ? null : this.stationTokens.get(this.mappingStation);
        for (int i = 0; i < MAPPING_PAGE_SIZE; i++) {
            int index = start + i;
            if (index >= this.presetTokens.size())
                break;
            String token = this.presetTokens.get(index);
            int rowY = listY + i * 12;
            boolean hovered = mouseX >= x2 + 8 && mouseX <= x2 + rightW - 8 && mouseY >= rowY && mouseY < rowY + 12;
            boolean selected = token.equals(mapped);
            if (selected)
                gui.fill(x2 + 8, rowY, x2 + rightW - 8, rowY + 12, 0x40E0A040);
            else if (hovered)
                gui.fill(x2 + 8, rowY, x2 + rightW - 8, rowY + 12, 0x408A8F9A);
            gui.drawString(this.font, (selected ? "▶ " : "  ") + token + ".wav", x2 + 12, rowY + 2,
                selected ? TEXT_WARN : TEXT_MAIN, false);
        }

        this.mappingPresetPrevBtn.render(gui, mouseX, mouseY, partialTick);
        this.mappingPresetNextBtn.render(gui, mouseX, mouseY, partialTick);
        this.mappingClearBtn.render(gui, mouseX, mouseY, partialTick);
    }

    private List<BroadcastHostOpenPacket.SpeakerEntry> managedSpeakers() {
        List<String> managed = getFilteredStations();
        if (managed.isEmpty())
            return List.of();
        return this.speakers.stream()
            .filter(speaker -> managed.stream().anyMatch(station -> containsIgnoreCase(speaker.stations(), station)))
            .toList();
    }

    private List<String> managedZones() {
        List<BroadcastHostOpenPacket.SpeakerEntry> managed = managedSpeakers();
        return getFilteredStations().stream()
            .filter(zone -> managed.stream().anyMatch(speaker -> containsIgnoreCase(speaker.stations(), zone)))
            .toList();
    }

    private void rebuildMixer(int y, int height) {
        int panelX = 20;
        int panelW = this.width - 40;
        this.mixerMasterW = 72;
        this.mixerMasterX = panelX + panelW - this.mixerMasterW - 10;
        this.mixerStripY = y + 42;
        this.mixerStripH = Math.max(56, height - 52);
        this.mixerAreaX = panelX + 10;
        this.mixerAreaW = Math.max(60, this.mixerMasterX - 12 - this.mixerAreaX);

        int gap = 4;
        int perPage = Math.max(1, (this.mixerAreaW + gap) / 60);
        this.mixerStripW = Math.max(40, (this.mixerAreaW - gap * (perPage - 1)) / perPage);

        List<BroadcastHostOpenPacket.SpeakerEntry> managed = managedSpeakers();
        List<String> zones = managedZones();
        int total = this.mixerZoneMode ? zones.size() : managed.size();
        this.mixerPages = Math.max(1, (total + perPage - 1) / perPage);
        this.mixerPage = Math.max(0, Math.min(this.mixerPage, this.mixerPages - 1));

        this.masterStrip = new MixerChannelStrip(this.mixerMasterX, this.mixerStripY,
            this.mixerMasterW, this.mixerStripH,
            Component.translatable("create_stationbroadcast.host.mixer.master").getString(), "MASTER", true);
        this.masterStrip.setValue(MixerChannelStrip.volumeToFader(this.masterVolume));
        this.masterStrip.setPlaying(managed.stream().anyMatch(BroadcastHostOpenPacket.SpeakerEntry::isPlaying));

        this.mixerStrips.clear();
        int start = this.mixerPage * perPage;
        for (int i = 0; i < perPage; i++) {
            int index = start + i;
            if (index >= total)
                break;

            int stripX = this.mixerAreaX + i * (this.mixerStripW + gap);
            if (this.mixerZoneMode) {
                String zone = zones.get(index);
                List<BlockPos> targets = managed.stream()
                    .filter(speaker -> containsIgnoreCase(speaker.stations(), zone))
                    .map(BroadcastHostOpenPacket.SpeakerEntry::pos)
                    .toList();
                MixerChannelStrip strip = new MixerChannelStrip(stripX, this.mixerStripY,
                    this.mixerStripW, this.mixerStripH, StationDirectory.regionDisplayName(zone),
                    "ZONE " + (index + 1), false);
                strip.setGroup(targets);
                float sum = 0.0F;
                boolean playing = false;
                int count = 0;
                for (BlockPos pos : targets) {
                    BroadcastHostOpenPacket.SpeakerEntry entry = findSpeaker(pos);
                    if (entry == null)
                        continue;
                    sum += entry.volume();
                    playing |= entry.isPlaying();
                    count++;
                }
                strip.setValue(count == 0 ? 0.5 : MixerChannelStrip.volumeToFader(sum / count));
                strip.setPlaying(playing);
                this.mixerStrips.add(strip);
            } else {
                BroadcastHostOpenPacket.SpeakerEntry entry = managed.get(index);
                MixerChannelStrip strip = new MixerChannelStrip(stripX, this.mixerStripY,
                    this.mixerStripW, this.mixerStripH,
                    displaySpeakerName(entry), "CH " + (index + 1), false);
                strip.setSpeakerPos(entry.pos());
                strip.setPlaying(entry.isPlaying());
                strip.setValue(MixerChannelStrip.volumeToFader(entry.volume()));
                this.mixerStrips.add(strip);
            }
        }

        if (this.mixerPrevBtn != null) {
            this.mixerPrevBtn.setX(this.mixerAreaX + this.mixerAreaW - 56);
            this.mixerPrevBtn.setY(y + 22);
            this.mixerNextBtn.setX(this.mixerAreaX + this.mixerAreaW - 28);
            this.mixerNextBtn.setY(y + 22);
        }
        if (this.mixerModeBtn != null) {
            this.mixerModeBtn.setX(this.mixerAreaX);
            this.mixerModeBtn.setY(y + 22);
        }
    }

    private MixerChannelStrip stripAt(double mouseX, double mouseY) {
        for (MixerChannelStrip strip : this.mixerStrips)
            if (strip.contains(mouseX, mouseY))
                return strip;
        if (this.masterStrip != null && this.masterStrip.contains(mouseX, mouseY))
            return this.masterStrip;
        return null;
    }

    private void onMixerStripChanged(MixerChannelStrip strip) {
        int percent = (int) Math.round(strip.value() * 400.0);
        if (percent == strip.lastSentPercent())
            return;
        strip.setLastSentPercent(percent);
        float volume = MixerChannelStrip.faderToVolume(strip.value());
        if (strip.isMaster()) {
            this.masterVolume = volume;
            if (net.minecraft.client.Minecraft.getInstance().level != null
                    && net.minecraft.client.Minecraft.getInstance().level.getBlockEntity(this.hostPos)
                        instanceof com.trainbroadcast.block.entity.BroadcastHostBlockEntity hostBe)
                hostBe.setMasterVolume(volume);
            PacketDistributor.sendToServer(new BroadcastHostSetVolumePacket(this.hostPos, null, volume));
        } else if (!strip.group().isEmpty()) {
            for (BlockPos pos : strip.group()) {
                BroadcastHostOpenPacket.SpeakerEntry entry = findSpeaker(pos);
                if (entry != null)
                    applySpeakerVolume(entry, volume);
            }
        } else if (strip.speakerPos() != null) {
            BroadcastHostOpenPacket.SpeakerEntry entry = findSpeaker(strip.speakerPos());
            if (entry != null)
                applySpeakerVolume(entry, volume);
        }
    }

    private void applySpeakerVolume(BroadcastHostOpenPacket.SpeakerEntry entry, float volume) {
        PacketDistributor.sendToServer(new com.trainbroadcast.network.BroadcastHostSetVolumePacket(
            this.hostPos, entry.pos(), volume));
        int index = this.speakers.indexOf(entry);
        if (index >= 0) {
            this.speakers.set(index, new BroadcastHostOpenPacket.SpeakerEntry(
                entry.dimension(), entry.pos(), entry.customName(), entry.stations(),
                entry.isPlaying(), volume, entry.enabled()));
            this.topologyRoot = null;
        }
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
        if (tab == Tab.TRAIN_STATUS || tab == Tab.LOG)
            PacketDistributor.sendToServer(new BroadcastHostTrainStatusRequestPacket(this.hostPos, tab == Tab.LOG));
        else if (tab == Tab.TOPOLOGY || tab == Tab.MIXER)
            PacketDistributor.sendToServer(new BroadcastHostSpeakerStatusRequestPacket());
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

        setStatus(manual
            ? "create_stationbroadcast.host.status.saving"
            : "create_stationbroadcast.host.status.auto_saving", StatusKind.WARN);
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
        setStatus(packet.notice(), StatusKind.OK);
        refreshWidgets();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.currentTab == Tab.TOPOLOGY) {
            double zoomFactor = 1.1;
            if (scrollY > 0) {
                this.topologyZoom *= zoomFactor;
            } else if (scrollY < 0) {
                this.topologyZoom /= zoomFactor;
            }
            this.topologyZoom = Math.max(0.2, Math.min(this.topologyZoom, 5.0));
            return true;
        } else if (this.currentTab == Tab.TRAIN_STATUS) {
            this.trainStatusScroll -= (int) (scrollY * 10);
            this.trainStatusScroll = Math.max(0, this.trainStatusScroll);
            return true;
        } else if (this.currentTab == Tab.LOG) {
            int step = scrollY > 0 ? -30 : 30;
            this.logPageScroll = Math.max(0,
                Math.min(this.logPageScroll + step, this.logPageMaxScroll));
            return true;
        } else if (this.currentTab == Tab.ALLOCATION) {
            int w = (this.width - 60) / 3;
            int x1 = 20;
            int x2 = x1 + w + 10;
            int x3 = x2 + w + 10;
            int step = scrollY > 0 ? -P1_ROW_H : P1_ROW_H;
            if (mouseX >= x1 && mouseX <= x1 + w)
                this.p1StationScroll += step;
            else if (mouseX >= x2 && mouseX <= x2 + w)
                this.p1MiddleScroll += step;
            else if (mouseX >= x3 && mouseX <= x3 + w)
                this.p1RightScroll += step;
            else
                return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.currentTab == Tab.MIXER && this.draggingStrip != null) {
            this.draggingStrip.setValue(this.draggingStrip.valueAt(mouseY));
            onMixerStripChanged(this.draggingStrip);
            return true;
        }
        if (this.currentTab == Tab.TOPOLOGY && (button == 0 || button == 2)) {
            this.topologyPanX += dragX;
            this.topologyPanY += dragY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (this.draggingStrip != null) {
            this.draggingStrip = null;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.currentTab == Tab.MIXER && button == 0) {
            MixerChannelStrip strip = stripAt(mouseX, mouseY);
            if (strip != null) {
                this.draggingStrip = strip;
                strip.setValue(strip.valueAt(mouseY));
                onMixerStripChanged(strip);
                return true;
            }
        }

        if (this.currentTab == Tab.ALLOCATION && button == 0) {
            int contentY = 72;
            int contentHeight = this.height - contentY - 24;
            int w = (this.width - 60) / 3;
            int x1 = 20;
            int x2 = x1 + w + 10;
            int x3 = x2 + w + 10;
            int listTop = contentY + 24;
            int listBottom = contentY + contentHeight - 8;
            if (mouseY >= listTop && mouseY < listBottom) {
                if (mouseX >= x1 + 1 && mouseX <= x1 + w - 1) {
                    selectP1Station((int) ((mouseY - listTop + this.p1StationScroll) / P1_ROW_H));
                    return true;
                }
                if (mouseX >= x2 + 1 && mouseX <= x2 + w - 1) {
                    unbindP1Speaker((int) ((mouseY - listTop + this.p1MiddleScroll) / P1_ROW_H));
                    return true;
                }
                if (mouseX >= x3 + 1 && mouseX <= x3 + w - 1) {
                    bindP1Speaker((int) ((mouseY - listTop + this.p1RightScroll) / P1_ROW_H));
                    return true;
                }
            }
        }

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

        if (this.currentTab == Tab.TOPOLOGY && button == 0) {
            int contentY = 72;
            int contentHeight = this.height - contentY - 24;

            if (this.selectedSpeakerPos != null) {
                int toggleX = speakerToggleX();
                int toggleY = contentY + contentHeight - 24;
                if (mouseX >= toggleX && mouseX < toggleX + SPEAKER_TOGGLE_W
                        && mouseY >= toggleY && mouseY < toggleY + 16) {
                    BroadcastHostOpenPacket.SpeakerEntry selected = findSpeaker(this.selectedSpeakerPos);
                    if (selected != null) {
                        toggleSpeakerEnabled(selected);
                        return true;
                    }
                }
            }

            double localX = (mouseX - (this.width / 2.0 + this.topologyPanX)) / this.topologyZoom;
            double localY = (mouseY - (contentY + contentHeight / 2.0 + this.topologyPanY)) / this.topologyZoom;
            TopologyNode hit = hitTestSpeaker(this.topologyRoot, localX, localY);
            if (hit != null) {
                selectTopologySpeaker(hit.speakerEntry);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void toggleSpeakerEnabled(BroadcastHostOpenPacket.SpeakerEntry entry) {
        boolean enabled = !entry.enabled();
        PacketDistributor.sendToServer(new com.trainbroadcast.network.BroadcastHostSetSpeakerEnabledPacket(
            this.hostPos, entry.dimension(), entry.pos(), enabled));
        int index = this.speakers.indexOf(entry);
        if (index >= 0) {
            this.speakers.set(index, new BroadcastHostOpenPacket.SpeakerEntry(
                entry.dimension(), entry.pos(), entry.customName(), entry.stations(),
                enabled && entry.isPlaying(), entry.volume(), enabled));
            this.topologyRoot = null;
        }
        setStatus(enabled
            ? "create_stationbroadcast.host.status.speaker_enabled"
            : "create_stationbroadcast.host.status.speaker_disabled", StatusKind.OK);
    }

    private void selectTopologySpeaker(BroadcastHostOpenPacket.SpeakerEntry entry) {
        this.selectedSpeakerPos = entry.pos();
    }

    private TopologyNode hitTestSpeaker(TopologyNode node, double localX, double localY) {
        if (node == null)
            return null;
        if (node.speakerEntry != null
                && localX >= node.x - 16 && localX <= node.x + 16
                && localY >= node.y - 16 && localY <= node.y + 16)
            return node;
        for (TopologyNode child : node.children) {
            TopologyNode hit = hitTestSpeaker(child, localX, localY);
            if (hit != null)
                return hit;
        }
        return null;
    }

    @Override
    public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        gui.fill(0, 0, this.width, this.height, SCREEN_BG);

        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.title"), 20, 22, TEXT_MAIN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.label.id_short"), 55, 22, TEXT_DIM, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.label.name_short"), 195, 22, TEXT_DIM, false);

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
            case MIXER -> renderMixerPage(gui, contentY, contentHeight, mouseX, mouseY, partialTick);
            case TRAIN_STATUS -> renderTrainStatusPage(gui, contentY, contentHeight);
            case LOG -> renderLogPage(gui, contentY, contentHeight);
        }

        if (!this.status.getString().isEmpty()) {
            int color = switch (this.statusKind) {
                case ERROR -> TEXT_ERROR;
                case WARN -> TEXT_WARN;
                case INFO -> TEXT_MAIN;
                case OK -> TEXT_GREEN;
            };
            gui.drawString(this.font, this.status, 20, this.height - 18, color, false);
        }
        ClientToasts.render(gui, this.font, this.width, this.height, false);
    }

    private void renderPage1(GuiGraphics gui, int y, int height, int mouseX, int mouseY, float partialTick) {
        int w = (this.width - 60) / 3;
        int x1 = 20;
        int x2 = x1 + w + 10;
        int x3 = x2 + w + 10;
        int listTop = y + 24;
        int listBottom = y + height - 8;

        drawPanel(gui, x1, y, w, height);
        drawPanel(gui, x2, y, w, height);
        drawPanel(gui, x3, y, w, height);

        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page1.matched_stations"), x1 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page1.current_bound"), x2 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page1.available_speakers"), x3 + 8, y + 8, TEXT_MAIN, false);

        List<String> stations = getFilteredStations();
        List<Component> stationRows = new ArrayList<>(stations.size());
        for (String station : stations)
            stationRows.add(Component.literal((station.equals(this.selectedStationPage1) ? ">> " : "   ")
                + StationDirectory.regionDisplayName(station)));

        List<BroadcastHostOpenPacket.SpeakerEntry> bound = this.speakers.stream()
            .filter(speaker -> !this.selectedStationPage1.isEmpty()
                && containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
            .toList();
        List<Component> boundRows = new ArrayList<>(bound.size());
        for (BroadcastHostOpenPacket.SpeakerEntry speaker : bound)
            boundRows.add(Component.literal("[-] " + displaySpeakerName(speaker)));

        List<BroadcastHostOpenPacket.SpeakerEntry> unbound = this.speakers.stream()
            .filter(speaker -> this.selectedStationPage1.isEmpty()
                || !containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
            .toList();
        List<Component> unboundRows = new ArrayList<>(unbound.size());
        for (BroadcastHostOpenPacket.SpeakerEntry speaker : unbound)
            unboundRows.add(Component.literal("[+] " + displaySpeakerName(speaker)));

        this.p1StationScroll = renderScrollList(gui, x1, w, listTop, listBottom, stationRows,
            i -> stations.get(i).equals(this.selectedStationPage1), this.p1StationScroll, mouseX, mouseY);
        this.p1MiddleScroll = renderScrollList(gui, x2, w, listTop, listBottom, boundRows,
            i -> false, this.p1MiddleScroll, mouseX, mouseY);
        this.p1RightScroll = renderScrollList(gui, x3, w, listTop, listBottom, unboundRows,
            i -> false, this.p1RightScroll, mouseX, mouseY);
    }

    /** 渲染一个可滚动的行列表，返回钳制后的滚动偏移。 */
    private int renderScrollList(GuiGraphics gui, int x, int w, int listTop, int listBottom,
                                 List<Component> rows, java.util.function.IntPredicate selected,
                                 int scroll, int mouseX, int mouseY) {
        int viewH = listBottom - listTop;
        if (viewH <= 0)
            return 0;
        int contentH = rows.size() * P1_ROW_H;
        int maxScroll = Math.max(0, contentH - viewH);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        gui.enableScissor(x + 1, listTop, x + w - 1, listBottom);
        for (int i = 0; i < rows.size(); i++) {
            int rowY = listTop - scroll + i * P1_ROW_H;
            if (rowY + P1_ROW_H <= listTop || rowY >= listBottom)
                continue;
            boolean hovered = mouseX >= x + 1 && mouseX <= x + w - 1 && mouseY >= rowY && mouseY < rowY + P1_ROW_H;
            boolean isSelected = selected.test(i);
            if (isSelected)
                gui.fill(x + 1, rowY, x + w - 1, rowY + P1_ROW_H, 0x40E0A040);
            else if (hovered)
                gui.fill(x + 1, rowY, x + w - 1, rowY + P1_ROW_H, 0x408A8F9A);
            gui.drawString(this.font, rows.get(i), x + 6, rowY + 3, isSelected ? TEXT_WARN : TEXT_MAIN, false);
        }
        gui.disableScissor();
        if (maxScroll > 0) {
            int trackTop = listTop + 2;
            int trackH = viewH - 4;
            int thumbH = Math.max(12, trackH * trackH / (trackH + maxScroll));
            int thumbY = trackTop + (trackH - thumbH) * scroll / maxScroll;
            gui.fill(x + w - 5, trackTop, x + w - 3, trackTop + trackH, 0xFF2A2E36);
            gui.fill(x + w - 5, thumbY, x + w - 3, thumbY + thumbH, 0xFF8A8F9A);
        }
        return scroll;
    }

    private void renderPage2(GuiGraphics gui, int y, int height, int mouseX, int mouseY, float partialTick) {
        int leftW = 150;
        int x1 = 20;
        int x2 = x1 + leftW + 16;
        int rightW = this.width - x2 - 20;

        drawPanel(gui, x1, y, leftW, height);
        drawPanel(gui, x2, y, rightW, height);

        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page2.play_area"), x1 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page2.current_scope", selectedStationsSummary()), x2 + 8, y + 8, TEXT_MAIN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page2.target_speakers", selectedSpeakerCount()), x2 + 8, y + 24, TEXT_GREEN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page2.preset_library"), x2 + 8, y + 56, TEXT_MAIN, false);
        String libVersion = this.audioVersion.isEmpty()
            ? Component.translatable("create_stationbroadcast.host.page2.not_synced").getString()
            : this.audioVersion;
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.page2.library_version", libVersion), x2 + 110, y + 56, TEXT_DIM, false);

        renderButtons(gui, this.p2StationBtns, mouseX, mouseY, partialTick);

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
                gui.fill(x2 + 8, rowY, x2 + rightW - 8, rowY + 12, 0x40E0A040);
            } else if (hovered) {
                gui.fill(x2 + 8, rowY, x2 + rightW - 8, rowY + 12, 0x408A8F9A);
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
            String currentTitle = AnnouncementSequencer.getCurrentTitle();
            String currentToken = AnnouncementSequencer.getCurrentToken();
            int controlY = y + height - 34;
            int barY = controlY - 10;

            Component displayTxt;
            if (!currentTitle.isEmpty())
                displayTxt = Component.translatable("create_stationbroadcast.host.nowplaying.with_title", currentTitle);
            else
                displayTxt = currentToken.isEmpty()
                    ? Component.translatable("create_stationbroadcast.host.nowplaying.playing")
                    : Component.translatable("create_stationbroadcast.host.nowplaying.with_title", currentToken);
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

        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.topology.title"), 30, y + 10, TEXT_WARN, false);

        if (this.topologyRoot == null) {
            this.topologyRoot = buildTopologyTree();
            int[] startY = {0};
            layoutTopology(this.topologyRoot, 0, startY);
            int totalHeight = startY[0];
            offsetTopologyY(this.topologyRoot, -totalHeight / 2 + 20);
        }

        com.mojang.blaze3d.vertex.PoseStack poseStack = gui.pose();
        poseStack.pushPose();

        poseStack.translate(this.width / 2.0 + this.topologyPanX, y + height / 2.0 + this.topologyPanY, 0);
        poseStack.scale((float) this.topologyZoom, (float) this.topologyZoom, 1.0f);

        drawTopologyLines(gui, this.topologyRoot);

        hoveredSpeaker = null;
        double localMouseX = (mouseX - (this.width / 2.0 + this.topologyPanX)) / this.topologyZoom;
        double localMouseY = (mouseY - (y + height / 2.0 + this.topologyPanY)) / this.topologyZoom;

        drawTopologyNodes(gui, this.topologyRoot, localMouseX, localMouseY);

        poseStack.popPose();
        gui.disableScissor();

        if (hoveredSpeaker != null) {
            String name = hoveredSpeaker.customName() != null && !hoveredSpeaker.customName().isBlank() ? hoveredSpeaker.customName() : hoveredSpeaker.pos().toShortString();
            Component tip = Component.translatable("create_stationbroadcast.host.topology.speaker_tooltip", name);
            if (!hoveredSpeaker.enabled())
                tip = tip.copy().append(Component.translatable("create_stationbroadcast.host.topology.disabled_suffix"));
            gui.renderTooltip(this.font, tip, mouseX, mouseY);
        }

        renderSelectedSpeakerInfo(gui, y, height, mouseX, mouseY);
    }

    private void renderSelectedSpeakerInfo(GuiGraphics gui, int y, int height, int mouseX, int mouseY) {
        BroadcastHostOpenPacket.SpeakerEntry selected = findSpeaker(this.selectedSpeakerPos);
        int barY = y + height - 26;
        drawPanel(gui, 24, barY, this.width - 48, 20);

        if (selected == null) {
            return;
        }

        String name = selected.customName() != null && !selected.customName().isBlank()
            ? selected.customName() : selected.pos().toShortString();
        Component stateComp = Component.translatable(selected.enabled()
            ? "create_stationbroadcast.host.state.enabled"
            : "create_stationbroadcast.host.state.disabled");
        String info = Component.translatable("create_stationbroadcast.host.topology.selected_info",
            name, Math.round(selected.volume() * 100), stateComp).getString();
        gui.drawString(this.font,
            this.font.plainSubstrByWidth(info, Math.max(20, speakerToggleX() - 40)),
            32, barY + 6, selected.enabled() ? TEXT_MAIN : TEXT_ERROR, false);

        int bx = speakerToggleX();
        int by = barY + 2;
        boolean hovered = mouseX >= bx && mouseX < bx + SPEAKER_TOGGLE_W
            && mouseY >= by && mouseY < by + 16;
        gui.fill(bx, by, bx + SPEAKER_TOGGLE_W, by + 16, hovered ? 0xFF2A2F38 : 0xFF1E222B);
        gui.renderOutline(bx, by, SPEAKER_TOGGLE_W, 16, selected.enabled() ? TEXT_ERROR : TEXT_GREEN);
        String label = Component.translatable(selected.enabled()
            ? "create_stationbroadcast.host.button.disable_speaker"
            : "create_stationbroadcast.host.button.enable_speaker").getString();
        gui.drawString(this.font, label, bx + (SPEAKER_TOGGLE_W - this.font.width(label)) / 2, by + 4,
            selected.enabled() ? TEXT_ERROR : TEXT_GREEN, false);
    }

    private int speakerToggleX() {
        return this.width - 30 - SPEAKER_TOGGLE_W;
    }

    private void renderMixerPage(GuiGraphics gui, int y, int height, int mouseX, int mouseY, float partialTick) {
        drawPanel(gui, 20, y, this.width - 40, height);
        gui.drawString(this.font, Tab.MIXER.title(), 30, y + 8, TEXT_MAIN, false);

        if (this.mixerPages > 1)
            gui.drawString(this.font, (this.mixerPage + 1) + "/" + this.mixerPages,
                this.mixerAreaX + this.mixerAreaW - 84, y + 26, TEXT_DIM, false);

        gui.fill(this.mixerMasterX - 7, this.mixerStripY, this.mixerMasterX - 6,
            this.mixerStripY + this.mixerStripH, PANEL_BORDER);

        if (this.mixerStrips.isEmpty())
            gui.drawString(this.font, Component.translatable(this.mixerZoneMode
                    ? "create_stationbroadcast.host.mixer.no_zone_speakers"
                    : "create_stationbroadcast.host.mixer.no_bound_speakers"),
                this.mixerAreaX + 4, this.mixerStripY + 10, TEXT_DIM, false);

        for (MixerChannelStrip strip : this.mixerStrips)
            strip.render(gui, mouseX, mouseY);
        if (this.masterStrip != null)
            this.masterStrip.render(gui, mouseX, mouseY);

        if (this.masterStrip != null) {
            int level = this.masterStrip.meterPercent();
            gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.mixer.level", level), this.mixerMasterX, y + 8, TEXT_WARN, false);
        }

        this.mixerModeBtn.render(gui, mouseX, mouseY, partialTick);
        this.mixerPrevBtn.render(gui, mouseX, mouseY, partialTick);
        this.mixerNextBtn.render(gui, mouseX, mouseY, partialTick);
    }

    private BroadcastHostOpenPacket.SpeakerEntry findSpeaker(BlockPos pos) {
        if (pos == null)
            return null;
        for (BroadcastHostOpenPacket.SpeakerEntry entry : this.speakers)
            if (entry.pos().equals(pos))
                return entry;
        return null;
    }

    private TopologyNode buildTopologyTree() {
        TopologyNode root = new TopologyNode();
        root.id = "host";
        root.name = this.hostChineseName.isEmpty()
            ? Component.translatable("create_stationbroadcast.host.title").getString()
            : this.hostChineseName;
        root.icon = new net.minecraft.world.item.ItemStack(com.trainbroadcast.ModBlocks.BROADCAST_HOST.get());

        List<String> stations = getFilteredStations();
        for (BroadcastHostOpenPacket.ConsoleEntry console : this.consoles) {
            if (!consoleBelongsToHost(console, stations))
                continue;
            TopologyNode consoleNode = new TopologyNode();
            consoleNode.id = "console_" + console.pos().toShortString();
            String consoleName = console.chineseName() == null ? "" : console.chineseName().trim();
            if (consoleName.isEmpty())
                consoleName = console.stationId() == null || console.stationId().isBlank()
                    ? Component.translatable("create_stationbroadcast.host.topology.console_default").getString()
                    : Component.translatable("create_stationbroadcast.host.topology.console_with_id", console.stationId()).getString();
            consoleNode.name = consoleName;
            consoleNode.icon = new net.minecraft.world.item.ItemStack(
                com.trainbroadcast.ModBlocks.BROADCAST_CONSOLE_ITEM.get());
            root.children.add(consoleNode);
        }

        for (String stationName : stations) {
            TopologyNode stationNode = new TopologyNode();
            stationNode.id = "station_" + stationName;
            stationNode.name = StationDirectory.regionDisplayName(stationName);
            stationNode.icon = null;

            for (BroadcastHostOpenPacket.SpeakerEntry speaker : this.speakers) {
                if (containsIgnoreCase(speaker.stations(), stationName)) {
                    TopologyNode speakerNode = new TopologyNode();
                    speakerNode.id = "speaker_" + speaker.pos().toShortString();
                    String customName = speaker.customName();
                    speakerNode.name = (customName != null && !customName.isBlank()) ? customName : speaker.pos().toShortString();
                    net.minecraft.world.level.block.Block block = Minecraft.getInstance().level == null ? null
                        : Minecraft.getInstance().level.getBlockState(speaker.pos()).getBlock();
                    speakerNode.icon = new net.minecraft.world.item.ItemStack(speakerIcon(block));
                    speakerNode.speakerEntry = speaker;
                    stationNode.children.add(speakerNode);
                }
            }
            root.children.add(stationNode);
        }
        return root;
    }

    private static net.minecraft.world.level.ItemLike speakerIcon(net.minecraft.world.level.block.Block block) {
        if (block == com.trainbroadcast.ModBlocks.INTERCOM_SPEAKER.get())
            return com.trainbroadcast.ModBlocks.INTERCOM_SPEAKER_ITEM.get();
        if (block == com.trainbroadcast.ModBlocks.HORN_SPEAKER.get())
            return com.trainbroadcast.ModBlocks.HORN_SPEAKER_ITEM.get();
        if (block == com.trainbroadcast.ModBlocks.WALL_HORN_SPEAKER.get())
            return com.trainbroadcast.ModBlocks.WALL_HORN_SPEAKER_ITEM.get();
        return com.trainbroadcast.ModBlocks.SPEAKER_ITEM.get();
    }

    private void layoutTopology(TopologyNode node, int x, int[] currentY) {
        node.x = x;
        if (node.children.isEmpty()) {
            node.y = currentY[0];
            currentY[0] += 60;
        } else {
            int startY = currentY[0];
            for (TopologyNode child : node.children) {
                layoutTopology(child, x + 150, currentY);
            }
            int endY = currentY[0] - 60;
            node.y = (startY + endY) / 2;
        }
    }

    private void offsetTopologyY(TopologyNode node, int offsetY) {
        node.y += offsetY;
        for (TopologyNode child : node.children) {
            offsetTopologyY(child, offsetY);
        }
    }

    private void drawTopologyLines(GuiGraphics gui, TopologyNode node) {
        for (TopologyNode child : node.children) {
            int midX = (node.x + child.x) / 2;
            gui.fill(node.x, node.y - 1, midX, node.y + 1, 0xFF5FBF7F);
            gui.fill(midX - 1, Math.min(node.y, child.y), midX + 1, Math.max(node.y, child.y) + 1, 0xFF5FBF7F);
            gui.fill(midX, child.y - 1, child.x, child.y + 1, 0xFF5FBF7F);

            drawTopologyLines(gui, child);
        }
    }

    private void drawTopologyNodes(GuiGraphics gui, TopologyNode node, double localMouseX, double localMouseY) {
        int w = 32;
        int h = 32;
        int left = node.x - w / 2;
        int top = node.y - h / 2;

        if (node.icon != null && !node.icon.isEmpty()) {
            boolean isPlaying = node.speakerEntry != null && node.speakerEntry.isPlaying();
            boolean enabled = node.speakerEntry == null || node.speakerEntry.enabled();
            int nodeBg = !enabled ? 0xFF2C1B1D : isPlaying ? 0xFF2F6B34 : 0xFF2A2D34;
            int nodeBorder = !enabled ? 0xFF8A3B3B : isPlaying ? 0xFF00FF66 : 0xFF5FBF7F;
            gui.fill(left, top, left + w, top + h, nodeBg);
            gui.renderOutline(left, top, w, h, nodeBorder);
            if (isPlaying) {
                gui.renderOutline(left - 2, top - 2, w + 4, h + 4, 0xFF00FF66);
            }
            if (node.speakerEntry != null && node.speakerEntry.pos().equals(this.selectedSpeakerPos)) {
                gui.renderOutline(left - 4, top - 4, w + 8, h + 8, 0xFFE0A040);
            }

            gui.renderItem(node.icon, node.x - 8, node.y - 8);

            if (node.speakerEntry != null && localMouseX >= left && localMouseX <= left + w && localMouseY >= top && localMouseY <= top + h) {
                hoveredSpeaker = node.speakerEntry;
                gui.fill(left, top, left + w, top + h, 0x40E0A040);
            }
        } else {
            int textW = this.font.width(node.name) + 8;
            left = node.x - textW / 2;
            w = textW;
            h = 20;
            top = node.y - h / 2;
            gui.fill(left, top, left + w, top + h, 0xFF2A2D34);
            gui.renderOutline(left, top, w, h, 0xFF5FBF7F);
            gui.drawString(this.font, node.name, node.x - textW / 2 + 4, node.y - 4, TEXT_MAIN, false);
        }

        if (node.icon != null) {
            int nameW = this.font.width(node.name);
            boolean speakerDisabled = node.speakerEntry != null && !node.speakerEntry.enabled();
            gui.drawString(this.font, node.name, node.x - nameW / 2, node.y + 18,
                speakerDisabled ? TEXT_ERROR : TEXT_MAIN, false);
        }

        for (TopologyNode child : node.children) {
            drawTopologyNodes(gui, child, localMouseX, localMouseY);
        }
    }

    private void renderTrainStatusPage(GuiGraphics gui, int y, int height) {
        drawPanel(gui, 20, y, this.width - 40, height);
        gui.drawString(this.font, Tab.TRAIN_STATUS.title(), 30, y + 8, TEXT_MAIN, false);

        int bottomHeight = Math.min(124, Math.max(76, height / 3));
        int listTop = y + 24;
        int listBottom = y + height - bottomHeight - 6;
        int rowHeight = 24;

        gui.enableScissor(22, listTop, this.width - 22, listBottom);
        int contentHeight = this.trainRows.size() * rowHeight + 6;
        int maxScroll = Math.max(0, contentHeight - (listBottom - listTop));
        this.trainStatusScroll = Math.max(0, Math.min(this.trainStatusScroll, maxScroll));
        int rowY = listTop - this.trainStatusScroll;

        if (this.trainRows.isEmpty()) {
            gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.train.none"),
                30, rowY + 4, TEXT_DIM, false);
        } else {
            for (BroadcastHostTrainStatusPacket.TrainRow row : this.trainRows) {
                int color = row.anomaly() ? TEXT_ERROR : TEXT_MAIN;
                String head = row.name() + "  " + Component.translatable(row.state()).getString();
                gui.drawString(this.font, head, 30, rowY, color, false);
                if (!row.route().isEmpty())
                    gui.drawString(this.font, row.route(), 30 + this.font.width(head) + 12, rowY, TEXT_DIM, false);
                gui.drawString(this.font, trainDetail(row), 30, rowY + 11,
                    row.anomaly() ? TEXT_WARN : TEXT_DIM, false);
                rowY += rowHeight;
            }
        }
        gui.disableScissor();

        int barY = y + height - bottomHeight;
        gui.fill(26, barY, this.width - 26, barY + 1, PANEL_BORDER);
        String playing = this.nowPlayingAudio.isEmpty()
            ? Component.translatable("create_stationbroadcast.host.train.none_audio").getString()
            : this.nowPlayingAudio;
        gui.drawString(this.font, TextWrap.ellipsis(this.font,
                Component.translatable("create_stationbroadcast.host.nowplaying.with_title", playing).getString(),
                this.width - 60),
            30, barY + 6, TEXT_GREEN, false);
        gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.train.recent"), 30, barY + 20, TEXT_MAIN, false);

        int top = barY + 32;
        int bottom = y + height - 8;
        gui.enableScissor(26, top - 2, this.width - 26, bottom);
        if (this.broadcastLog.isEmpty()) {
            gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.train.no_records"), 88, barY + 20, TEXT_DIM, false);
        } else {
            int logY = top;
            int textW = this.width - 80;
            outer:
            for (Component entry : this.broadcastLog) {
                for (String line : TextWrap.wrap(this.font, entry.getString(), textW, 3)) {
                    if (logY + 10 > bottom)
                        break outer;
                    gui.drawString(this.font, line, 40, logY, TEXT_DIM, false);
                    logY += 10;
                }
                logY += 2;
            }
        }
        gui.disableScissor();
    }

    private void renderLogPage(GuiGraphics gui, int y, int height) {
        drawPanel(gui, 20, y, this.width - 40, height);
        gui.drawString(this.font, Tab.LOG.title(), 30, y + 8, TEXT_MAIN, false);
        String count = Component.translatable("create_stationbroadcast.host.log.count", this.broadcastLog.size()).getString();
        gui.drawString(this.font, count, this.width - 30 - this.font.width(count),
            y + 8, TEXT_DIM, false);

        int listTop = y + 24;
        int listBottom = y + height - 10;
        int textX = 30;
        int textW = this.width - 72;
        int lineH = 10;
        this.logPageScroll = Math.max(0, Math.min(this.logPageScroll, this.logPageMaxScroll));
        int lineY = listTop - this.logPageScroll;

        gui.enableScissor(22, listTop, this.width - 22, listBottom);
        if (this.broadcastLog.isEmpty()) {
            gui.drawString(this.font, Component.translatable("create_stationbroadcast.host.log.no_records"), textX, listTop, TEXT_DIM, false);
        } else {
            for (Component entry : this.broadcastLog) {
                for (String line : TextWrap.wrap(this.font, entry.getString(), textW, 4)) {
                    if (lineY + lineH > listTop && lineY < listBottom)
                        gui.drawString(this.font, line, textX, lineY, TEXT_DIM, false);
                    lineY += lineH;
                }
                lineY += 2;
            }
        }
        gui.disableScissor();

        int contentHeight = lineY - (listTop - this.logPageScroll);
        int viewHeight = listBottom - listTop;
        this.logPageMaxScroll = Math.max(0, contentHeight - viewHeight);
        if (this.logPageMaxScroll > 0) {
            int trackTop = listTop + 2;
            int trackH = viewHeight - 4;
            int thumbH = Math.max(20, trackH * trackH / (trackH + this.logPageMaxScroll));
            int thumbY = trackTop + (trackH - thumbH) * this.logPageScroll / this.logPageMaxScroll;
            gui.fill(this.width - 28, trackTop, this.width - 24, trackTop + trackH, 0xFFE8E8E8);
            gui.fill(this.width - 28, thumbY, this.width - 24, thumbY + thumbH, 0xFFB4B8BC);
        }
    }

    private static Component trainDetail(BroadcastHostTrainStatusPacket.TrainRow row) {
        MutableComponent result = Component.empty();
        boolean has = false;
        if (!row.line().isEmpty()) {
            result.append(row.line());
            has = true;
        }
        if (!row.category().isEmpty()) {
            if (has) result.append(" ");
            result.append(row.category());
            has = true;
        }
        if (!row.platform().isEmpty()) {
            if (has) result.append(" · ");
            result.append(Component.translatable("create_stationbroadcast.host.train.detail.platform", row.platform()));
            has = true;
        }
        if (!row.arrivalClock().isEmpty()) {
            if (has) result.append(" · ");
            result.append(Component.translatable("create_stationbroadcast.host.train.detail.arrival", row.arrivalClock()));
            has = true;
        }
        if (!row.departureClock().isEmpty()) {
            if (has) result.append(" · ");
            result.append(Component.translatable("create_stationbroadcast.host.train.detail.departure", row.departureClock()));
            has = true;
        }
        if (has)
            result.append("  ·  ");
        if (row.etaSeconds() >= 0) {
            int seconds = row.etaSeconds();
            if (seconds >= 60)
                result.append(Component.translatable("create_stationbroadcast.host.train.detail.eta_minutes", seconds / 60, seconds % 60));
            else
                result.append(Component.translatable("create_stationbroadcast.host.train.detail.eta_seconds", seconds));
        } else if (row.distance() > 0) {
            result.append(Component.translatable("create_stationbroadcast.host.train.detail.distance", row.distance()));
        } else {
            result.append("—");
        }
        if (row.etaSeconds() >= 0 && row.distance() > 0)
            result.append("  · ").append(Component.translatable("create_stationbroadcast.host.train.detail.straight_distance", row.distance()));
        if (row.delaySeconds() > 0) {
            result.append("  · ").append(Component.translatable("create_stationbroadcast.host.train.detail.delay", row.delaySeconds()));
            String reason = delayReasonText(row.delayReason());
            if (!reason.isEmpty())
                result.append(Component.translatable("create_stationbroadcast.host.train.detail.reason", reason));
        }
        if (!row.changeNote().isEmpty())
            result.append("  · ").append(Component.translatable(row.changeNote()));
        return result;
    }

    private static String delayReasonText(String key) {
        if (key == null || key.isBlank())
            return "";
        try {
            String text = net.minecraft.network.chat.Component.translatable(key).getString();
            return text.equals(key) ? "" : text;
        } catch (RuntimeException e) {
            return "";
        }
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

        this.topologyRoot = null;

        for (Button button : this.tabButtons)
            button.active = true;
        this.tabButtons.get(this.currentTab.ordinal()).active = false;

        this.p2StationBtns.forEach(button -> button.visible = false);
        this.presetBtns.forEach(button -> button.visible = false);
        this.mappingStationBtns.forEach(button -> button.visible = false);
        this.mappingPrevBtn.visible = this.mappingNextBtn.visible = false;
        this.mappingPresetPrevBtn.visible = this.mappingPresetNextBtn.visible = false;
        this.mappingClearBtn.visible = false;

        this.p2StationPrev.visible = this.p2StationNext.visible = false;
        this.presetPrevBtn.visible = this.presetNextBtn.visible = false;
        this.audioUrlBox.visible = this.syncButton.visible = false;
        this.playBtn.visible = this.stopBtn.visible = false;
        if (this.mixerPrevBtn != null) {
            this.mixerPrevBtn.visible = this.mixerNextBtn.visible = false;
            this.mixerModeBtn.visible = false;
        }

        List<String> stations = getFilteredStations();
        if (!stations.contains(this.selectedStationPage1))
            this.selectedStationPage1 = "";

        if (isP1) {
            int viewH = this.height - 72 - 24 - 32;
            List<BroadcastHostOpenPacket.SpeakerEntry> bound = this.speakers.stream()
                .filter(speaker -> !this.selectedStationPage1.isEmpty() && containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
                .toList();
            List<BroadcastHostOpenPacket.SpeakerEntry> unbound = this.speakers.stream()
                .filter(speaker -> this.selectedStationPage1.isEmpty() || !containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
                .toList();
            this.p1StationScroll = clampScroll(this.p1StationScroll, stations.size(), viewH);
            this.p1MiddleScroll = clampScroll(this.p1MiddleScroll, bound.size(), viewH);
            this.p1RightScroll = clampScroll(this.p1RightScroll, unbound.size(), viewH);
        }

        if (isP2) {
            this.p2StationPage = clampPage(this.p2StationPage, stations.size(), PAGE_SIZE);
            applyTextPage(this.p2StationBtns, stations, this.p2StationPage, PAGE_SIZE,
                station -> Component.literal((this.selectedStationsPage2.contains(station) ? "[x] " : "[ ] ")
                    + StationDirectory.regionDisplayName(station)));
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

        if (this.currentTab == Tab.MIXER && this.mixerPrevBtn != null) {
            rebuildMixer(72, this.height - 72 - 24);
            boolean paged = this.mixerPages > 1;
            this.mixerPrevBtn.visible = paged;
            this.mixerNextBtn.visible = paged;
            this.mixerPrevBtn.active = this.mixerPage > 0;
            this.mixerNextBtn.active = this.mixerPage < this.mixerPages - 1;
            this.mixerModeBtn.visible = true;
            this.mixerModeBtn.setMessage(Component.translatable(this.mixerZoneMode
                ? "create_stationbroadcast.host.button.mode_zone"
                : "create_stationbroadcast.host.button.mode_single"));
        }
    }

    private static int clampScroll(int scroll, int rows, int viewH) {
        int maxScroll = Math.max(0, rows * P1_ROW_H - viewH);
        return Math.max(0, Math.min(scroll, maxScroll));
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

    private boolean consoleBelongsToHost(BroadcastHostOpenPacket.ConsoleEntry console, List<String> hostStations) {
        String consoleId = console.stationId() == null ? "" : console.stationId().trim();
        if (consoleId.isEmpty())
            return false;
        String lowerId = consoleId.toLowerCase(java.util.Locale.ROOT);
        for (String station : hostStations) {
            if (station != null && station.toLowerCase(java.util.Locale.ROOT).contains(lowerId))
                return true;
        }
        String hostFilter = hostStationFilter().toLowerCase(java.util.Locale.ROOT);
        return !hostFilter.isEmpty()
            && (hostFilter.contains(lowerId) || lowerId.contains(hostFilter));
    }

    private String hostStationFilter() {
        String filter = this.hostStationIdBox != null ? this.hostStationIdBox.getValue() : this.hostStationId;
        return filter == null ? "" : filter.trim();
    }

    private List<String> getFilteredStations() {
        String filter = hostStationFilter();
        if (filter.isEmpty())
            return List.of();
        String lowerFilter = filter.toLowerCase(java.util.Locale.ROOT);
        List<String> stations = new ArrayList<>();
        stations.add(StationDirectory.hallRegionFor(filter));
        this.allCreateStations.stream()
            .filter(station -> station.toLowerCase(java.util.Locale.ROOT).contains(lowerFilter))
            .filter(station -> !StationDirectory.HALL_REGION.equals(station))
            .forEach(stations::add);
        return stations;
    }

    private void selectP1Station(int index) {
        List<String> stations = getFilteredStations();
        if (index >= 0 && index < stations.size()) {
            this.selectedStationPage1 = stations.get(index);
            this.p1MiddleScroll = 0;
            this.p1RightScroll = 0;
            refreshWidgets();
        }
    }

    private void unbindP1Speaker(int index) {
        if (this.selectedStationPage1.isEmpty())
            return;
        List<BroadcastHostOpenPacket.SpeakerEntry> bound = this.speakers.stream()
            .filter(speaker -> containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
            .toList();
        if (index >= 0 && index < bound.size())
            toggleSpeakerBind(bound.get(index), false);
    }

    private void bindP1Speaker(int index) {
        if (this.selectedStationPage1.isEmpty())
            return;
        List<BroadcastHostOpenPacket.SpeakerEntry> unbound = this.speakers.stream()
            .filter(speaker -> !containsIgnoreCase(speaker.stations(), this.selectedStationPage1))
            .toList();
        if (index >= 0 && index < unbound.size())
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
            !bind,
            List.of(new BroadcastHostPlayPacket.SpeakerTarget(entry.dimension(), entry.pos()))));

        List<String> updatedStations = new ArrayList<>(entry.stations());
        if (bind && !containsIgnoreCase(updatedStations, this.selectedStationPage1))
            updatedStations.add(this.selectedStationPage1);
        if (!bind)
            updatedStations.removeIf(s -> s.equalsIgnoreCase(this.selectedStationPage1));

        int replaceIndex = this.speakers.indexOf(entry);
        if (replaceIndex >= 0) {
            this.speakers.set(replaceIndex, new BroadcastHostOpenPacket.SpeakerEntry(
                entry.dimension(), entry.pos(), entry.customName(), updatedStations,
                entry.isPlaying(), entry.volume(), entry.enabled()));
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
            setStatus("create_stationbroadcast.host.status.sync_admin_only", StatusKind.WARN);
            return;
        }
        String url = this.audioUrlBox.getValue().trim();
        if (url.isEmpty()) {
            setStatus("create_stationbroadcast.host.status.enter_url", StatusKind.OK);
            return;
        }
        setStatus("create_stationbroadcast.host.status.syncing", StatusKind.WARN);
        PacketDistributor.sendToServer(new BroadcastHostAudioIndexRequestPacket(this.hostPos, url));
    }

    private void play() {
        if (this.selectedStationsPage2.isEmpty()) {
            setStatus("create_stationbroadcast.host.status.select_play_area", StatusKind.OK);
            return;
        }
        String preset = currentPresetToken();
        if (preset.isEmpty()) {
            setStatus("create_stationbroadcast.host.status.select_audio", StatusKind.OK);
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
            "",
            0,
            targets));

        setStatus(targets.isEmpty()
            ? "create_stationbroadcast.host.status.no_speaker_local"
            : "create_stationbroadcast.host.status.playing", StatusKind.OK, preset);
    }

    private void stopPlay() {
        long session = AnnouncementSequencer.currentSession();
        if (session != -1L)
            PacketDistributor.sendToServer(new com.trainbroadcast.network.AnnouncementFinishedPacket(session));
        AnnouncementSequencer.stop();
        setStatus("create_stationbroadcast.host.status.stopped", StatusKind.OK);
    }

    private void applyAudioIndex(BroadcastHostAudioIndexDataPacket packet) {
        if (!this.hostPos.equals(packet.hostPos()))
            return;
        setStatus(packet.notice() == null ? Component.empty() : packet.notice(), StatusKind.OK);
        this.audioVersion = packet.version();
        if (packet.success()) {
            this.audioTokens = packet.categorizedTokens();
            if (this.audioUrlBox != null)
                this.audioUrlBox.setValue(packet.sourceUrl());
            ensureSelectedPreset();
            flushHostConfigSave(false);
            if (!this.presetTokens.isEmpty())
                setStatus("create_stationbroadcast.host.status.recognized", StatusKind.OK, this.presetTokens.size());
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
            return Component.translatable("create_stationbroadcast.host.summary.none").getString();
        if (this.selectedStationsPage2.size() <= 3)
            return this.selectedStationsPage2.stream()
                .map(StationDirectory::regionDisplayName)
                .collect(java.util.stream.Collectors.joining(", "));
        return Component.translatable("create_stationbroadcast.host.summary.stations", this.selectedStationsPage2.size()).getString();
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

    private void setStatus(String key, StatusKind kind, Object... args) {
        this.status = Component.translatable(key, args);
        this.statusKind = kind;
    }

    private void setStatus(Component status, StatusKind kind) {
        this.status = status == null ? Component.empty() : status;
        this.statusKind = kind;
    }

    public String getTemplateValue() { return ""; }
    public void setTemplateValue(String value) {}
    public void setStatus(Component status) {
        this.status = status == null ? Component.empty() : status;
        this.statusKind = StatusKind.OK;
    }
    public void setStatusKey(String key, Object... args) {
        setStatus(key, StatusKind.OK, args);
    }
    protected void saveTemplate() { setStatus("create_stationbroadcast.host.status.deprecated", StatusKind.INFO); }
    public static String eventName(Object ignored) { return Component.translatable("create_stationbroadcast.host.event.preset_audio").getString(); }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
