package app.slide.remote;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки пульта. */
final class Prefs {
    static final String DEFAULT_SERVER = "https://ntfy.sh";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("remote", Context.MODE_PRIVATE);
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
}
