package com.tunebox;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** What the mod remembers: config/tunebox/tunebox.json */
final class Settings {
    static final class Playlist {
        String name = "", link = "", cover = "";
    }

    static final class Song {
        /** The link is empty when we only know the name. */
        String title = "", artist = "", link = "";

        static Song of(String title, String artist, String link) {
            Song s = new Song();
            s.title = title;
            s.artist = artist;
            s.link = link;
            return s;
        }

        boolean isSame(Song o) { return this.link.isEmpty() || o.link.isEmpty() ? this.title.equals(o.title) && this.artist.equals(o.artist) : this.link.equals(o.link); }

        /** Where it opens in the browser. */
        String page() { return this.link.isEmpty() ? Links.search(this.title + " " + this.artist) : this.link; }
    }

    /** Songs that you have put together yourself. */
    static final class Folder {
        String name = "";
        List<Song> songs = new ArrayList<>();
    }

    static final class Data {
        List<Playlist> playlists = new ArrayList<>();
        List<Song> history = new ArrayList<>();
        List<Folder> folders = new ArrayList<>();
        /** The songs of the browser in the order in which they came, so that we can go to each of them with next and back. */
        List<Song> line = new ArrayList<>();
        /** The same for playlists that you have heard before. */
        List<List<Song>> oldLines = new ArrayList<>();
        /** Every file from the songs folder that you have played, the first one first: "Chill mix/song.mp3" */
        List<String> played = new ArrayList<>();
        String lastPlayed = "";
        /** The menu closes by itself when another player comes this close, so that you can fight. */
        boolean closeForPlayers = true;
        int closeBlocks = 16;
        /** For the files from the songs folder. */
        float volume = 0.7F;
        boolean shuffle;
        String repeat = "List";
        /** Where the small box is: 0 = top left, 1 = top right, 2 = bottom left, 3 = bottom right, 4 = off */
        int box = 0;
    }

    static final int OFF = 4, MAX_HISTORY = 40;
    static final Path FOLDER = FabricLoader.getInstance().getConfigDir().resolve("tunebox");
    private static final Path FILE = FOLDER.resolve("tunebox.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    static Data data = new Data();

    private Settings() {}

    static void load() {
        try {
            if (Files.exists(FILE)) {
                Data read = GSON.fromJson(Files.readString(FILE), Data.class);
                if (read != null) data = read;
            }
        } catch (Exception e) {
            Tunebox.LOGGER.warn("Can't read {}, starting with an empty list", FILE, e);
        }
        if (data.playlists == null) data.playlists = new ArrayList<>();
        if (data.history == null) data.history = new ArrayList<>();
        data.playlists.removeIf(p -> p == null || p.link == null || Links.clean(p.link) == null);
        if (data.folders == null) data.folders = new ArrayList<>();
        checkSongs(data.history);
        if (data.line == null) data.line = new ArrayList<>();
        checkSongs(data.line);
        if (data.oldLines == null) data.oldLines = new ArrayList<>();
        data.oldLines.removeIf(l -> l == null);
        data.oldLines.forEach(Settings::checkSongs);
        data.folders.removeIf(f -> f == null);
        for (Folder f : data.folders) {
            if (f.name == null) f.name = "";
            if (f.songs == null) f.songs = new ArrayList<>();
            checkSongs(f.songs);
        }
        if (data.played == null) data.played = new ArrayList<>();
        data.played.removeIf(s -> s == null || s.isBlank());
        if (data.lastPlayed == null) data.lastPlayed = "";
        if (data.repeat == null) data.repeat = "List";
        data.volume = Float.isFinite(data.volume) ? Math.clamp(data.volume, 0.0F, 1.0F) : 0.7F;
        data.closeBlocks = Math.clamp(data.closeBlocks, 3, 64);
        for (Playlist p : data.playlists) {
            if (p.name == null) p.name = "";
            if (p.cover == null) p.cover = "";
        }
        data.box = Math.clamp(data.box, 0, OFF);
    }

    private static void checkSongs(List<Song> songs) {
        songs.removeIf(s -> s == null || s.title == null || s.artist == null);
        for (Song s : songs) s.link = Links.clean(s.link) == null ? "" : Links.clean(s.link);
    }

    static void save() {
        try {
            Files.createDirectories(FOLDER);
            Path temporary = FILE.resolveSibling("tunebox.json.new");
            Files.writeString(temporary, GSON.toJson(data));
            Files.move(temporary, FILE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            Tunebox.LOGGER.warn("Can't save {}", FILE, e);
        }
    }

    /** You have played this file: from now on it is in the list. */
    static void played(String file) {
        boolean added = !data.played.contains(file);
        if (!added && data.lastPlayed.equals(file)) return;
        if (added) data.played.add(file);
        data.lastPlayed = file;
        save();
        if (added) Songs.lookPlayed();
    }

    static void heard(String title, String artist) {
        if (title.isBlank()) return;
        data.history.removeIf(s -> s.title.equals(title) && s.artist.equals(artist));
        data.history.addFirst(Song.of(title, artist, ""));
        while (data.history.size() > MAX_HISTORY) data.history.removeLast();
        save();
    }
}
