package com.tunebox;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The menu: a small window that you can see through. Left: your playlists and folders. Middle: the song and what you have
 * heard, or a folder. Top: search. Bottom: the player.
 * Everything that can be clicked is collected while it is drawn, so a button is always exactly where you see it.
 * Everything that opens the browser needs a double click.
 */
public final class MusicScreen extends Screen {
    static boolean isOpen;
    private static String lastSearch = "";

    private enum Page { HOME, FOLDER, CHOOSE, FILES, PLAYED }

    // these stay when the menu is closed, so you can go on after a fight
    private static Page page = Page.HOME;
    private static Settings.Folder folder;
    /** The song that is looking for a folder. */
    private static Settings.Song chosen;
    /** The folder on the computer that you are looking at. */
    private static Path place = Songs.FOLDER;
    private static MusicScreen shown;
    private int looks;

    private record Button(int x, int y, int w, int h, Runnable action) {
        boolean has(double mx, double my) { return mx >= this.x && mx < this.x + this.w && my >= this.y && my < this.y + this.h; }
    }

    private static final int WIDTH = 336, HEIGHT = 206, GAP = 4, TOP = 26, BOTTOM = 40, ROW = 20, SONG_ROW = 14, DOUBLE_CLICK = 450;

    private final List<Button> buttons = new ArrayList<>();
    private EditBox search, name;
    private double scrollLists, scrollSongs;
    private String message = "", scrolledTo = "";
    private long messageUntil;
    private int left, top, wide, high, side;
    private int mouseX, mouseY;
    // the first click of a double click
    private String clicked = "";
    private long clickedAt;
    // the players that were already here when you opened the menu
    private Set<UUID> known;
    private int lastHurt;

    public MusicScreen() { super(Component.translatable("gui.tunebox.title")); }

    @Override
    protected void init() {
        isOpen = true;
        shown = this;
        this.wide = Math.min(WIDTH, this.width - 8);
        this.high = Math.min(HEIGHT, this.height - 8);
        this.left = (this.width - this.wide) / 2;
        this.top = (this.height - this.high) / 2;
        this.side = Math.clamp(this.wide * 3 / 10, 80, 104);

        int w = this.wide - 176;
        this.search = this.field(this.left + 90, this.top + 9, w, 200, "search");
        this.search.setValue(lastSearch);
        this.search.setResponder(text -> lastSearch = text);
        this.name = this.field(this.left + this.side + GAP * 2 + 24, this.top + TOP + 7, this.wide - this.side - GAP * 3 - 62, 40, "folder_name");
        if (folder != null && !Settings.data.folders.contains(folder)) folder = null;
        if (page == Page.FOLDER && folder == null || page == Page.CHOOSE && chosen == null) page = Page.HOME;
        this.name.setValue(folder == null ? "" : folder.name);
        this.name.setResponder(text -> { if (folder != null) folder.name = text; });
        this.name.visible = page == Page.FOLDER;
    }

    private EditBox field(int x, int y, int w, int length, String hint) {
        Component text = Component.translatable("gui.tunebox." + hint);
        EditBox box = new EditBox(this.font, x, y, w, 12, text);
        box.setBordered(false);
        box.setMaxLength(length);
        box.setHint(text.copy().withStyle(s -> s.withColor(0xC4CCD3)));
        return this.addRenderableWidget(box);
    }

    @Override
    public void removed() {
        isOpen = false;
        shown = null;
        Settings.save();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    static String tr(String key, Object... values) { return I18n.get("gui.tunebox." + key, values); }

    private void say(String text) {
        this.message = text;
        this.messageUntil = System.currentTimeMillis() + 5000;
    }

    /** For messages from other places. */
    static void tell(String text) {
        if (shown != null) shown.say(text);
        else MusicHud.say(text);
    }

    private void go(Page to, Settings.Folder which) {
        page = to;
        folder = which;
        this.scrollSongs = 0.0;
        this.scrolledTo = "";
        this.setFocused(null);
        this.name.setValue(which == null ? "" : which.name);
        this.name.moveCursorToStart(false);
        this.name.visible = to == Page.FOLDER;
    }

    // ------------------------------------------------------------------ fights

    /** Closes the menu when a player that you can see comes close, or when somebody hits you. */
    @Override
    public void tick() {
        super.tick();
        if (page == Page.FILES && this.looks++ % 30 == 0) { // new files are there by themselves
            if (!Files.isDirectory(place)) place = Songs.FOLDER;
            Songs.look(place);
        }
        if (page == Page.PLAYED && this.looks++ % 60 == 0) Songs.lookPlayed();
        var me = this.minecraft.player;
        if (me == null || this.minecraft.level == null) return;
        boolean hurt = me.hurtTime > this.lastHurt, first = this.known == null;
        this.lastHurt = me.hurtTime;
        if (first) this.known = new HashSet<>();
        String who = null;
        double near = Settings.data.closeBlocks;
        for (var other : this.minecraft.level.players()) {
            if (other == me) continue;
            double distance = other.distanceTo(me);
            if (distance > near + 4.0) this.known.remove(other.getUUID()); // when he comes back, it counts again
            if (distance > near || other.isSpectator() || !other.isAlive() || other.isInvisibleTo(me) || !me.hasLineOfSight(other)) continue;
            if (this.known.add(other.getUUID()) && !first) who = other.getName().getString();
        }
        if (!Settings.data.closeForPlayers || who == null && (!hurt || first)) return;
        MusicHud.say(who != null ? tr("player_close", who) : tr("hurt"));
        this.onClose();
    }

    // ------------------------------------------------------------------ what the buttons do

    /** True when this is the second click on the same thing. */
    private boolean twice(String what, String hint) {
        long now = System.currentTimeMillis();
        boolean second = this.clicked.equals(what) && now - this.clickedAt < DOUBLE_CLICK;
        this.clicked = second ? "" : what;
        this.clickedAt = now;
        if (!second) this.say(tr(hint));
        return second;
    }

    /** Opens a page in Brave with a double click. The old song is paused, so two songs never play at once. */
    private void open(String link) {
        if (!this.twice(link, "twice")) return;
        Player.Now now = Player.now();
        if (now != null && now.playing()) Player.send("pause");
        Links.open(link);
        this.say(tr("opened"));
    }

    /** Goes to this song with next and back when we know the way. If not, it opens in the browser. */
    private void pick(Settings.Song song) {
        if (Jumper.distance(song) != null) Jumper.to(song);
        else this.open(song.page());
    }

    private void doSearch() {
        String words = this.search.getValue().trim();
        if (words.isEmpty()) return;
        String link = Links.clean(words);
        this.open(link != null ? link : Links.search(words));
        if (!this.clicked.isEmpty()) this.say(tr("enter_twice"));
    }

    private String copiedLink() { return Links.clean(this.minecraft.keyboardHandler.getClipboard()); }

    /** Takes the link that you have copied in Spotify. */
    private void addPlaylist() {
        String link = this.copiedLink();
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

    private Settings.Folder newFolder() {
        Settings.Folder f = new Settings.Folder();
        f.name = tr("new_folder", Settings.data.folders.size() + 1);
        Settings.data.folders.add(f);
        Settings.save();
        return f;
    }

    private void deleteFolder() {
        if (!this.twice("delete", "delete_twice")) return;
        this.say(tr("removed", folder.name));
        Settings.data.folders.remove(folder);
        Settings.save();
        this.go(Page.HOME, null);
    }

    private void choose(Settings.Song song) {
        chosen = song;
        this.go(Page.CHOOSE, null);
    }

    private void put(Settings.Song song, Settings.Folder into) {
        for (Settings.Song s : into.songs) {
            if (s.isSame(song)) {
                this.say(tr("already", song.title));
                return;
            }
        }
        into.songs.add(Settings.Song.of(song.title, song.artist, song.link));
        Settings.save();
        this.say(tr("put", song.title, into.name));
    }

    /** Puts the song into this folder whose link you have copied. That opens exactly this song later. */
    private void putCopied() {
        String link = this.copiedLink();
        if (link == null || !link.contains("/track/")) {
            this.say(tr("copy_song"));
            return;
        }
        Settings.Folder into = folder;
        this.say(tr("loading"));
        Links.ask(link, (title, cover) -> this.put(Settings.Song.of(title == null ? tr("a_song") : title, "", link), into));
    }

    private void goFiles(Path folder) {
        place = folder;
        this.go(Page.FILES, null);
        Songs.look(folder);
    }

    /** Opens the folder on your computer, like the button for resource packs. */
    private void openPlace() {
        Songs.prepare();
        Util.getPlatform().openFile((Files.isDirectory(place) ? place : Songs.FOLDER).toFile());
        this.say(tr("folder_opened"));
    }

    /** You can also drop music files on the window. */
    @Override
    public void onFilesDrop(List<Path> files) {
        if (page != Page.FILES) this.goFiles(Songs.FOLDER);
        Songs.prepare();
        Songs.add(List.copyOf(files), place);
    }

    private void moveBox() {
        Settings.data.box = (Settings.data.box + 1) % (Settings.OFF + 1);
        Settings.save();
        this.say(tr("box." + Settings.data.box));
    }

    private void switchClose() {
        Settings.data.closeForPlayers = !Settings.data.closeForPlayers;
        Settings.save();
        this.say(tr(Settings.data.closeForPlayers ? "close_on" : "close_off"));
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
        if (mx < this.left + this.side + GAP) this.scrollLists -= scrollY * ROW;
        else this.scrollSongs -= scrollY * SONG_ROW * 2;
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        boolean enter = event.key() == 257 || event.key() == 335;
        if (this.search.isFocused()) {
            if (enter) {
                this.doSearch();
                return true;
            }
        } else if (this.name.isFocused()) {
            if (enter) {
                this.setFocused(null);
                Settings.save();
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

    /** No dark background: you still see your enemy. */
    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) { }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        this.buttons.clear();
        Ui.box(g, this.left, this.top, this.wide, this.high, Ui.WINDOW);
        this.head(g);
        int y = this.top + TOP, h = this.high - TOP - BOTTOM;
        this.lists(g, this.left + GAP, y, this.side, h);
        int x = this.left + this.side + GAP * 2, w = this.wide - this.side - GAP * 3;
        Ui.box(g, x, y, w, h, Ui.PANEL);
        boolean speaking = System.currentTimeMillis() < this.messageUntil;
        int room = h - (speaking ? 18 : 3);
        switch (page) {
            case HOME -> this.home(g, x, y, w, room);
            case FOLDER -> this.folder(g, x, y, w, room);
            case CHOOSE -> this.choose(g, x, y, w, room);
            case FILES -> this.files(g, x, y, w, room);
            case PLAYED -> this.played(g, x, y, w, room);
        }
        if (speaking) {
            Ui.box(g, x + 3, y + h - 16, w - 6, 14, Ui.CARD);
            Ui.text(g, this.font, this.message, x + 8, y + h - 13, w - 16, Ui.LIGHT_GREEN);
        }
        this.player(g, this.top + this.high - BOTTOM);
        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    /** A small button with a picture, and a text when the mouse is on it. */
    private void small(GuiGraphicsExtractor g, String icon, int x, int y, int size, String tooltip, Runnable action) {
        if (this.over(x, y, size, size)) {
            Ui.box(g, x, y, size, size, Ui.HOVER);
            if (tooltip != null) g.setTooltipForNextFrame(this.font, Component.literal(tooltip), this.mouseX, this.mouseY);
        }
        else if (tooltip != null) Ui.box(g, x, y, size, size, Ui.CARD);
        int s = size - 6;
        Ui.icon(g, icon, x + 3, y + 3, s);
        this.click(x, y, size, size, action);
    }

    private void green(GuiGraphicsExtractor g, String icon, int x, int y, String tooltip, Runnable action) {
        boolean over = this.over(x, y, 14, 14);
        Ui.box(g, x, y, 14, 14, over ? Ui.LIGHT_GREEN : Ui.GREEN);
        Ui.icon(g, icon, x + 3, y + 3, 8);
        if (over) g.setTooltipForNextFrame(this.font, Component.literal(tooltip), this.mouseX, this.mouseY);
        this.click(x, y, 14, 14, action);
    }

    private void head(GuiGraphicsExtractor g) {
        int x = this.left, y = this.top;
        Ui.icon(g, "logo", x + 6, y + 6, 14);
        Ui.text(g, this.font, "Tunebox", x + 23, y + 9, 46, Ui.WHITE);
        int sx = this.search.getX() - 18, sw = this.search.getWidth() + 24;
        Ui.box(g, sx, y + 5, sw, 16, this.search.isFocused() ? Ui.HOVER : Ui.CARD);
        Ui.icon(g, "search", sx + 5, y + 8, 9);
        int right = x + this.wide - 20;
        this.small(g, "close", right, y + 5, 16, null, this::onClose);
        this.small(g, Settings.data.box == Settings.OFF ? "box_off" : "box", right - 18, y + 5, 16, tr("box"), this::moveBox);
        this.small(g, Settings.data.closeForPlayers ? "sword_on" : "sword", right - 36, y + 5, 16, tr("close", tr(Settings.data.closeForPlayers ? "on" : "off")), this::switchClose);
    }

    /** One line on the left side. Returns true when the mouse is on it. */
    private boolean line(GuiGraphicsExtractor g, int x, int w, int y, int from, int to, Runnable action) {
        int a = Math.max(from, y), b = Math.min(to, y + ROW);
        boolean over = this.over(x + 2, a, w - 4, b - a);
        if (over) Ui.box(g, x + 2, y, w - 4, ROW - 1, Ui.HOVER);
        this.click(x + 2, a, w - 4, b - a, action);
        return over;
    }

    private void lists(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Ui.box(g, x, y, w, h, Ui.PANEL);
        Ui.text(g, this.font, tr("library"), x + 6, y + 6, w - 42, Ui.WHITE);
        this.green(g, "plus", x + w - 18, y + 3, tr("add"), this::addPlaylist);
        this.green(g, "folder_plus", x + w - 34, y + 3, tr("add_folder"), () -> {
            this.go(Page.FOLDER, this.newFolder());
            this.setFocused(this.name);
            this.name.moveCursorToEnd(false);
            this.name.setHighlightPos(0);
        });

        List<Settings.Folder> folders = Settings.data.folders;
        List<Settings.Playlist> playlists = Settings.data.playlists;
        int from = y + 20, to = y + h - 3, fixed = 3, rows = fixed + folders.size() + playlists.size();
        this.scrollLists = Math.clamp(this.scrollLists, 0.0, Math.max(0.0, rows * ROW - (to - from)));
        g.enableScissor(x, from, x + w, to);
        for (int i = 0; i < rows; i++) {
            int ry = from + i * ROW - (int) this.scrollLists;
            if (ry + ROW <= from || ry >= to) continue;
            if (i == 0) { // your own files, always there
                this.line(g, x, w, ry, from, to, () -> this.goFiles(Songs.FOLDER));
                Ui.icon(g, "files", x + 4, ry + 2, 15);
                Ui.text(g, this.font, tr("files"), x + 23, ry + 6, w - 28, page == Page.FILES ? Ui.LIGHT_GREEN : Ui.WHITE);
            } else if (i == 1) { // everything you have played, like one long playlist
                this.line(g, x, w, ry, from, to, () -> this.go(Page.PLAYED, null));
                Ui.icon(g, "played", x + 4, ry + 2, 15);
                Ui.text(g, this.font, tr("played"), x + 23, ry + 6, w - 28, page == Page.PLAYED ? Ui.LIGHT_GREEN : Ui.WHITE);
            } else if (i == 2) {
                this.line(g, x, w, ry, from, to, () -> this.open(Links.LIKED));
                Ui.icon(g, "heart", x + 4, ry + 2, 15);
                Ui.text(g, this.font, tr("liked"), x + 23, ry + 6, w - 28, Ui.WHITE);
            } else if (i < fixed + folders.size()) {
                Settings.Folder f = folders.get(i - fixed);
                this.line(g, x, w, ry, from, to, () -> this.go(Page.FOLDER, f));
                Ui.icon(g, "folder", x + 4, ry + 2, 15);
                Ui.text(g, this.font, f.name, x + 23, ry + 6, w - 28, page == Page.FOLDER && folder == f ? Ui.LIGHT_GREEN : Ui.WHITE);
            } else {
                Settings.Playlist p = playlists.get(i - fixed - folders.size());
                boolean over = this.line(g, x, w, ry, from, to, () -> this.open(p.link));
                Ui.cover(g, Pictures.ofLink(p.cover), x + 4, ry + 2, 15);
                Ui.text(g, this.font, p.name, x + 23, ry + 6, w - 28 - (over ? 12 : 0), Ui.WHITE);
                if (over) {
                    int a = Math.max(from, ry), b = Math.min(to, ry + ROW);
                    Ui.icon(g, "close", x + w - 14, ry + 6, 7);
                    this.click(x + w - 17, a, 14, b - a, () -> this.remove(p));
                }
            }
        }
        g.disableScissor();
        if (playlists.isEmpty()) {
            int ty = from + rows * ROW + 4;
            for (var line : this.font.split(Component.translatable("gui.tunebox.how"), w - 12)) {
                if (ty + 9 > to) break;
                g.text(this.font, line, x + 6, ty, Ui.GREY, true);
                ty += 9;
            }
        }
    }

    /** A list of songs. The small button at the end of a line is different on every page. */
    private void songs(GuiGraphicsExtractor g, List<Settings.Song> songs, int x, int from, int w, int to, String icon, java.util.function.Consumer<Settings.Song> button, String empty) {
        this.scrollSongs = Math.clamp(this.scrollSongs, 0.0, Math.max(0.0, songs.size() * SONG_ROW - (to - from)));
        if (to - from < 8) return;
        if (songs.isEmpty()) {
            int ty = from + 3;
            for (var line : this.font.split(Component.translatable("gui.tunebox." + empty), w - 14)) {
                if (ty + 9 > to) break;
                g.text(this.font, line, x + 7, ty, Ui.GREY, true);
                ty += 10;
            }
            return;
        }
        g.enableScissor(x, from, x + w, to);
        for (int i = 0; i < songs.size(); i++) {
            int ry = from + i * SONG_ROW - (int) this.scrollSongs;
            if (ry + SONG_ROW <= from || ry >= to) continue;
            Settings.Song song = songs.get(i);
            int a = Math.max(from, ry), b = Math.min(to, ry + SONG_ROW), half = song.artist.isEmpty() ? w - 28 : (w - 28) * 3 / 5;
            boolean over = this.over(x + 3, a, w - 6, b - a);
            if (over) Ui.box(g, x + 3, ry, w - 6, SONG_ROW, Ui.HOVER);
            int end = over ? 14 : 0;
            // -2 = two songs back, +3 = three songs on, nothing = it opens in the browser
            Integer distance = Jumper.distance(song);
            boolean here = distance != null && distance == 0, target = Jumper.isTarget(song);
            if (here) Ui.icon(g, "here", x + 7, ry + 3, 8);
            else if (distance != null) Ui.text(g, this.font, distance > 0 ? "+" + distance : String.valueOf(distance), x + 3, ry + 3, 20, target ? Ui.LIGHT_GREEN : Ui.GREY);
            Ui.text(g, this.font, song.title, x + 23, ry + 3, half - 8 - (song.artist.isEmpty() ? end : 0), here || target ? Ui.LIGHT_GREEN : distance != null ? Ui.WHITE : Ui.GREY);
            if (!song.artist.isEmpty()) Ui.text(g, this.font, song.artist, x + 20 + half, ry + 3, w - 26 - half - end, Ui.GREY);
            this.click(x + 3, a, w - 6, b - a, () -> this.pick(song));
            if (over) {
                Ui.icon(g, icon, x + w - 16, ry + 2, 10);
                this.click(x + w - 19, a, 16, b - a, () -> button.accept(song));
            }
        }
        g.disableScissor();
    }

    private void home(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Player.Now now = Player.now();
        int size = 44, textX = x + size + 12, room = w - size - 18;
        if (now != null && !now.title().isBlank()) {
            Ui.cover(g, Pictures.ofSong(now.key()), x + 6, y + 6, size);
            Ui.text(g, this.font, now.isFile() ? tr(now.playing() ? "playing_file" : "paused_file") : tr(now.playing() ? "playing" : "paused", now.appName()), textX, y + 8, room - 18, Ui.LIGHT_GREEN);
            Ui.bigText(g, this.font, now.title(), textX, y + 20, room, Ui.WHITE, 1.25F);
            Ui.text(g, this.font, now.artist(), textX, y + 36, room, Ui.GREY);
            if (!now.isFile()) this.small(g, "folder_add", x + w - 20, y + 4, 16, tr("put_in"), () -> this.choose(Settings.Song.of(now.title(), now.artist(), "")));
        } else {
            Ui.cover(g, null, x + 6, y + 6, size);
            String key = switch (Player.status) {
                case STARTING -> "starting";
                case NOT_WINDOWS -> "not_windows";
                case BROKEN -> "broken";
                case READY -> "nothing";
            };
            int ty = y + 7;
            for (var line : this.font.split(Component.translatable("gui.tunebox." + key), room)) {
                if (ty > y + size - 14) break;
                g.text(this.font, line, textX, ty, Ui.WHITE, true);
                ty += 10;
            }
            if (Player.status == Player.Status.READY) this.button(g, tr("open"), textX, y + size - 9, () -> this.open(Links.HOME));
        }
        int from = y + size + 13;
        Ui.text(g, this.font, tr("history"), x + 6, from, w - 12, Ui.WHITE);
        // first the songs that we can go to, in the order of the playlist, and then the older ones
        List<Settings.Song> list = new ArrayList<>();
        if (Player.browser() != null) list.addAll(Settings.data.line);
        Set<String> there = new HashSet<>();
        for (Settings.Song s : list) there.add(s.title + "|" + s.artist);
        for (Settings.Song s : Settings.data.history) if (!there.contains(s.title + "|" + s.artist)) list.add(s);
        if (!Jumper.current().equals(this.scrolledTo)) { // a new song: show it in the middle
            this.scrolledTo = Jumper.current();
            this.scrollSongs = Jumper.place() * SONG_ROW - (y + h - from - 11 - SONG_ROW) / 2.0;
        }
        this.songs(g, list, x, from + 11, w, y + h, "folder_add", this::choose, "no_history");
    }

    private int button(GuiGraphicsExtractor g, String text, int x, int y, Runnable action) {
        int w = this.font.width(text) + 12;
        Ui.box(g, x, y, w, 14, this.over(x, y, w, 14) ? Ui.LIGHT_GREEN : Ui.GREEN);
        g.text(this.font, text, x + 6, y + 3, Ui.BLACK, false);
        this.click(x, y, w, 14, action);
        return w;
    }

    private void folder(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        this.small(g, "arrow", x + 4, y + 4, 16, tr("home"), () -> this.go(Page.HOME, null));
        Ui.box(g, x + 21, y + 4, w - 44, 14, this.name.isFocused() ? Ui.HOVER : Ui.CARD); // here you can write the name
        this.small(g, "close", x + w - 20, y + 4, 16, tr("delete"), this::deleteFolder);
        Player.Now now = Player.now();
        int bx = x + 5;
        if (now != null && !now.isFile() && !now.title().isBlank()) bx += this.button(g, tr("put_this"), bx, y + 22, () -> this.put(Settings.Song.of(now.title(), now.artist(), ""), folder)) + 4;
        this.button(g, tr("put_link"), bx, y + 22, this::putCopied);
        this.songs(g, folder.songs, x, y + 40, w, y + h, "close", song -> {
            folder.songs.remove(song);
            Settings.save();
            this.say(tr("removed", song.title));
        }, "empty_folder");
    }

    /** The songs folder on your computer. One click plays a song. */
    private void files(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        boolean top = place.equals(Songs.FOLDER);
        this.small(g, "arrow", x + 4, y + 4, 16, tr("home"), () -> {
            if (top) this.go(Page.HOME, null);
            else this.goFiles(place.getParent());
        });
        String open = tr("open_folder");
        int bw = this.font.width(open) + 12;
        Ui.text(g, this.font, top ? tr("files") : place.getFileName().toString(), x + 24, y + 8, w - bw - 34, Ui.WHITE);
        this.button(g, open, x + w - bw - 4, y + 5, this::openPlace);

        Songs.Listing list = Songs.listing;
        if (!list.folder().equals(place)) return; // still looking
        int from = y + 24, to = y + h, count = list.folders().size(), rows = count + list.tracks().size();
        if (rows == 0) {
            int ty = from + 2;
            for (var line : this.font.split(Component.translatable("gui.tunebox.no_files"), w - 14)) {
                if (ty + 9 > to) break;
                g.text(this.font, line, x + 7, ty, Ui.GREY, true);
                ty += 10;
            }
            return;
        }
        Player.Now now = Player.now();
        this.scrollSongs = Math.clamp(this.scrollSongs, 0.0, Math.max(0.0, rows * SONG_ROW - (to - from)));
        g.enableScissor(x, from, x + w, to);
        for (int i = 0; i < rows; i++) {
            int ry = from + i * SONG_ROW - (int) this.scrollSongs;
            if (ry + SONG_ROW <= from || ry >= to) continue;
            int a = Math.max(from, ry), b = Math.min(to, ry + SONG_ROW);
            if (this.over(x + 3, a, w - 6, b - a)) Ui.box(g, x + 3, ry, w - 6, SONG_ROW, Ui.HOVER);
            if (i < count) {
                Path f = list.folders().get(i);
                Ui.icon(g, "folder", x + 6, ry + 1, 11);
                Ui.text(g, this.font, f.getFileName().toString(), x + 20, ry + 3, w - 26, Ui.WHITE);
                this.click(x + 3, a, w - 6, b - a, () -> this.goFiles(f));
                continue;
            }
            this.track(g, list.tracks(), i - count, x, ry, a, b, w, null);
        }
        g.disableScissor();
    }

    /** One music file. One click plays it, and then the others of the same list. */
    private void track(GuiGraphicsExtractor g, List<Songs.Track> tracks, int n, int x, int ry, int a, int b, int w, Runnable remove) {
        Songs.Track track = tracks.get(n);
        Player.Now now = Player.now();
        boolean current = now != null && now.isFile() && now.title().equals(track.title()) && now.artist().equals(track.artist());
        int half = track.artist().isEmpty() ? w - 28 : (w - 28) * 3 / 5, end = remove != null && this.over(x + 3, a, w - 6, b - a) ? 14 : 0;
        Ui.text(g, this.font, String.valueOf(n + 1), x + 6, ry + 3, 14, Ui.GREY);
        Ui.text(g, this.font, track.title(), x + 20, ry + 3, half - 5 - (track.artist().isEmpty() ? end : 0), current ? Ui.LIGHT_GREEN : Ui.WHITE);
        if (!track.artist().isEmpty()) Ui.text(g, this.font, track.artist(), x + 20 + half, ry + 3, w - 26 - half - end, Ui.GREY);
        this.click(x + 3, a, w - 6, b - a, () -> Player.playFiles(tracks, n));
        if (end == 0) return;
        Ui.icon(g, "close", x + w - 15, ry + 3, 7);
        this.click(x + w - 19, a, 16, b - a, remove);
    }

    /** All files that you have played once, from all folders. Next, next, next goes through all of them. */
    private void played(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        List<Songs.Track> tracks = Songs.played;
        this.small(g, "arrow", x + 4, y + 4, 16, tr("home"), () -> this.go(Page.HOME, null));
        String all = tr("play_all");
        int bw = tracks.isEmpty() ? 0 : this.font.width(all) + 12;
        Ui.text(g, this.font, tr("played") + (tracks.isEmpty() ? "" : " (" + tracks.size() + ")"), x + 24, y + 8, w - bw - 34, Ui.WHITE);
        if (bw > 0) this.button(g, all, x + w - bw - 4, y + 5, () -> Player.playFiles(tracks, Settings.data.shuffle ? (int) (Math.random() * tracks.size()) : 0));
        int from = y + 24, to = y + h;
        if (tracks.isEmpty()) {
            int ty = from + 2;
            for (var line : this.font.split(Component.translatable("gui.tunebox.no_played"), w - 14)) {
                if (ty + 9 > to) break;
                g.text(this.font, line, x + 7, ty, Ui.GREY, true);
                ty += 10;
            }
            return;
        }
        this.scrollSongs = Math.clamp(this.scrollSongs, 0.0, Math.max(0.0, tracks.size() * SONG_ROW - (to - from)));
        g.enableScissor(x, from, x + w, to);
        for (int i = 0; i < tracks.size(); i++) {
            int ry = from + i * SONG_ROW - (int) this.scrollSongs;
            if (ry + SONG_ROW <= from || ry >= to) continue;
            int a = Math.max(from, ry), b = Math.min(to, ry + SONG_ROW);
            if (this.over(x + 3, a, w - 6, b - a)) Ui.box(g, x + 3, ry, w - 6, SONG_ROW, Ui.HOVER);
            Songs.Track track = tracks.get(i);
            this.track(g, tracks, i, x, ry, a, b, w, () -> {
                Settings.data.played.remove(Songs.nameOf(track.path()));
                Settings.save();
                Songs.lookPlayed();
                this.say(tr("forgotten", track.title()));
            });
        }
        g.disableScissor();
    }

    private void choose(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        this.small(g, "arrow", x + 4, y + 4, 16, tr("home"), () -> this.go(Page.HOME, null));
        Ui.text(g, this.font, chosen.title, x + 24, y + 8, w - 30, Ui.LIGHT_GREEN);
        Ui.text(g, this.font, tr("which"), x + 7, y + 24, w - 14, Ui.WHITE);
        List<Settings.Folder> folders = Settings.data.folders;
        int from = y + 36, to = y + h, rows = folders.size() + 1;
        this.scrollSongs = Math.clamp(this.scrollSongs, 0.0, Math.max(0.0, rows * ROW - (to - from)));
        g.enableScissor(x, from, x + w, to);
        for (int i = 0; i < rows; i++) {
            int ry = from + i * ROW - (int) this.scrollSongs;
            if (ry + ROW <= from || ry >= to) continue;
            Settings.Folder f = i < folders.size() ? folders.get(i) : null;
            this.line(g, x, w, ry, from, to, () -> {
                Settings.Folder into = f != null ? f : this.newFolder();
                this.go(Page.FOLDER, into);
                this.put(chosen, into);
            });
            Ui.icon(g, f != null ? "folder" : "folder_add", x + 6, ry + 2, 15);
            Ui.text(g, this.font, f != null ? f.name : tr("add_folder"), x + 26, ry + 6, w - 32, f != null ? Ui.WHITE : Ui.LIGHT_GREEN);
        }
        g.disableScissor();
    }

    private void player(GuiGraphicsExtractor g, int y) {
        Player.Now now = Player.now();
        boolean on = now != null;
        int cx = this.left + this.wide / 2, bw = Math.clamp(this.wide / 3, 80, 120), bx = cx - bw / 2, by = y + 30;
        if (on && !now.title().isBlank()) {
            Ui.cover(g, Pictures.ofSong(now.key()), this.left + 5, y + 6, 28);
            int tx = this.left + 38, room = Math.max(16, bx - 30 - tx);
            Ui.text(g, this.font, now.title(), tx, y + 10, room, Ui.WHITE);
            Ui.text(g, this.font, now.artist(), tx, y + 21, room, Ui.GREY);
        }
        boolean overPlay = this.over(cx - 9, y + 4, 18, 18);
        Ui.icon(g, on ? overPlay ? "circle_hover" : "circle" : "circle_off", cx - 9, y + 4, 18);
        Ui.icon(g, on && now.playing() ? "pause" : "play", cx - 4, y + 9, 8);
        this.click(cx - 9, y + 4, 18, 18, () -> Player.send("toggle"));
        this.small(g, "back", cx - 29, y + 5, 16, null, () -> Player.send("back"));
        this.small(g, "next", cx + 13, y + 5, 16, null, () -> Player.send("next"));
        if (on && now.canShuffle()) this.small(g, now.shuffle() ? "shuffle_on" : "shuffle", cx - 49, y + 5, 16, null, () -> Player.send("shuffle"));
        if (on && now.canRepeat()) this.small(g, now.repeat().equals("Track") ? "repeat_one" : now.repeat().equals("List") ? "repeat_on" : "repeat", cx + 33, y + 5, 16, null, () -> Player.send("repeat"));

        if (on && now.isFile()) { // the browser has its own volume
            int vw = 44, vx = this.left + this.wide - vw - 8, vy = y + 12;
            Ui.icon(g, "volume", vx - 13, vy - 3, 9);
            Ui.bar(g, vx, vy, vw, 3, Settings.data.volume, Ui.GREEN);
            if (this.over(vx - 2, vy - 5, vw + 4, 13)) g.setTooltipForNextFrame(this.font, Component.literal(tr("volume", Math.round(Settings.data.volume * 100))), this.mouseX, this.mouseY);
            this.click(vx - 2, vy - 5, vw + 4, 13, () -> Settings.data.volume = Math.clamp((this.mouseX - vx) / (float) vw, 0.0F, 1.0F));
        }

        long length = on ? now.length() : 0, position = on ? now.positionNow() : 0;
        boolean seek = on && now.canSeek() && length > 0, overBar = seek && this.over(bx, by - 4, bw, 10);
        Ui.bar(g, bx, by, bw, 3, length > 0 ? (double) position / length : 0.0, overBar ? Ui.LIGHT_GREEN : Ui.GREEN);
        String a = Ui.time(position), b = Ui.time(length);
        g.text(this.font, a, bx - 4 - this.font.width(a), by - 3, Ui.GREY, true);
        g.text(this.font, b, bx + bw + 4, by - 3, Ui.GREY, true);
        if (seek) this.click(bx, by - 4, bw, 10, () -> Player.send("seek " + (long) (length * Math.clamp((this.mouseX - bx) / (double) bw, 0.0, 1.0))));
    }
}
