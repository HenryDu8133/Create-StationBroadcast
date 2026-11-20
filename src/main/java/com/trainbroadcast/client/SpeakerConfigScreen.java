package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.network.SpeakerConfigOpenPacket;
import com.trainbroadcast.network.UpdateSpeakerPacket;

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
 * Speaker configuration screen. Configuration only - nothing here starts or
 * stops playback.
 *
 * <p>Two things can be edited: the list of bound station names (the speaker's
 * "channels") and this speaker's own volume multiplier. Playback itself uses
 * the speaker position as the sound source, so no coverage box is configured.
 */
@OnlyIn(Dist.CLIENT)
public class SpeakerConfigScreen extends Screen {

    private static final int LABEL_COLOR = 0xE0E0E0;
    private static final int FIELD_WIDTH = 184;

    private final BlockPos speakerPos;
    private final String initialCustomName;
    private final List<String> initialStations;
    private final BlockPos initialCorner1;
    private final BlockPos initialCorner2;
    private final float initialVolume;

    private EditBox nameBox;
    private EditBox stationBox;
    private EditBox volumeBox;

    public SpeakerConfigScreen(BlockPos speakerPos, String customName, List<String> stations,
                              BlockPos corner1, BlockPos corner2, float volume) {
        super(Component.literal("音箱配置"));
        this.speakerPos = speakerPos;
        this.initialCustomName = customName == null ? "" : customName;
        this.initialStations = List.copyOf(stations);
        this.initialCorner1 = corner1;
        this.initialCorner2 = corner2;
        this.initialVolume = volume;
    }

    /** Opens the screen from the server packet handler (client thread only). */
    public static void open(SpeakerConfigOpenPacket packet) {
        Minecraft.getInstance().setScreen(new SpeakerConfigScreen(
            packet.pos(), packet.customName(), packet.stations(), packet.corner1(), packet.corner2(),
            packet.volume()));
    }

    private int top() {
        return this.height / 2 - 95;
    }

    private int fieldLeft() {
        return this.width / 2 - FIELD_WIDTH / 2;
    }

    @Override
    protected void init() {
        int left = fieldLeft();
        int top = top() - 20;

        this.nameBox = new EditBox(this.font, left, top + 26, FIELD_WIDTH, 18,
            Component.literal("名称"));
        this.nameBox.setMaxLength(64);
        this.nameBox.setValue(this.initialCustomName);
        this.addRenderableWidget(this.nameBox);

        this.stationBox = new EditBox(this.font, left, top + 66, FIELD_WIDTH, 18,
            Component.literal("频道"));
        this.stationBox.setMaxLength(512);
        this.stationBox.setValue(String.join(", ", this.initialStations));
        this.addRenderableWidget(this.stationBox);

        this.volumeBox = new EditBox(this.font, left, top + 106, FIELD_WIDTH, 18,
            Component.literal("音量%"));
        this.volumeBox.setMaxLength(3);
        this.volumeBox.setFilter(text -> text.isEmpty() || text.matches("\\d{0,3}"));
        this.volumeBox.setValue(Integer.toString(Math.round(this.initialVolume * 100)));
        this.addRenderableWidget(this.volumeBox);

        int centerX = this.width / 2;
        this.addRenderableWidget(Button.builder(Component.literal("保存"), button -> save())
            .bounds(centerX - 82, top + 146, 80, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("取消"), button -> this.onClose())
            .bounds(centerX + 2, top + 146, 80, 20).build());

        this.setInitialFocus(this.nameBox);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.render(guiGraphics, mouseX, mouseY, partialTick);

        int left = fieldLeft();
        int top = top() - 20;
        int centerX = this.width / 2;

        guiGraphics.drawCenteredString(this.font, this.title, centerX, top, 0xFFFFFF);
        guiGraphics.drawString(this.font, Component.literal("名称（可选自定义名称）"),
            left, top + 16, LABEL_COLOR, false);
        guiGraphics.drawString(this.font, Component.literal("频道（站点名，用逗号分隔）"),
            left, top + 56, LABEL_COLOR, false);
        guiGraphics.drawString(this.font, Component.literal("音量（百分比，100 = 原始音量）"),
            left, top + 96, LABEL_COLOR, false);
    }

    private void save() {
        String name = this.nameBox.getValue().trim();
        List<String> stations = new ArrayList<>();
        for (String part : this.stationBox.getValue().split("[,，;；\\s]+")) {
            String st = part.trim();
            if (!st.isEmpty() && !stations.contains(st))
                stations.add(st);
        }

        float volume = readPercent(this.volumeBox, this.initialVolume);
        PacketDistributor.sendToServer(
            new UpdateSpeakerPacket(this.speakerPos, name, stations,
                this.initialCorner1, this.initialCorner2, volume));
        this.onClose();
    }

    private static float readPercent(EditBox box, float fallback) {
        try {
            int percent = Integer.parseInt(box.getValue().trim());
            return Math.max(0.0F, Math.min(2.0F, percent / 100.0F));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
