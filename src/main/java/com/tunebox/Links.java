package com.tunebox;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.Util;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Links to Spotify: checks them, asks for the name and the picture of a playlist, and opens them in Brave. */
final class Links {
    static final String HOME = "https://open.spotify.com/", LIKED = "https://open.spotify.com/collection/tracks";
    private static final Pattern WEB = Pattern.compile("https?://open\\.spotify\\.com/(?:intl-[a-zA-Z-]+/)?(playlist|album|artist|track|show|episode)/([A-Za-z0-9]{10,40})(?:[?#/].*)?");
    private static final Pattern APP = Pattern.compile("spotify:(playlist|album|artist|track|show|episode):([A-Za-z0-9]{10,40})");
    private static final int MAX_BYTES = 5_000_000;

    private static final ExecutorService WORKER = Executors.newFixedThreadPool(2, r -> Thread.ofPlatform().name("Tunebox web").daemon().unstarted(r));
    private static HttpClient client;

    private Links() {}

    /** A short, clean link, or null when this is no link to something on Spotify. */
    static String clean(String text) {
        if (text == null) return null;
        String t = text.trim();
        Matcher m = WEB.matcher(t);
        if (!m.matches()) m = APP.matcher(t);
        return m.matches() ? HOME + m.group(1) + "/" + m.group(2) : null;
    }

    static String search(String words) { return HOME + "search/" + URLEncoder.encode(words.trim(), StandardCharsets.UTF_8).replace("+", "%20"); }

    // ------------------------------------------------------------------ asking the web

    private static synchronized HttpClient client() {
        if (client == null) client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
        return client;
    }

    private static byte[] get(String link) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(link)).timeout(Duration.ofSeconds(12)).header("User-Agent", "Tunebox (Minecraft mod)").build();
        HttpResponse<java.io.InputStream> answer = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var in = answer.body()) {
            if (answer.statusCode() != 200) throw new java.io.IOException("Answer " + answer.statusCode());
            byte[] data = in.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) throw new java.io.IOException("Too big");
            return data;
        }
    }

    /** Spotify tells everybody the name and the picture of a playlist that isn't private. No login. */
    static void describe(Settings.Playlist playlist, Consumer<Boolean> done) {
        ask(playlist.link, (name, cover) -> {
            if (name != null) {
                playlist.name = name;
                playlist.cover = cover;
            }
            done.accept(name != null);
        });
    }

    /** The name is null when Spotify doesn't tell it. */
    static void ask(String link, BiConsumer<String, String> done) {
        WORKER.execute(() -> {
            try {
                JsonObject o = JsonParser.parseString(new String(get(HOME + "oembed?url=" + URLEncoder.encode(link, StandardCharsets.UTF_8)), StandardCharsets.UTF_8)).getAsJsonObject();
                String name = o.get("title").getAsString(), cover = o.has("thumbnail_url") && !o.get("thumbnail_url").isJsonNull() ? o.get("thumbnail_url").getAsString() : "";
                Player.later(() -> done.accept(name, cover));
            } catch (Exception e) {
                Tunebox.LOGGER.info("Spotify doesn't tell the name of {}: {}", link, e.toString());
                Player.later(() -> done.accept(null, null));
            }
        });
    }

    static void load(String link, Consumer<byte[]> done) {
        WORKER.execute(() -> {
            try {
                URI uri = URI.create(link);
                String host = String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT);
                if (!"https".equals(uri.getScheme()) || !(host.endsWith(".scdn.co") || host.endsWith(".spotifycdn.com"))) return; // only pictures from Spotify
                done.accept(get(link));
            } catch (Exception e) {
                Tunebox.LOGGER.debug("Can't load a picture", e);
            }
        });
    }

    // ------------------------------------------------------------------ Brave

    /** Opens a Spotify page in Brave, or in the normal browser when there is no Brave. */
    static void open(String link) {
        if (!link.startsWith(HOME)) return;
        WORKER.execute(() -> {
            Path brave = findBrave();
            if (brave != null) {
                try {
                    new ProcessBuilder(brave.toString(), link).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                    return;
                } catch (Exception e) {
                    Tunebox.LOGGER.warn("Can't start Brave", e);
                }
            }
            Util.getPlatform().openUri(URI.create(link));
        });
    }

    private static Path findBrave() {
        for (String folder : new String[] {"ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"}) {
            String start = System.getenv(folder);
            if (start == null || start.isBlank()) continue;
            Path exe = Path.of(start, "BraveSoftware", "Brave-Browser", "Application", "brave.exe");
            if (Files.isRegularFile(exe)) return exe;
        }
        return null;
    }
}
