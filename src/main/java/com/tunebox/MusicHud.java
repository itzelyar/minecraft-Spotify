package com.tunebox;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** The small box on the screen while you play. */
final class MusicHud {
    private static final int WIDTH = 134, HEIGHT = 32;

    private MusicHud() {}

    static void draw(GuiGraphicsExtractor g, DeltaTracker delta) {
        Player.Now now = Player.now;
        int place = Settings.data.box;
        if (now == null || place == Settings.OFF || MusicScreen.isOpen || now.title().isBlank()) return;
        Font font = Minecraft.getInstance().font;
        int x = place % 2 == 0 ? 4 : g.guiWidth() - WIDTH - 4, y = place < 2 ? 4 : g.guiHeight() - HEIGHT - 4;
        Ui.box(g, x, y, WIDTH, HEIGHT, 0xD0121417);
        Ui.cover(g, Pictures.ofSong(now.key()), x + 4, y + 4, 24);
        int left = x + 32, room = WIDTH - 32 - 5;
        Ui.text(g, font, now.title(), left, y + 5, room, now.playing() ? Ui.WHITE : Ui.GREY);
        Ui.text(g, font, now.artist(), left, y + 15, room, Ui.GREY);
        if (now.length() > 0) Ui.bar(g, left, y + 26, room, 2, (double) now.positionNow() / now.length(), now.playing() ? Ui.GREEN : Ui.GREY);
    }
}
