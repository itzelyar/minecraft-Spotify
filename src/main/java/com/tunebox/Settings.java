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
        String title = "", artist = "";
    }

    static final class Data {
        List<Playlist> playlists = new ArrayList<>();
        List<Song> history = new ArrayList<>();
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
        data.history.removeIf(s -> s == null || s.title == null || s.artist == null);
        for (Playlist p : data.playlists) {
            if (p.name == null) p.name = "";
            if (p.cover == null) p.cover = "";
        }
        data.box = Math.clamp(data.box, 0, OFF);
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

    static void heard(String title, String artist) {
        if (title.isBlank()) return;
        data.history.removeIf(s -> s.title.equals(title) && s.artist.equals(artist));
        Song song = new Song();
        song.title = title;
        song.artist = artist;
        data.history.addFirst(song);
        while (data.history.size() > MAX_HISTORY) data.history.removeLast();
        save();
    }
}
