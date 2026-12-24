package app.slide.board;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки доски. */
final class Prefs {
    static final String DEFAULT_SERVER = "https://ntfy.sh";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("board", Context.MODE_PRIVATE);
    }

    static String code(Context c) {
        return Relay.normalize(sp(c).getString("code", ""));
    }

    static void setCode(Context c, String code) {
        sp(c).edit().putString("code", code).apply();
    }

    static String server(Context c) {
        return sp(c).getString("server", DEFAULT_SERVER);
    }

    static void setServer(Context c, String server) {
        String s = server.trim();
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = DEFAULT_SERVER;
        sp(c).edit().putString("server", s.replaceAll("/+$", "")).apply();
    }

    /** "swipe" — свайп справа налево, "tap" — нажатие у правого края. */
    static String mode(Context c) {
        return sp(c).getString("mode", "swipe");
    }

    static void setMode(Context c, String mode) {
        sp(c).edit().putString("mode", mode).apply();
    }

    /** Номер текущего слайда, который считает доска (0 — первый). */
    static int index(Context c) {
        return sp(c).getInt("index", 0);
    }

    static void setIndex(Context c, int index) {
        sp(c).edit().putInt("index", Math.max(0, index)).apply();
    }
}
