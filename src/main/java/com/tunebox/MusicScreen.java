package com.tunebox;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The big menu. Left: your playlists. Middle: the song and what you have heard. Top: search. Bottom: the player.
 * Everything that can be clicked is collected while it is drawn, so a button is always exactly where you see it.
 */
public final class MusicScreen extends Screen {
    static boolean isOpen;
    private static String lastSearch = "";

    private record Button(int x, int y, int w, int h, Runnable action) {
        boolean has(double mx, double my) { return mx >= this.x && mx < this.x + this.w && my >= this.y && my < this.y + this.h; }
    }

    private static final int GAP = 5, TOP = 30, BOTTOM = 46, ROW = 26, SONG_ROW = 15;

    private final List<Button> buttons = new ArrayList<>();
    private EditBox search;
    private double scrollLists, scrollSongs;
    private String message = "";
    private long messageUntil;
    private int side;
    private int mouseX, mouseY;

    public MusicScreen() { super(Component.translatable("gui.tunebox.title")); }

    @Override
    protected void init() {
        isOpen = true;
        this.side = Math.clamp(this.width / 4, 92, 170);
        int w = Math.clamp(this.width / 2 - 60, 110, 260);
        this.search = new EditBox(this.font, (this.width - w) / 2 + 20, 11, w - 28, 12, Component.translatable("gui.tunebox.search"));
        this.search.setBordered(false);
        this.search.setMaxLength(200);
        Component hint = Component.translatable("gui.tunebox.search");
        this.search.setHint(this.font.width(hint) < w - 32 ? hint : Component.translatable("gui.tunebox.search_short"));
        this.search.setValue(lastSearch);
        this.search.setResponder(text -> lastSearch = text);
        this.addRenderableWidget(this.search);
    }

    @Override
    public void removed() {
        isOpen = false;
        super.removed();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    private static String tr(String key, Object... values) { return I18n.get("gui.tunebox." + key, values); }

    private void say(String text) {
        this.message = text;
        this.messageUntil = System.currentTimeMillis() + 6000;
    }

    // ------------------------------------------------------------------ what the buttons do

    /** Opens a page in Brave. The old song is paused, so two songs never play at once. */
    private void open(String link) {
        Player.Now now = Player.now;
        if (now != null && now.playing()) Player.send("pause");
        Links.open(link);
        this.say(tr("opened"));
    }

    private void doSearch() {
        String words = this.search.getValue().trim();
        if (words.isEmpty()) return;
        String link = Links.clean(words);
        this.open(link != null ? link : Links.search(words));
    }

    /** Takes the link that you have copied in Spotify. */
    private void addPlaylist() {
        String link = Links.clean(this.minecraft.keyboardHandler.getClipboard());
        if (link == null) {
            this.say(tr("copy_first"));
            return;
        }
        for (Settings.Playlist p : Settings.data.playlists) {
            if (p.link.equals(link)) {
                this.say(tr("already", p.name));
                return;
            }
        }
        Settings.Playlist playlist = new Settings.Playlist();
        playlist.link = link;
        playlist.name = tr("new_playlist", Settings.data.playlists.size() + 1);
        Settings.data.playlists.add(playlist);
        Settings.save();
        this.say(tr("loading"));
        Links.describe(playlist, worked -> {
            Settings.save();
            this.say(worked ? tr("added", playlist.name) : tr("added_private"));
        });
    }

    private void remove(Settings.Playlist playlist) {
        Settings.data.playlists.remove(playlist);
        Settings.save();
        this.say(tr("removed", playlist.name));
    }

    private void moveBox() {
        Settings.data.box = (Settings.data.box + 1) % (Settings.OFF + 1);
        Settings.save();
        this.say(tr("box." + Settings.data.box));
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0) {
            for (Button b : List.copyOf(this.buttons).reversed()) { // what was drawn last is on top
                if (!b.has(event.x(), event.y())) continue;
                this.setFocused(null);
                b.action.run();
                return true;
            }
        }
        if (super.mouseClicked(event, doubleClick)) return true;
        this.setFocused(null);
        return false;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (mx < this.side + GAP) this.scrollLists -= scrollY * ROW;
        else this.scrollSongs -= scrollY * SONG_ROW * 2;
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (this.search.isFocused()) {
            if (event.key() == 257 || event.key() == 335) { // Enter
                this.doSearch();
                return true;
            }
        } else if (Tunebox.openKey.matches(event)) { // the same key closes the menu
            this.onClose();
            return true;
        } else if (event.key() == 32) { // Space
            Player.send("toggle");
            return true;
        }
        return super.keyPressed(event);
    }

    // ------------------------------------------------------------------ drawing

    private boolean over(int x, int y, int w, int h) { return this.mouseX >= x && this.mouseX < x + w && this.mouseY >= y && this.mouseY < y + h; }

    private void click(int x, int y, int w, int h, Runnable action) { this.buttons.add(new Button(x, y, w, h, action)); }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) { g.fill(0, 0, this.width, this.height, 0xF0000000); }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        this.buttons.clear();
        this.top(g);
        this.playlists(g, GAP, TOP, this.side, this.height - TOP - BOTTOM - GAP);
        this.middle(g, this.side + GAP * 2, TOP, this.width - this.side - GAP * 3, this.height - TOP - BOTTOM - GAP);
        this.player(g, this.height - BOTTOM);
        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private void top(GuiGraphicsExtractor g) {
        Ui.icon(g, "logo", 7, 7, 16);
        if (this.width > 330) Ui.text(g, this.font, "Tunebox", 27, 11, 60, Ui.WHITE);
        int x = this.search.getX() - 20, w = this.search.getWidth() + 28;
        Ui.box(g, x, 5, w, 20, this.search.isFocused() ? Ui.HOVER : Ui.CARD);
        Ui.icon(g, "search", x + 6, 10, 10);
        int right = this.width - 24;
        if (this.over(right, 6, 18, 18)) Ui.box(g, right, 6, 18, 18, Ui.HOVER);
        Ui.icon(g, "close", right + 4, 10, 10);
        this.click(right, 6, 18, 18, this::onClose);
        right -= 22;
        if (this.over(right, 6, 18, 18)) {
            Ui.box(g, right, 6, 18, 18, Ui.HOVER);
            g.setTooltipForNextFrame(this.font, Component.translatable("gui.tunebox.box"), this.mouseX, this.mouseY);
        }
        Ui.icon(g, Settings.data.box == Settings.OFF ? "box_off" : "box", right + 3, 9, 12);
        this.click(right, 6, 18, 18, this::moveBox);
    }

    private void playlists(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Ui.box(g, x, y, w, h, Ui.PANEL);
        Ui.text(g, this.font, tr("playlists"), x + 7, y + 8, w - 32, Ui.WHITE);
        int plus = x + w - 22;
        Ui.box(g, plus, y + 4, 16, 16, this.over(plus, y + 4, 16, 16) ? Ui.LIGHT_GREEN : Ui.GREEN);
        Ui.icon(g, "plus", plus + 4, y + 8, 8);
        if (this.over(plus, y + 4, 16, 16)) g.setTooltipForNextFrame(this.font, Component.translatable("gui.tunebox.add"), this.mouseX, this.mouseY);
        this.click(plus, y + 4, 16, 16, this::addPlaylist);

        int top = y + 24, bottom = y + h - 3, rows = Settings.data.playlists.size() + 1;
        this.scrollLists = Math.clamp(this.scrollLists, 0.0, Math.max(0.0, rows * ROW - (bottom - top)));
        g.enableScissor(x, top, x + w, bottom);
        for (int i = 0; i < rows; i++) {
            int ry = top + i * ROW - (int) this.scrollLists;
            if (ry + ROW <= top || ry >= bottom) continue;
            boolean over = this.over(x + 3, Math.max(top, ry), w - 6, Math.min(bottom, ry + ROW) - Math.max(top, ry));
            if (over) Ui.box(g, x + 3, ry, w - 6, ROW - 1, Ui.HOVER);
            int visible = Math.min(bottom, ry + ROW) - Math.max(top, ry);
            if (i == 0) { // always there
                Ui.icon(g, "heart", x + 6, ry + 3, 20);
                Ui.text(g, this.font, tr("liked"), x + 30, ry + 9, w - 38, Ui.WHITE);
                this.click(x + 3, Math.max(top, ry), w - 6, visible, () -> this.open(Links.LIKED));
                continue;
            }
            Settings.Playlist p = Settings.data.playlists.get(i - 1);
            Ui.cover(g, Pictures.ofLink(p.cover), x + 6, ry + 3, 20);
            Ui.text(g, this.font, p.name, x + 30, ry + 9, w - 38 - (over ? 14 : 0), Ui.WHITE);
            this.click(x + 3, Math.max(top, ry), w - 6, visible, () -> this.open(p.link));
            if (over) {
                Ui.icon(g, "close", x + w - 17, ry + 9, 8);
                this.click(x + w - 21, Math.max(top, ry), 16, visible, () -> this.remove(p));
            }
        }
        g.disableScissor();
        if (Settings.data.playlists.isEmpty()) {
            int ty = top + ROW + 6;
            for (var line : this.font.split(Component.translatable("gui.tunebox.how"), w - 14)) {
                if (ty + 9 > bottom) break;
                g.text(this.font, line, x + 7, ty, Ui.GREY, false);
                ty += 10;
            }
        }
    }

    private void middle(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Ui.box(g, x, y, w, h, Ui.PANEL);
        Player.Now now = Player.now;
        int size = Math.clamp(h / 2 - 14, 40, 110), textX = x + size + 18, room = w - size - 26;
        if (now != null && !now.title().isBlank()) {
            Ui.cover(g, Pictures.ofSong(now.key()), x + 8, y + 8, size);
            int ty = y + 8 + Math.max(0, size / 2 - 22);
            Ui.text(g, this.font, tr(now.playing() ? "playing" : "paused", now.appName()), textX, ty, room, Ui.GREEN);
            Ui.bigText(g, this.font, now.title(), textX, ty + 13, room, Ui.WHITE, room > 150 ? 1.6F : 1.2F);
            Ui.text(g, this.font, now.artist(), textX, ty + 31, room, Ui.GREY);
        } else {
            Ui.cover(g, null, x + 8, y + 8, size);
            String key = switch (Player.status) {
                case STARTING -> "starting";
                case NOT_WINDOWS -> "not_windows";
                case BROKEN -> "broken";
                case READY -> "nothing";
            };
            int ty = y + 10;
            for (var line : this.font.split(Component.translatable("gui.tunebox." + key), room)) {
                if (ty > y + size - 20) break;
                g.text(this.font, line, textX, ty, Ui.WHITE, false);
                ty += 10;
            }
            if (Player.status == Player.Status.READY) {
                String text = tr("open");
                int bw = this.font.width(text) + 16, by = Math.min(ty + 5, y + size - 8);
                Ui.box(g, textX, by, bw, 16, this.over(textX, by, bw, 16) ? Ui.LIGHT_GREEN : Ui.GREEN);
                g.text(this.font, text, textX + 8, by + 4, Ui.BLACK, false);
                this.click(textX, by, bw, 16, () -> this.open(Links.HOME));
            }
        }

        boolean speaking = System.currentTimeMillis() < this.messageUntil;
        int top = y + size + 16;
        Ui.text(g, this.font, tr("history"), x + 8, top, w - 16, Ui.WHITE);
        top += 13;
        int bottom = y + h - (speaking ? 20 : 4), rows = Settings.data.history.size();
        this.scrollSongs = Math.clamp(this.scrollSongs, 0.0, Math.max(0.0, rows * SONG_ROW - (bottom - top)));
        if (bottom > top) {
            g.enableScissor(x, top, x + w, bottom);
            for (int i = 0; i < rows; i++) {
                int ry = top + i * SONG_ROW - (int) this.scrollSongs;
                if (ry + SONG_ROW <= top || ry >= bottom) continue;
                Settings.Song song = Settings.data.history.get(i);
                int from = Math.max(top, ry), visible = Math.min(bottom, ry + SONG_ROW) - from, half = (w - 34) * 3 / 5;
                if (this.over(x + 4, from, w - 8, visible)) Ui.box(g, x + 4, ry, w - 8, SONG_ROW, Ui.HOVER);
                Ui.text(g, this.font, String.valueOf(i + 1), x + 8, ry + 4, 14, Ui.GREY);
                Ui.text(g, this.font, song.title, x + 26, ry + 4, half - 6, Ui.WHITE);
                Ui.text(g, this.font, song.artist, x + 26 + half, ry + 4, w - 34 - half, Ui.GREY);
                this.click(x + 4, from, w - 8, visible, () -> this.open(Links.search(song.title + " " + song.artist)));
            }
            g.disableScissor();
            if (rows == 0) Ui.text(g, this.font, tr("no_history"), x + 8, top + 3, w - 16, Ui.GREY);
        }
        if (speaking) {
            Ui.box(g, x + 4, y + h - 18, w - 8, 15, Ui.CARD);
            Ui.text(g, this.font, this.message, x + 10, y + h - 14, w - 20, Ui.LIGHT_GREEN);
        }
    }

    private void player(GuiGraphicsExtractor g, int y) {
        Player.Now now = Player.now;
        boolean on = now != null;
        if (on && !now.title().isBlank()) {
            Ui.cover(g, Pictures.ofSong(now.key()), 8, y + 5, 34);
            int room = Math.max(20, this.width / 2 - Math.clamp(this.width / 3, 100, 300) / 2 - 36 - 48); // up to the time
            Ui.text(g, this.font, now.title(), 48, y + 12, room, Ui.WHITE);
            Ui.text(g, this.font, now.artist(), 48, y + 24, room, Ui.GREY);
        }
        int cx = this.width / 2;
        boolean overPlay = this.over(cx - 10, y + 3, 20, 20);
        Ui.icon(g, on ? overPlay ? "circle_hover" : "circle" : "circle_off", cx - 10, y + 3, 20);
        Ui.icon(g, on && now.playing() ? "pause" : "play", cx - 5, y + 8, 10);
        this.click(cx - 10, y + 3, 20, 20, () -> Player.send("toggle"));
        this.control(g, "back", cx - 32, y + 5, "back");
        this.control(g, "next", cx + 16, y + 5, "next");
        if (on && now.canShuffle()) this.control(g, now.shuffle() ? "shuffle_on" : "shuffle", cx - 54, y + 5, "shuffle");
        if (on && now.canRepeat()) this.control(g, now.repeat().equals("Track") ? "repeat_one" : now.repeat().equals("List") ? "repeat_on" : "repeat", cx + 38, y + 5, "repeat");

        int bw = Math.clamp(this.width / 3, 100, 300), bx = cx - bw / 2, by = y + 33;
        long length = on ? now.length() : 0, position = on ? now.positionNow() : 0;
        boolean seek = on && now.canSeek() && length > 0, overBar = seek && this.over(bx, by - 4, bw, 11);
        Ui.bar(g, bx, by, bw, 3, length > 0 ? (double) position / length : 0.0, overBar ? Ui.LIGHT_GREEN : Ui.GREEN);
        String a = Ui.time(position), b = Ui.time(length);
        g.text(this.font, a, bx - 5 - this.font.width(a), by - 3, Ui.GREY, false);
        g.text(this.font, b, bx + bw + 5, by - 3, Ui.GREY, false);
        if (seek) this.click(bx, by - 4, bw, 11, () -> Player.send("seek " + (long) (length * Math.clamp((this.mouseX - bx) / (double) bw, 0.0, 1.0))));
    }

    private void control(GuiGraphicsExtractor g, String icon, int x, int y, String command) {
        if (this.over(x, y, 16, 16)) Ui.box(g, x, y, 16, 16, Ui.HOVER);
        Ui.icon(g, icon, x + 3, y + 3, 10);
        this.click(x, y, 16, 16, () -> Player.send(command));
    }
}
