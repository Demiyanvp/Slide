package app.slide.remote;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки пульта. */
final class Prefs {
    static final String DEFAULT_SERVER = "https://ntfy.sh";
    static final String DEFAULT_LAN_PORT = "8765";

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

    /** "relay" — через интернет, "lan" — напрямую по локальной сети. */
    static String transport(Context c) {
        return sp(c).getString("transport", "relay");
    }

    static void setTransport(Context c, String transport) {
        sp(c).edit().putString("transport", transport).apply();
    }

    /** Адрес доски в локальной сети, например "192.168.43.20:8765". */
    static String lanAddress(Context c) {
        return sp(c).getString("lan", "");
    }

    static void setLanAddress(Context c, String address) {
        sp(c).edit().putString("lan", address).apply();
    }
}
