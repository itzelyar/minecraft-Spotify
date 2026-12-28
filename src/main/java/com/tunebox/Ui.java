package com.tunebox;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/** Small helpers for drawing. */
final class Ui {
    static final int BLACK = 0xFF000000, WINDOW = 0x40000000, PANEL = 0x68101316, CARD = 0x80181C20, HOVER = 0x90384048, WHITE = 0xFFFFFFFF, GREY = 0xFFC4CCD3, DARK = 0xA04A535B, GREEN = 0xFF2BD46F, LIGHT_GREEN = 0xFF7CFFB2;

    private Ui() {}

    /** A box with soft corners. */
    static void box(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        g.fill(x + 2, y, x + w - 2, y + 1, color);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, color);
        g.fill(x, y + 2, x + w, y + h - 2, color);
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, color);
        g.fill(x + 2, y + h - 1, x + w - 2, y + h, color);
    }

    static void image(GuiGraphicsExtractor g, Identifier texture, int x, int y, int size, int textureSize, int color) {
        g.blit(RenderPipelines.GUI_TEXTURED, texture, x, y, 0.0F, 0.0F, size, size, textureSize, textureSize, textureSize, textureSize, color);
    }

    static void icon(GuiGraphicsExtractor g, String name, int x, int y, int size) { image(g, Tunebox.id("textures/gui/" + name + ".png"), x, y, size, 64, WHITE); }

    /** A cover, or a note when there is none. */
    static void cover(GuiGraphicsExtractor g, Identifier cover, int x, int y, int size) {
        if (cover != null) {
            image(g, cover, x, y, size, Pictures.SIZE, 0xC8FFFFFF); // you can see a bit through it
            return;
        }
        g.fill(x, y, x + size, y + size, HOVER);
        int s = Math.max(8, size / 2);
        icon(g, "note", x + (size - s) / 2, y + (size - s) / 2, s);
    }

    static void text(GuiGraphicsExtractor g, Font font, String text, int x, int y, int width, int color) {
        String t = font.width(text) <= width ? text : font.plainSubstrByWidth(text, Math.max(0, width - font.width("..."))) + "...";
        g.text(font, t, x, y, color, true);
    }

    static void bigText(GuiGraphicsExtractor g, Font font, String text, int x, int y, int width, int color, float scale) {
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(scale, scale);
        text(g, font, text, 0, 0, (int) (width / scale), color);
        g.pose().popMatrix();
    }

    static void bar(GuiGraphicsExtractor g, int x, int y, int width, int height, double part, int color) {
        g.fill(x, y, x + width, y + height, DARK);
        g.fill(x, y, x + (int) Math.round(width * Math.clamp(part, 0.0, 1.0)), y + height, color);
    }

    static String time(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
