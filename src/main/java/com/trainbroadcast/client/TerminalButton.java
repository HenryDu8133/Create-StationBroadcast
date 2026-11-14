package com.trainbroadcast.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public class TerminalButton extends Button {

    private static final int BG_IDLE = 0xFF16202A;
    private static final int BG_HOVER = 0xFF1F3140;
    private static final int BG_ACTIVE = 0xFF20384B;
    private static final int BG_DISABLED = 0xFF11161C;
    private static final int BORDER_IDLE = 0xFF355064;
    private static final int BORDER_HOVER = 0xFF67C6F3;
    private static final int BORDER_ACTIVE = 0xFF7EE0FF;
    private static final int BORDER_DISABLED = 0xFF2A333B;
    private static final int TEXT_IDLE = 0xFFEAF4FB;
    private static final int TEXT_DISABLED = 0xFF69737C;

    protected TerminalButton(Builder builder) {
        super(builder);
    }

    public static Builder builder(Component message, OnPress onPress) {
        return Button.builder(message, onPress);
    }

    @Override
    protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        int left = this.getX();
        int top = this.getY();
        int right = left + this.width;
        int bottom = top + this.height;

        boolean hovered = this.isHoveredOrFocused();
        boolean activeState = this.active && hovered;

        int bg = !this.active ? BG_DISABLED : activeState ? BG_HOVER : BG_IDLE;
        int border = !this.active ? BORDER_DISABLED : activeState ? BORDER_HOVER : BORDER_IDLE;
        int text = !this.active ? TEXT_DISABLED : TEXT_IDLE;

        guiGraphics.fill(left, top, right, bottom, bg);
        guiGraphics.fill(left, top, right, top + 1, border);
        guiGraphics.fill(left, bottom - 1, right, bottom, border);
        guiGraphics.fill(left, top, left + 1, bottom, border);
        guiGraphics.fill(right - 1, top, right, bottom, border);

        if (this.isHovered) {
            guiGraphics.fill(left + 1, top + 1, right - 1, top + 3, 0x2235D0FF);
        }

        int alphaText = text | Mth.ceil(this.alpha * 255.0F) << 24;
        this.renderScrollingString(guiGraphics, Minecraft.getInstance().font, 6, alphaText);
    }
}
