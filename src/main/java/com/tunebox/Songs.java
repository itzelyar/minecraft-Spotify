package com.tunebox;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/** The folder "tunebox-songs" next to your resource packs. Every music file in it can be played, and folders in it are lists. */
final class Songs {
    static final Path FOLDER = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize().resolve("tunebox-songs");
    private static final int MAX_TAG = 20_000_000;

    /** One music file. */
    record Track(Path path, String title, String artist) {}

    /** What is in a folder. */
    record Listing(Path folder, List<Path> folders, List<Track> tracks) {}

    /** What is written inside of an mp3. start = where the music begins. */
    record Tag(String title, String artist, byte[] cover, int start) {}

    private record Known(long time, long size, Track track) {}

    /** All files that you have played and that are still there. */
    static volatile List<Track> played = List.of();
    static volatile Listing listing = new Listing(FOLDER, List.of(), List.of());

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().name("Tunebox files").daemon().unstarted(r));
    private static final Map<Path, Known> KNOWN = new HashMap<>();
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    private Songs() {}

    static void prepare() {
        try {
            Files.createDirectories(FOLDER);
        } catch (IOException e) {
            Tunebox.LOGGER.warn("Can't make the folder {}", FOLDER, e);
        }
        lookPlayed();
    }

    static boolean isSong(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".mp3") || name.endsWith(".ogg") || name.endsWith(".wav");
    }

    /** Looks into a folder, not in the game's thread. The answer comes into "listing". */
    static void look(Path folder) {
        if (!BUSY.compareAndSet(false, true)) return;
        WORKER.execute(() -> {
            try {
                Path here = folder.startsWith(FOLDER) && Files.isDirectory(folder) ? folder : FOLDER;
                List<Path> folders = new ArrayList<>(), files = new ArrayList<>();
                try (Stream<Path> all = Files.list(here)) {
                    for (Path p : (Iterable<Path>) all::iterator) {
                        if (Files.isDirectory(p)) folders.add(p);
                        else if (isSong(p)) files.add(p);
                    }
                }
                Comparator<Path> byName = Comparator.comparing(p -> p.getFileName().toString(), String.CASE_INSENSITIVE_ORDER);
                folders.sort(byName);
                files.sort(byName);
                List<Track> tracks = new ArrayList<>();
                for (Path p : files) tracks.add(track(p));
                listing = new Listing(here, List.copyOf(folders), List.copyOf(tracks));
            } catch (IOException | RuntimeException e) {
                Tunebox.LOGGER.debug("Can't look into {}", folder, e);
                listing = new Listing(folder, List.of(), List.of());
            } finally {
                BUSY.set(false);
            }
        });
    }

    /** How a file is written down: the same on every computer, and it still works when you move the Minecraft folder. */
    static String nameOf(Path file) { return FOLDER.relativize(file).toString().replace('\\', '/'); }

    /** Finds the files of the list "Played songs". A file that is gone is left out, and comes back when the file comes back. */
    static void lookPlayed() {
        List<String> names = List.copyOf(Settings.data.played);
        WORKER.execute(() -> {
            List<Track> tracks = new ArrayList<>();
            for (String name : names) {
                try {
                    Path p = FOLDER.resolve(name).normalize();
                    if (p.startsWith(FOLDER) && isSong(p) && Files.isRegularFile(p)) tracks.add(track(p));
                } catch (IOException | RuntimeException e) {
                    Tunebox.LOGGER.debug("Can't look at {}", name, e);
                }
            }
            played = List.copyOf(tracks);
        });
    }

    /** Copies files that were dropped on the window. */
    static void add(List<Path> files, Path into) {
        WORKER.execute(() -> {
            int good = 0;
            for (Path p : files) {
                if (!Files.isRegularFile(p) || !isSong(p)) continue;
                Path to = into.resolve(p.getFileName().toString());
                try {
                    if (!Files.exists(to)) Files.copy(p, to);
                    good++;
                } catch (IOException e) {
                    Tunebox.LOGGER.warn("Can't copy {}", p, e);
                }
            }
            int count = good;
            Player.later(() -> {
                MusicScreen.tell(count > 0 ? MusicScreen.tr("dropped", count) : MusicScreen.tr("wrong_files"));
                look(into);
            });
        });
    }

    private static Track track(Path p) throws IOException {
        long time = Files.getLastModifiedTime(p).toMillis(), size = Files.size(p);
        Known known = KNOWN.get(p);
        if (known != null && known.time == time && known.size == size) return known.track;
        Tag tag = readTag(p);
        String name = p.getFileName().toString();
        name = name.substring(0, name.lastIndexOf('.')).replace('_', ' ').trim();
        String title = tag.title, artist = tag.artist;
        if (title.isEmpty()) { // "Singer - Song.mp3"
            int line = name.indexOf(" - ");
            title = line > 0 ? name.substring(line + 3).trim() : name;
            if (artist.isEmpty() && line > 0) artist = name.substring(0, line).trim();
        }
        Track track = new Track(p, title, artist);
        KNOWN.put(p, new Known(time, size, track));
        return track;
    }

    // ------------------------------------------------------------------ names and pictures inside of mp3 files (ID3v2)

    static Tag readTag(Path p) {
        Tag nothing = new Tag("", "", null, 0);
        if (!p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mp3")) return nothing;
        try (InputStream in = Files.newInputStream(p)) {
            byte[] head = in.readNBytes(10);
            if (head.length < 10 || head[0] != 'I' || head[1] != 'D' || head[2] != '3') return nothing;
            int size = number(head, 6, 4, 7), start = 10 + size + ((head[5] & 0x10) != 0 ? 10 : 0);
            if (size > MAX_TAG) return new Tag("", "", null, start);
            try {
                return parse(in.readNBytes(size), head[3], head[5], start);
            } catch (RuntimeException e) { // a broken tag is no reason not to play the song
                return new Tag("", "", null, start);
            }
        } catch (IOException e) {
            return nothing;
        }
    }

    private static int number(byte[] d, int at, int count, int bits) {
        int n = 0;
        for (int i = 0; i < count; i++) n = n << bits | d[at + i] & (bits == 7 ? 0x7F : 0xFF);
        return n;
    }

    private static byte[] clean(byte[] d) { // FF 00 means FF
        byte[] out = new byte[d.length];
        int n = 0;
        for (int i = 0; i < d.length; i++) {
            out[n++] = d[i];
            if (d[i] == (byte) 0xFF && i + 1 < d.length && d[i + 1] == 0) i++;
        }
        return Arrays.copyOf(out, n);
    }

    private static Tag parse(byte[] d, int version, int flags, int start) {
        if ((flags & 0x80) != 0 && version < 4) d = clean(d);
        int at = 0, idLength = version == 2 ? 3 : 4, headLength = version == 2 ? 6 : 10;
        if ((flags & 0x40) != 0 && version > 2) at = version == 4 ? number(d, 0, 4, 7) : number(d, 0, 4, 8) + 4;
        String title = "", artist = "";
        byte[] cover = null;
        while (at + headLength < d.length && d[at] != 0) {
            String id = new String(d, at, idLength, StandardCharsets.ISO_8859_1);
            int size = version == 2 ? number(d, at + 3, 3, 8) : number(d, at + 4, 4, version == 4 ? 7 : 8);
            int frameFlags = version == 4 ? d[at + 9] : 0;
            at += headLength;
            if (size <= 0 || size > d.length - at) break;
            byte[] f = Arrays.copyOfRange(d, at, at + size);
            at += size;
            if ((frameFlags & 0x01) != 0 && f.length > 4) f = Arrays.copyOfRange(f, 4, f.length);
            if ((frameFlags & 0x02) != 0) f = clean(f);
            switch (id) {
                case "TIT2", "TT2" -> title = text(f);
                case "TPE1", "TP1" -> artist = text(f);
                case "APIC", "PIC" -> {
                    int i = 1;
                    if (version == 2) i += 3;
                    else while (f[i++] != 0) { }
                    i++; // what kind of picture
                    boolean wide = f[0] == 1 || f[0] == 2;
                    while (wide ? f[i] != 0 || f[i + 1] != 0 : f[i] != 0) i += wide ? 2 : 1;
                    if (cover == null) cover = Arrays.copyOfRange(f, i + (wide ? 2 : 1), f.length);
                }
                default -> { }
            }
        }
        return new Tag(title, artist, cover, start);
    }

    private static String text(byte[] f) {
        Charset set = switch (f[0]) {
            case 1 -> StandardCharsets.UTF_16;
            case 2 -> StandardCharsets.UTF_16BE;
            case 3 -> StandardCharsets.UTF_8;
            default -> StandardCharsets.ISO_8859_1;
        };
        String t = new String(f, 1, f.length - 1, set);
        int end = t.indexOf('\0');
        return (end >= 0 ? t.substring(0, end) : t).replace('\n', ' ').trim();
    }
}
