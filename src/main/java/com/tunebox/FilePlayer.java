package com.tunebox;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

/** Plays the files from the songs folder. Everything happens in its own thread, so the game doesn't get slower. */
final class FilePlayer {
    static final String APP = "Tunebox";

    /** null = no file is open. */
    static volatile Player.Now now;

    private static final LinkedBlockingQueue<Runnable> TASKS = new LinkedBlockingQueue<>();
    private static Thread thread;

    // only used in the thread
    private static List<Songs.Track> songs = List.of();
    /** The numbers of the songs, mixed when shuffle is on. */
    private static final List<Integer> ORDER = new ArrayList<>();
    private static int index, failed;
    /** 1 = forward, -1 = back: where to go when a file doesn't work. */
    private static int way = 1;
    private static Sound sound;
    private static SourceDataLine line;
    private static boolean playing;
    /** This song is already in the list "Played songs". */
    private static boolean remembered;
    private static long told;

    private FilePlayer() {}

    private static synchronized void run(Runnable task) {
        TASKS.add(task);
        if (thread == null) thread = Thread.ofPlatform().name("Tunebox music").daemon().start(FilePlayer::loop);
    }

    /** Plays this song, and then the others of the list. */
    static void play(List<Songs.Track> list, int first) {
        run(() -> {
            songs = List.copyOf(list);
            failed = 0;
            way = 1;
            mix(first);
            open();
        });
    }

    static void send(String command) {
        run(() -> {
            if (sound == null) return;
            String[] words = command.split(" ", 2);
            switch (words[0]) {
                case "toggle" -> hold(playing);
                case "pause" -> hold(true);
                case "next" -> {
                    failed = 0;
                    way = 1;
                    index = (index + 1) % ORDER.size();
                    open();
                }
                case "back" -> {
                    failed = 0;
                    way = -1;
                    if (sound.position() < 4000) index = Math.floorMod(index - 1, ORDER.size()); // else: the same song from the start
                    open();
                }
                case "seek" -> {
                    try {
                        line.flush();
                        sound.seek(Long.parseLong(words[1]));
                    } catch (Exception e) {
                        broken(e);
                    }
                }
                case "shuffle" -> {
                    Settings.data.shuffle = !Settings.data.shuffle;
                    mix(ORDER.get(index));
                }
                case "repeat" -> Settings.data.repeat = switch (Settings.data.repeat) {
                    case "List" -> "Track";
                    case "Track" -> "None";
                    default -> "List";
                };
                default -> { }
            }
            tell(true);
        });
    }

    private static void mix(int first) {
        ORDER.clear();
        for (int i = 0; i < songs.size(); i++) ORDER.add(i);
        if (Settings.data.shuffle) {
            Collections.shuffle(ORDER);
            Collections.swap(ORDER, 0, ORDER.indexOf(first));
            index = 0;
        } else {
            index = first;
        }
    }

    private static void hold(boolean pause) {
        playing = !pause;
        if (line == null) return;
        if (pause) line.stop();
        else line.start();
    }

    private static void loop() {
        while (true) {
            try {
                Runnable task = playing ? TASKS.poll() : TASKS.take();
                if (task != null) task.run();
                else step();
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                broken(e);
            }
        }
    }

    private static void step() throws Exception {
        short[] piece = sound.read();
        if (piece == null) {
            remember(); // a very short one
            line.drain();
            String repeat = Settings.data.repeat;
            if (repeat.equals("Track")) {
                sound.seek(0);
                return;
            }
            way = 1;
            boolean last = index + 1 >= ORDER.size();
            index = last ? 0 : index + 1;
            open();
            if (last && repeat.equals("None")) {
                hold(true);
                tell(true);
            }
            return;
        }
        float volume = Settings.data.volume * Settings.data.volume; // so it feels even
        byte[] out = new byte[piece.length * 2];
        for (int i = 0; i < piece.length; i++) {
            int v = (int) (piece[i] * volume);
            out[i * 2] = (byte) v;
            out[i * 2 + 1] = (byte) (v >> 8);
        }
        line.write(out, 0, out.length);
        tell(false);
    }

    private static void open() {
        Songs.Track track = songs.get(ORDER.get(index));
        close();
        remembered = false;
        try {
            sound = Sound.open(track.path());
            AudioFormat format = new AudioFormat(sound.rate(), 16, sound.channels(), true, false);
            line = AudioSystem.getSourceDataLine(format);
            line.open(format, sound.rate() / 5 * format.getFrameSize()); // a fifth of a second
            line.start();
            playing = true;
        } catch (Exception | LinkageError e) {
            broken(e);
            return;
        }
        byte[] cover = Songs.readTag(track.path()).cover();
        if (cover != null) Pictures.song(track.title() + "|" + track.artist(), cover);
        tell(true);
    }

    private static void remember() {
        if (remembered) return;
        remembered = true;
        String file = Songs.nameOf(songs.get(ORDER.get(index)).path());
        Player.later(() -> Settings.played(file));
    }

    private static void close() {
        playing = false;
        if (line != null) {
            line.stop();
            line.flush();
            line.close();
        }
        if (sound != null) sound.close();
        line = null;
        sound = null;
    }

    /** This file doesn't work: say it, and try the next one. */
    private static void broken(Throwable why) {
        String name = songs.isEmpty() ? "?" : songs.get(ORDER.get(index)).title();
        Tunebox.LOGGER.warn("Can't play {}: {}", name, why.toString());
        Player.later(() -> MusicScreen.tell(MusicScreen.tr("cant_play", name)));
        close();
        now = null;
        if (++failed >= songs.size() || songs.isEmpty()) return;
        index = Math.floorMod(index + way, ORDER.size());
        run(FilePlayer::open);
    }

    private static void tell(boolean atOnce) {
        long time = System.currentTimeMillis();
        if (sound == null || line == null || !atOnce && time - told < 250) return;
        told = time;
        if (playing && sound.position() > 3000) {
            failed = 0;
            remember(); // a song that was skipped at once doesn't count
        }
        Songs.Track track = songs.get(ORDER.get(index));
        long waiting = (long) (line.getBufferSize() - line.available()) * 1000 / line.getFormat().getFrameSize() / sound.rate(); // read, but not heard yet
        now = new Player.Now(track.title(), track.artist(), APP, playing, Math.max(0, sound.position() - waiting), sound.length(), true, true, true, Settings.data.shuffle, Settings.data.repeat, true, time);
    }
}
