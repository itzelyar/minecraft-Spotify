package com.tunebox;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Talks to Windows. A small PowerShell script (helper.ps1) runs next to the game. It tells us every moment which song plays,
 * and we send it words like "next". It ends when the game ends.
 */
final class Player {
    /** The song that is playing. time = when we have heard about it, so we can count the seconds ourselves. */
    record Now(String title, String artist, String app, boolean playing, long position, long length, boolean canSeek, boolean canShuffle, boolean canRepeat, boolean shuffle, String repeat, boolean canNext, long time) {
        String key() { return this.title + "|" + this.artist; }

        long positionNow() {
            long p = this.playing ? this.position + System.currentTimeMillis() - this.time : this.position;
            return this.length > 0 ? Math.clamp(p, 0, this.length) : Math.max(0, p);
        }

        /** A file from the songs folder. */
        boolean isFile() { return this.app.equals(FilePlayer.APP); }

        /** "Brave.SomeLongName" -> "Brave" */
        String appName() {
            String a = this.app.toLowerCase(Locale.ROOT);
            for (String name : List.of("Brave", "Spotify", "Chrome", "Edge", "Firefox", "Opera", "Vivaldi")) if (a.contains(name.toLowerCase(Locale.ROOT))) return name;
            return "Windows";
        }
    }

    enum Status { STARTING, READY, NOT_WINDOWS, BROKEN }

    /** What plays in the browser, or null. */
    private static volatile Now browser;
    /** True = the buttons are for the files from the songs folder, false = for the browser. */
    private static boolean files, browserPlayed;
    private static long filesSince;
    static volatile Status status = Status.STARTING;

    private static final BlockingQueue<String> COMMANDS = new LinkedBlockingQueue<>(20);
    private static final ConcurrentLinkedQueue<Runnable> FOR_GAME = new ConcurrentLinkedQueue<>();
    private static volatile Process process;
    private static volatile boolean stopped;
    private static String lastHeard = "", candidate = "";
    private static long candidateSince;

    private Player() {}

    static void start() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            status = Status.NOT_WINDOWS;
            return;
        }
        Thread.ofPlatform().name("Tunebox").daemon().start(Player::run);
    }

    static void stop() {
        stopped = true;
        Process p = process;
        if (p != null) p.destroy();
    }

    /** The song that you hear, or null. */
    static Now now() {
        Now file = FilePlayer.now;
        return files && file != null ? file : browser;
    }

    /** Presses a button: toggle, pause, next, back, shuffle, repeat, or "seek 12000". */
    static void send(String command) {
        Now file = FilePlayer.now;
        if (file == null && browser == null && playAgain(command)) return;
        if (!files || file == null) {
            if (command.equals("next")) Jumper.button(1);
            if (command.equals("back")) Jumper.button(-1);
            COMMANDS.offer(command);
            return;
        }
        if (command.equals("toggle") && !file.playing) onlyFiles();
        FilePlayer.send(command);
    }

    static Now browser() { return browser; }

    /** A button for the browser only. */
    static void press(String command) { COMMANDS.offer(command); }

    /** The files have to be quiet now. */
    static void useBrowser() {
        Now file = FilePlayer.now;
        if (file != null && file.playing) FilePlayer.send("pause");
        files = false;
    }

    /** Nothing is open: play, next and back go on with the songs that you have played before. */
    private static boolean playAgain(String command) {
        List<Songs.Track> songs = Songs.played;
        if (songs.isEmpty() || !List.of("toggle", "next", "back").contains(command)) return false;
        int last = 0;
        for (int i = 0; i < songs.size(); i++) if (Songs.nameOf(songs.get(i).path()).equals(Settings.data.lastPlayed)) last = i;
        int step = command.equals("next") ? 1 : command.equals("back") ? -1 : 0;
        playFiles(songs, Math.floorMod(last + step, songs.size()));
        return true;
    }

    /** Plays files from the songs folder. */
    static void playFiles(List<Songs.Track> songs, int first) {
        onlyFiles();
        FilePlayer.play(songs, first);
    }

    /** The browser has to be quiet now. */
    private static void onlyFiles() {
        files = true;
        filesSince = System.currentTimeMillis();
        Now b = browser;
        if (b != null && b.playing) COMMANDS.offer("pause");
    }

    /** Runs this in the game's own thread. */
    static void later(Runnable what) { FOR_GAME.add(what); }

    /** Every game tick. */
    static void tick() {
        for (Runnable r; (r = FOR_GAME.poll()) != null; ) r.run();
        Now n = browser;
        Jumper.tick(n);
        boolean plays = n != null && n.playing;
        if (plays && !browserPlayed && files && System.currentTimeMillis() - filesSince > 2500) { // somebody has pressed play in the browser
            FilePlayer.send("pause");
            files = false;
        }
        browserPlayed = plays;
        if (n == null || !n.playing || n.title.isBlank()) return;
        long time = System.currentTimeMillis();
        if (!n.key().equals(candidate)) {
            candidate = n.key();
            candidateSince = time;
        } else if (!candidate.equals(lastHeard) && time - candidateSince > 8000) { // a song that was skipped at once doesn't count
            lastHeard = candidate;
            Settings.heard(n.title, n.artist);
        }
    }

    // ------------------------------------------------------------------ the helper

    private static void run() {
        for (int tries = 0; tries < 5 && !stopped; tries++) {
            long began = System.currentTimeMillis();
            try {
                runOnce();
            } catch (Exception e) {
                Tunebox.LOGGER.warn("The music helper has stopped", e);
            }
            browser = null;
            if (System.currentTimeMillis() - began > 120_000) tries = 0; // it did work for a long time
            try {
                Thread.sleep(4000);
            } catch (InterruptedException e) {
                return;
            }
        }
        if (!stopped) status = Status.BROKEN;
    }

    private static void runOnce() throws IOException, InterruptedException {
        Files.createDirectories(Settings.FOLDER);
        Path script = Settings.FOLDER.resolve("helper.ps1");
        try (InputStream in = Player.class.getResourceAsStream("/assets/tunebox/helper.ps1")) {
            if (in == null) throw new IOException("helper.ps1 is missing");
            Files.write(script, in.readAllBytes());
        }
        String windows = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
        Process p = new ProcessBuilder(windows + "\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.toAbsolutePath().toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process = p;
        COMMANDS.clear();
        Thread writer = Thread.ofPlatform().name("Tunebox commands").daemon().start(() -> {
            try (OutputStream out = p.getOutputStream()) {
                while (p.isAlive()) {
                    out.write((COMMANDS.take() + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (IOException | InterruptedException ignored) { }
        });
        try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; !stopped && (line = in.readLine()) != null; ) {
                try {
                    read(JsonParser.parseString(line).getAsJsonObject());
                } catch (RuntimeException e) {
                    Tunebox.LOGGER.debug("Strange answer from the helper", e);
                }
            }
        } finally {
            writer.interrupt();
            p.destroy();
        }
    }

    private static void read(JsonObject o) {
        switch (o.get("type").getAsString()) {
            case "song" -> {
                status = Status.READY;
                browser = new Now(text(o, "title"), text(o, "artist"), text(o, "app"), o.get("playing").getAsBoolean(), o.get("position").getAsLong(), o.get("length").getAsLong(),
                        o.get("canSeek").getAsBoolean(), o.get("canShuffle").getAsBoolean(), o.get("canRepeat").getAsBoolean(), o.get("shuffle").getAsBoolean(), text(o, "repeat"), !o.has("canNext") || o.get("canNext").getAsBoolean(), System.currentTimeMillis());
            }
            case "nothing" -> {
                status = Status.READY;
                browser = null;
            }
            case "cover" -> Pictures.song(text(o, "song"), Base64.getDecoder().decode(o.get("data").getAsString()));
            case "error" -> Tunebox.LOGGER.warn("Windows can't tell us about the music: {}", text(o, "text"));
            default -> Tunebox.LOGGER.debug("Helper: {}", text(o, "text"));
        }
    }

    private static String text(JsonObject o, String name) { return o.has(name) && !o.get(name).isJsonNull() ? o.get(name).getAsString().replace('\n', ' ').trim() : ""; }
}
