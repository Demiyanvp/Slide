package app.slide.board;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Небольшой HTTP-сервер в локальной сети. Пульт подключается к нему напрямую,
 * интернет не нужен. Запросы:
 *   GET /api/state?code=КОД        — состояние (пульт вызывает это раз в секунду)
 *   GET /api/cmd?code=КОД&c=next   — команда next / prev
 * Ответ всегда JSON: {"index": N, "total": 0}.
 */
final class LocalServer {
    static final int PORT = 8765;

    interface Commands {
        /** Возвращает ответ или null, если код неверный. */
        JSONObject handle(String code, String cmd);
    }

    private final Commands commands;
    private ServerSocket server;
    private ExecutorService pool;
    private volatile boolean running;

    LocalServer(Commands commands) {
        this.commands = commands;
    }

    synchronized void start() throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(PORT));
        server = ss;
        pool = Executors.newCachedThreadPool();
        running = true;
        Thread t = new Thread(this::acceptLoop, "slide-local");
        t.setDaemon(true);
        t.start();
    }

    synchronized void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        if (pool != null) pool.shutdownNow();
        server = null;
    }

    /** Адреса доски для пульта, например "192.168.43.20:8765". */
    /**
     * Основной адрес для QR-кода: IP:порт локальной сети (Wi-Fi, точка доступа или Ethernet).
     * Возвращает null, если сети нет.
     */
    static String firstAddress() {
        String preferred = null;
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName();
                // Мобильный интернет (rmnet, ccmni) для пульта в той же сети не подходит.
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")) continue;
                boolean local = name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")
                        || name.startsWith("eth") || name.startsWith("rndis") || name.startsWith("usb");
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String addr = a.getHostAddress() + ":" + PORT;
                    if (local && preferred == null) preferred = addr;
                    if (fallback == null) fallback = addr;
                }
            }
        } catch (Exception ignored) {
        }
        return preferred != null ? preferred : fallback;
    }

    static String addresses() {
        StringBuilder sb = new StringBuilder();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(a.getHostAddress()).append(':').append(PORT);
                }
            }
        } catch (Exception ignored) {
        }
        return sb.length() == 0 ? "нет адреса (подключите Wi-Fi или точку доступа)" : sb.toString();
    }

    private void acceptLoop() {
        ServerSocket ss = server;
        ExecutorService workers = pool;
        while (running) {
            try {
                Socket s = ss.accept();
                workers.execute(() -> handle(s));
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(5000);
            BufferedReader r = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String requestLine = r.readLine();
            String header;
            while ((header = r.readLine()) != null && !header.isEmpty()) {
                // Заголовки нам не нужны, читаем до пустой строки.
            }
            if (requestLine == null) return;

            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || !"GET".equals(parts[0])) {
                write(socket, 405, "{\"error\":\"method\"}");
                return;
            }
            URI uri = new URI(parts[1]);
            String path = uri.getPath();
            String query = uri.getRawQuery() == null ? "" : uri.getRawQuery();
            String code = param(query, "code");

            String cmd;
            if ("/api/state".equals(path)) {
                cmd = "state";
            } else if ("/api/cmd".equals(path)) {
                cmd = param(query, "c");
            } else {
                write(socket, 404, "{\"error\":\"not found\"}");
                return;
            }

            JSONObject res = commands.handle(code, cmd);
            if (res == null) {
                write(socket, 403, "{\"error\":\"bad code\"}");
            } else {
                write(socket, 200, res.toString());
            }
        } catch (Exception ignored) {
            // Битый запрос или обрыв связи: просто закрываем соединение.
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String param(String query, String name) {
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            if (name.equals(pair.substring(0, eq))) {
                try {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return "";
                }
            }
        }
        return "";
    }

    private static void write(Socket socket, int status, String body) throws IOException {
        String reason;
        switch (status) {
            case 200: reason = "OK"; break;
            case 403: reason = "Forbidden"; break;
            case 404: reason = "Not Found"; break;
            default: reason = "Method Not Allowed"; break;
        }
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream os = socket.getOutputStream();
        os.write(head.getBytes(StandardCharsets.US_ASCII));
        os.write(data);
        os.flush();
    }
}
