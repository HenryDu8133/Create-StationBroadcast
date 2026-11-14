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
 * "channels") and the coverage box, entered as the coordinates of two opposite
 * corners. The coordinates are absolute block positions, so the player can
 * reach outside the speaker's own Y level.
 */
@OnlyIn(Dist.CLIENT)
public class SpeakerConfigScreen extends Screen {

    private static final int LABEL_COLOR = 0xE0E0E0;
    private static final int HINT_COLOR = 0x9A9A9A;
    private static final int FIELD_WIDTH = 184;
    private static final int COLUMN_STEP = 62;
    private static final int COLUMN_WIDTH = 58;

    private final BlockPos speakerPos;
    private final String initialCustomName;
    private final List<String> initialStations;
    private final BlockPos initialCorner1;
    private final BlockPos initialCorner2;

    private EditBox nameBox;
    private EditBox stationBox;
    private final EditBox[] cornerBoxes = new EditBox[6];

    public SpeakerConfigScreen(BlockPos speakerPos, String customName, List<String> stations,
                              BlockPos corner1, BlockPos corner2) {
        super(Component.literal("音箱配置"));
        this.speakerPos = speakerPos;
        this.initialCustomName = customName == null ? "" : customName;
        this.initialStations = List.copyOf(stations);
        this.initialCorner1 = corner1;
        this.initialCorner2 = corner2;
    }

    /** Opens the screen from the server packet handler (client thread only). */
    public static void open(SpeakerConfigOpenPacket packet) {
        Minecraft.getInstance().setScreen(new SpeakerConfigScreen(
            packet.pos(), packet.customName(), packet.stations(), packet.corner1(), packet.corner2()));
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

        for (int row = 0; row < 2; row++) {
            BlockPos corner = row == 0 ? this.initialCorner1 : this.initialCorner2;
            int[] coords = {corner.getX(), corner.getY(), corner.getZ()};
            int y = top + 120 + row * 22;
            for (int column = 0; column < 3; column++) {
                EditBox box = new EditBox(this.font, left + column * COLUMN_STEP, y, COLUMN_WIDTH, 18,
                    Component.literal("坐标"));
                box.setMaxLength(12);
                box.setFilter(text -> text.isEmpty() || text.equals("-") || text.matches("-?\\d*"));
                box.setValue(Integer.toString(coords[column]));
                this.cornerBoxes[row * 3 + column] = box;
                this.addRenderableWidget(box);
            }
        }

        int centerX = this.width / 2;
        this.addRenderableWidget(Button.builder(Component.literal("保存"), button -> save())
            .bounds(centerX - 82, top + 170, 80, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("取消"), button -> this.onClose())
            .bounds(centerX + 2, top + 170, 80, 20).build());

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
        guiGraphics.drawString(this.font, Component.literal("覆盖范围（用两个角点坐标表示）"),
            left, top + 94, LABEL_COLOR, false);

        String[] axis = {"X", "Y", "Z"};
        for (int column = 0; column < 3; column++)
            guiGraphics.drawString(this.font, axis[column],
                left + column * COLUMN_STEP + 26, top + 110, HINT_COLOR, false);

        guiGraphics.drawString(this.font, Component.literal("角点1"), left - 54, top + 125, HINT_COLOR, false);
        guiGraphics.drawString(this.font, Component.literal("角点2"), left - 54, top + 147, HINT_COLOR, false);
    }

    private void save() {
        String name = this.nameBox.getValue().trim();
        List<String> stations = new ArrayList<>();
        for (String part : this.stationBox.getValue().split("[,，;；\\s]+")) {
            String st = part.trim();
            if (!st.isEmpty() && !stations.contains(st))
                stations.add(st);
        }

        BlockPos corner1 = readCorner(0, this.initialCorner1);
        BlockPos corner2 = readCorner(3, this.initialCorner2);
        PacketDistributor.sendToServer(
            new UpdateSpeakerPacket(this.speakerPos, name, stations, corner1, corner2));
        this.onClose();
    }

    private BlockPos readCorner(int offset, BlockPos fallback) {
        return new BlockPos(
            readInt(this.cornerBoxes[offset], fallback.getX()),
            readInt(this.cornerBoxes[offset + 1], fallback.getY()),
            readInt(this.cornerBoxes[offset + 2], fallback.getZ()));
    }

    private static int readInt(EditBox box, int fallback) {
        try {
            return Integer.parseInt(box.getValue().trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
