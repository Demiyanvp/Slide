package app.slide.remote;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Обмен сообщениями с доской через сервис ntfy (та же схема, что в index.html).
 * Пульт шлёт cmd:next / cmd:prev / cmd:hello, доска отвечает state:<номер>.
 */
final class Relay {
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789";
    static final int CODE_LEN = 8;

    interface Listener {
        void onMessage(String msg);
        void onStatus(boolean connected);
    }

    static final class Subscription {
        volatile boolean running = true;
        volatile HttpURLConnection conn;

        void stop() {
            running = false;
            HttpURLConnection c = conn;
            if (c != null) c.disconnect();
        }
    }

    static String newCode() {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < CODE_LEN; i++) sb.append(ALPHABET.charAt(r.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    static String normalize(String s) {
        return s == null ? "" : s.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    static boolean isValid(String c) {
        if (c == null || c.length() != CODE_LEN) return false;
        for (int i = 0; i < c.length(); i++) {
            if (ALPHABET.indexOf(c.charAt(i)) < 0) return false;
        }
        return true;
    }

    static String display(String c) {
        return c.length() == CODE_LEN ? c.substring(0, 4) + "-" + c.substring(4) : c;
    }

    static String topic(String code) {
        return "slide-" + code.toLowerCase(Locale.ROOT);
    }

    static void publish(String server, String code, String msg) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(server + "/" + topic(code)).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            try (OutputStream os = c.getOutputStream()) {
                os.write(msg.getBytes(StandardCharsets.UTF_8));
            }
            int status = c.getResponseCode();
            if (status / 100 != 2) throw new IOException("HTTP " + status);
        } finally {
            c.disconnect();
        }
    }

    static Subscription subscribe(String server, String code, Listener l) {
        Subscription s = new Subscription();
        Thread t = new Thread(() -> loop(server, code, l, s), "slide-relay");
        t.setDaemon(true);
        t.start();
        return s;
    }

    private static void loop(String server, String code, Listener l, Subscription s) {
        long since = System.currentTimeMillis() / 1000L;
        Set<String> seen = new HashSet<>();
        while (s.running) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(server + "/" + topic(code) + "/sse?since=" + since).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(120000);
                c.setRequestProperty("Accept", "text/event-stream");
                s.conn = c;
                if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                l.onStatus(true);
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while (s.running && (line = r.readLine()) != null) {
                        if (line.startsWith("data:")) handle(line.substring(5).trim(), seen, l);
                    }
                }
            } catch (Exception e) {
                // Соединение оборвалось: переподключимся ниже.
            } finally {
                if (c != null) c.disconnect();
            }
            if (!s.running) break;
            l.onStatus(false);
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private static void handle(String json, Set<String> seen, Listener l) {
        try {
            JSONObject o = new JSONObject(json);
            if (!"message".equals(o.optString("event"))) return;
            if (!seen.add(o.optString("id"))) return;
            if (seen.size() > 500) seen.clear();
            l.onMessage(o.optString("message"));
        } catch (Exception ignored) {
            // Служебные строки (open, keepalive) пропускаем.
        }
    }
}
