package com.trainbroadcast.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.trainbroadcast.announcement.AudioTemplatePresets;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.network.BroadcastHostPlayPacket;
import com.trainbroadcast.network.BroadcastHostSaveTemplatePacket;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.network.PacketDistributor;

@OnlyIn(Dist.CLIENT)
public class TemplateEditorScreen extends Screen {

    private final BroadcastHostScreen parent;
    private final Map<String, List<String>> categorizedTokens;
    private final AnnouncementType eventType;

    private EditBox templateBox;
    private EditBox searchBox;

    private String currentCategory = "uncategorized";
    private final List<Button> categoryButtons = new ArrayList<>();
    private final List<Button> tokenButtons = new ArrayList<>();

    private int tokenScrollOffset = 0;
    private static final int TOKENS_PER_PAGE = 24;

    public TemplateEditorScreen(BroadcastHostScreen parent, Map<String, List<String>> categorizedTokens, AnnouncementType eventType, String initialTemplate) {
        super(Component.translatable("create_stationbroadcast.template.editor_title"));
        this.parent = parent;
        this.categorizedTokens = categorizedTokens;
        this.eventType = eventType;
        if (!categorizedTokens.isEmpty()) {
            this.currentCategory = categorizedTokens.keySet().iterator().next();
        }
    }

    @Override
    protected void init() {
        int leftWidth = this.width / 2 - 20;
        int rightX = this.width / 2 + 10;
        int rightWidth = this.width / 2 - 30;

        this.templateBox = new EditBox(this.font, 20, 60, leftWidth, 20, Component.translatable("create_stationbroadcast.template.event_template"));
        this.templateBox.setMaxLength(2048);
        this.templateBox.setValue(parent.getTemplateValue());
        this.addRenderableWidget(this.templateBox);

        this.addRenderableWidget(Button.builder(Component.translatable("create_stationbroadcast.template.generate_preset"), button -> {
            List<String> allTokens = new ArrayList<>();
            categorizedTokens.values().forEach(allTokens::addAll);
            String preset = AudioTemplatePresets.build(eventType, allTokens);
            if (!preset.isBlank()) {
                this.templateBox.setValue(preset);
                parent.setStatus(Component.translatable("create_stationbroadcast.template.status_generated"));
            } else {
                parent.setStatus(Component.translatable("create_stationbroadcast.template.status_no_preset"));
            }
        }).bounds(20, 90, leftWidth, 20).build());

        this.addRenderableWidget(Button.builder(Component.translatable("create_stationbroadcast.template.clear"), button -> this.templateBox.setValue(""))
            .bounds(20, 120, leftWidth / 2 - 5, 20).build());

        this.addRenderableWidget(Button.builder(Component.translatable("create_stationbroadcast.template.save_and_return"), button -> {
            parent.setTemplateValue(this.templateBox.getValue());
            parent.saveTemplate();
            this.minecraft.setScreen(parent);
        }).bounds(20, this.height - 40, leftWidth, 20).build());

        int catY = 40;
        int catWidth = 60;
        int index = 0;
        for (String cat : categorizedTokens.keySet()) {
            String catName = cat;
            Button btn = Button.builder(Component.literal(catName), button -> {
                this.currentCategory = catName;
                this.tokenScrollOffset = 0;
                refreshTokens();
            }).bounds(rightX + (index % 3) * (catWidth + 5), catY + (index / 3) * 25, catWidth, 20).build();
            this.categoryButtons.add(btn);
            this.addRenderableWidget(btn);
            index++;
        }

        int searchY = catY + ((categorizedTokens.size() + 2) / 3) * 25 + 10;
        this.searchBox = new EditBox(this.font, rightX, searchY, rightWidth, 16, Component.translatable("create_stationbroadcast.template.search_token"));
        this.searchBox.setResponder(v -> {
            this.tokenScrollOffset = 0;
            refreshTokens();
        });
        this.addRenderableWidget(this.searchBox);

        int tokenTop = searchY + 25;
        int tokenBtnW = (rightWidth - 10) / 3;
        for (int i = 0; i < TOKENS_PER_PAGE; i++) {
            final int slot = i;
            int col = i % 3;
            int row = i / 3;
            Button btn = Button.builder(Component.empty(), button -> appendToken(slot))
                .bounds(rightX + col * (tokenBtnW + 5), tokenTop + row * 22, tokenBtnW, 20).build();
            this.tokenButtons.add(btn);
            this.addRenderableWidget(btn);
        }

        int navY = tokenTop + 8 * 22 + 5;
        this.addRenderableWidget(Button.builder(Component.translatable("create_stationbroadcast.template.prev_page"), button -> {
            this.tokenScrollOffset = Math.max(0, this.tokenScrollOffset - TOKENS_PER_PAGE);
            refreshTokens();
        }).bounds(rightX, navY, 60, 20).build());

        this.addRenderableWidget(Button.builder(Component.translatable("create_stationbroadcast.template.next_page"), button -> {
            if (this.tokenScrollOffset + TOKENS_PER_PAGE < getFilteredTokens().size()) {
                this.tokenScrollOffset += TOKENS_PER_PAGE;
                refreshTokens();
            }
            refreshTokens();
        }).bounds(rightX + rightWidth - 60, navY, 60, 20).build());

        refreshTokens();
    }

    private List<String> getFilteredTokens() {
        if (!categorizedTokens.containsKey(currentCategory)) return List.of();
        String query = searchBox.getValue().trim().toLowerCase(Locale.ROOT);
        List<String> list = categorizedTokens.get(currentCategory);
        if (query.isEmpty()) return list;
        return list.stream().filter(t -> t.toLowerCase(Locale.ROOT).contains(query)).toList();
    }

    private void refreshTokens() {
        for (Button btn : categoryButtons) {
            btn.active = !btn.getMessage().getString().equals(currentCategory);
        }

        List<String> tokens = getFilteredTokens();
        for (int i = 0; i < TOKENS_PER_PAGE; i++) {
            int idx = tokenScrollOffset + i;
            Button btn = tokenButtons.get(i);
            if (idx < tokens.size()) {
                btn.visible = true;
                btn.active = true;
                String t = tokens.get(idx);
                btn.setMessage(Component.literal(t.length() > 10 ? t.substring(0, 9) + "…" : t));
                btn.setTooltip(Tooltip.create(Component.literal(t)));
            } else {
                btn.visible = false;
                btn.active = false;
            }
        }
    }

    private void appendToken(int slot) {
        List<String> tokens = getFilteredTokens();
        int idx = tokenScrollOffset + slot;
        if (idx >= 0 && idx < tokens.size()) {
            String token = tokens.get(idx);
            String current = this.templateBox.getValue();
            this.templateBox.setValue(current.isBlank() ? token : current + " " + token);
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        guiGraphics.fill(0, 0, this.width, this.height, 0xFF1C1C1E);
        guiGraphics.fill(10, 10, this.width / 2 - 10, this.height - 10, 0xFF2C2C2E);
        guiGraphics.fill(this.width / 2 + 5, 10, this.width - 10, this.height - 10, 0xFF2C2C2E);

        guiGraphics.renderOutline(10, 10, this.width / 2 - 20, this.height - 20, 0xFF505050);
        guiGraphics.renderOutline(this.width / 2 + 5, 10, this.width / 2 - 15, this.height - 20, 0xFF505050);

        guiGraphics.drawCenteredString(this.font, Component.translatable("create_stationbroadcast.template.title", parent.eventName(eventType)), this.width / 4, 25, 0xFFD0D0D0);
        guiGraphics.drawCenteredString(this.font, Component.translatable("create_stationbroadcast.template.token_library"), this.width * 3 / 4, 25, 0xFFD0D0D0);

        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }
}
