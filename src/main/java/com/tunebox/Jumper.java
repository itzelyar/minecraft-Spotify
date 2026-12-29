package com.tunebox;

import java.util.ArrayList;
import java.util.List;

/**
 * Goes to any song that you have heard in the browser, only with the buttons "back" and "next".
 * It remembers in which order the songs came. When you click a song that is three songs before this one, it presses "back" three
 * times. After that it looks which song really plays, and presses again if it isn't the right one yet.
 */
final class Jumper {
    private static final int MOST = 300, MOST_OLD = 12;
    /** Between two presses, and until Windows knows the new song. */
    private static final long PRESS = 250, SETTLE = 1700;
    /** After this time "back" only starts the same song again. */
    private static final long RESTARTS = 2700;
    private static final long LONGEST_AD = 180_000;

    /** Where we are in the line. */
    private static int at = -1;
    private static String current = "";
    /** The last button: 1 = next, -1 = back. It tells us on which side a new song is. */
    private static int way;
    private static long pressed;

    // the jump
    private static Settings.Song target;
    private static String before = "";
    private static int left, stuck, presses, limit;
    private static long nextPress, settled, adSince;

    private Jumper() {}

    private static List<Settings.Song> line() { return Settings.data.line; }

    private static String key(Settings.Song s) { return s.title + "|" + s.artist; }

    /** The place of a song in a line, the nearest one when it is there more than once. -1 = it isn't there. */
    private static int find(List<Settings.Song> line, String key, int near) {
        int best = -1;
        for (int i = 0; i < line.size(); i++) {
            if (key(line.get(i)).equals(key) && (best < 0 || Math.abs(i - near) < Math.abs(best - near))) best = i;
        }
        return best;
    }

    /** How many songs away: -2 = two times back. null = we don't know the way. */
    static Integer distance(Settings.Song song) {
        if (at < 0 || current.isEmpty() || Player.browser() == null) return null;
        int i = find(line(), key(song), at);
        return i < 0 ? null : i - at;
    }

    static boolean isTarget(Settings.Song song) { return target != null && key(target).equals(key(song)); }

    static String current() { return current; }

    static int place() { return at; }

    // ------------------------------------------------------------------ learning the order

    /** A normal press of next or back. */
    static void button(int direction) {
        target = null;
        way = direction;
        pressed = System.currentTimeMillis();
    }

    /** While there is an ad, the browser doesn't allow "next". An ad isn't a song. */
    private static boolean isSong(Player.Now now) { return now.canNext() && !now.title().isBlank(); }

    static void tick(Player.Now now) {
        if (now != null && isSong(now) && !now.key().equals(current)) {
            moved(Settings.Song.of(now.title(), now.artist(), ""), now.key());
            current = now.key();
            Settings.save();
        }
        if (target != null) jump(now);
    }

    private static void moved(Settings.Song song, String key) {
        boolean start = current.isEmpty();
        int side = System.currentTimeMillis() - pressed < 5000 ? way : 0;
        int known = find(line(), key, at + side);
        if (known >= 0) {
            at = known;
            return;
        }
        if (target == null) { // maybe you are in an older playlist again
            for (List<Settings.Song> old : List.copyOf(Settings.data.oldLines)) {
                int i = find(old, key, 0);
                if (i < 0) continue;
                Settings.data.oldLines.remove(old);
                keep(line());
                Settings.data.line = new ArrayList<>(old);
                at = i;
                return;
            }
        }
        if (start) { // the game has just started: we don't know how to get to the other songs
            keep(line());
            Settings.data.line = new ArrayList<>();
            at = -1;
        }
        if (side < 0 && at >= 0) {
            line().add(at, song);
        } else {
            if (side == 0 && target == null && at + 1 < line().size()) { // another song than last time: it goes on in another way
                keep(line());
                line().subList(at + 1, line().size()).clear();
            }
            line().add(++at, song);
        }
        if (line().size() > MOST) {
            boolean first = at > MOST / 2;
            line().remove(first ? 0 : line().size() - 1);
            if (first) at--;
        }
    }

    private static void keep(List<Settings.Song> line) {
        if (line.size() < 2) return;
        Settings.data.oldLines.addFirst(new ArrayList<>(line));
        while (Settings.data.oldLines.size() > MOST_OLD) Settings.data.oldLines.removeLast();
    }

    // ------------------------------------------------------------------ jumping

    static void to(Settings.Song song) {
        Integer distance = distance(song);
        if (distance == null || isTarget(song)) return;
        Player.useBrowser();
        if (distance == 0) { // it is already this song, maybe paused
            target = null;
            if (!Player.browser().playing()) Player.press("toggle");
            return;
        }
        target = song;
        before = "";
        left = stuck = presses = 0;
        limit = Math.abs(distance) * 2 + 10;
        settled = adSince = 0;
        MusicScreen.tell(MusicScreen.tr(distance < 0 ? "jump_back" : "jump_next", song.title, Math.abs(distance)));
    }

    private static void jump(Player.Now now) {
        long time = System.currentTimeMillis();
        if (now == null) { // the browser is closed
            target = null;
            return;
        }
        if (!isSong(now)) {
            if (adSince == 0) {
                adSince = time;
                MusicScreen.tell(MusicScreen.tr("jump_ad"));
            }
            if (time - adSince > LONGEST_AD) target = null;
            settled = time + SETTLE;
            left = 0;
            return;
        }
        adSince = 0;
        if (left > 0) {
            if (time < nextPress) return;
            Player.press(way > 0 ? "next" : "back");
            pressed = time;
            presses++;
            left--;
            nextPress = time + PRESS;
            settled = time + SETTLE;
            return;
        }
        if (time < settled || now.time() < settled - 600) return; // wait for fresh news
        if (current.equals(key(target))) {
            if (!now.playing()) Player.press("toggle");
            target = null;
            return;
        }
        int goal = find(line(), key(target), at);
        stuck = current.equals(before) ? stuck + 1 : 0;
        before = current;
        if (goal < 0 || goal == at || stuck >= 2 || presses >= limit) {
            lost();
            return;
        }
        way = goal > at ? 1 : -1;
        left = Math.min(Math.abs(goal - at) + (way < 0 && now.positionNow() > RESTARTS ? 1 : 0), limit - presses);
        nextPress = 0;
    }

    /** It doesn't get there: the song is in another playlist, or shuffle has mixed the songs. So this way is wrong. */
    private static void lost() {
        MusicScreen.tell(MusicScreen.tr("jump_lost", target.title));
        target = null;
        if (at < 0) return;
        if (way < 0) {
            keep(line().subList(0, at));
            line().subList(0, at).clear();
            at = 0;
        } else if (at + 1 < line().size()) {
            keep(line());
            line().subList(at + 1, line().size()).clear();
        }
        Settings.save();
    }
}
