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

    private static final int BG_IDLE = 0xFF1E222B;
    private static final int BG_HOVER = 0xFF2A2F3A;
    private static final int BG_DISABLED = 0xFF14161C;
    private static final int BORDER_IDLE = 0xFF3A3F4A;
    private static final int BORDER_PRESSED = 0xFFE0A040;
    private static final int BORDER_DISABLED = 0xFF23262D;
    private static final int TEXT_IDLE = 0xFFD6D9E0;
    private static final int TEXT_DISABLED = 0xFF8A8F9A;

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
        boolean pressed = hovered && org.lwjgl.glfw.GLFW.glfwGetMouseButton(
            Minecraft.getInstance().getWindow().getWindow(),
            org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT) == org.lwjgl.glfw.GLFW.GLFW_PRESS;

        int bg = !this.active ? BG_DISABLED : hovered ? BG_HOVER : BG_IDLE;
        int border = !this.active ? BORDER_DISABLED : pressed ? BORDER_PRESSED : BORDER_IDLE;
        int text = !this.active ? TEXT_DISABLED : TEXT_IDLE;

        guiGraphics.fill(left, top, right, bottom, bg);
        guiGraphics.fill(left, top, right, top + 1, border);
        guiGraphics.fill(left, bottom - 1, right, bottom, border);
        guiGraphics.fill(left, top, left + 1, bottom, border);
        guiGraphics.fill(right - 1, top, right, bottom, border);

        int alphaText = text | Mth.ceil(this.alpha * 255.0F) << 24;

        var font = Minecraft.getInstance().font;
        String label = this.getMessage().getString();
        int maxTextWidth = this.width - 4;
        if (font.width(label) > maxTextWidth)
            label = font.plainSubstrByWidth(label, Math.max(0, maxTextWidth - font.width(".."))) + "..";

        int textWidth = font.width(label);
        int textX = left + (this.width - textWidth) / 2;
        int textY = top + (this.height - 8) / 2 + 1;

        guiGraphics.drawString(font, label, textX, textY, alphaText, false);
    }
}
