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
    record Now(String title, String artist, String app, boolean playing, long position, long length, boolean canSeek, boolean canShuffle, boolean canRepeat, boolean shuffle, String repeat, long time) {
        String key() { return this.title + "|" + this.artist; }

        long positionNow() {
            long p = this.playing ? this.position + System.currentTimeMillis() - this.time : this.position;
            return this.length > 0 ? Math.clamp(p, 0, this.length) : Math.max(0, p);
        }

        /** "Brave.SomeLongName" -> "Brave" */
        String appName() {
            String a = this.app.toLowerCase(Locale.ROOT);
            for (String name : List.of("Brave", "Spotify", "Chrome", "Edge", "Firefox", "Opera", "Vivaldi")) if (a.contains(name.toLowerCase(Locale.ROOT))) return name;
            return "Windows";
        }
    }

    enum Status { STARTING, READY, NOT_WINDOWS, BROKEN }

    /** null = nothing is playing. */
    static volatile Now now;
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

    /** Presses a button: toggle, pause, next, back, shuffle, repeat, or "seek 12000". */
    static void send(String command) { COMMANDS.offer(command); }

    /** Runs this in the game's own thread. */
    static void later(Runnable what) { FOR_GAME.add(what); }

    /** Every game tick. */
    static void tick() {
        for (Runnable r; (r = FOR_GAME.poll()) != null; ) r.run();
        Now n = now;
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
            now = null;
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
                now = new Now(text(o, "title"), text(o, "artist"), text(o, "app"), o.get("playing").getAsBoolean(), o.get("position").getAsLong(), o.get("length").getAsLong(),
                        o.get("canSeek").getAsBoolean(), o.get("canShuffle").getAsBoolean(), o.get("canRepeat").getAsBoolean(), o.get("shuffle").getAsBoolean(), text(o, "repeat"), System.currentTimeMillis());
            }
            case "nothing" -> {
                status = Status.READY;
                now = null;
            }
            case "cover" -> Pictures.song(text(o, "song"), Base64.getDecoder().decode(o.get("data").getAsString()));
            case "error" -> Tunebox.LOGGER.warn("Windows can't tell us about the music: {}", text(o, "text"));
            default -> Tunebox.LOGGER.debug("Helper: {}", text(o, "text"));
        }
    }

    private static String text(JsonObject o, String name) { return o.has(name) && !o.get(name).isJsonNull() ? o.get(name).getAsString().replace('\n', ' ').trim() : ""; }
}
