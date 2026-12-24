package app.slide.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Фоновая служба пульта: держит связь с доской, пока приложение свёрнуто,
 * и отправляет команды переключения слайдов.
 * Два способа связи: через интернет (сервис ntfy) или напрямую по локальной сети.
 */
public final class RemoteService extends Service implements Relay.Listener {
    static volatile boolean running;
    static volatile boolean relayOk;
    static volatile long stateAt;
    static volatile int index;
    static volatile int total;
    static volatile String transport = "relay";
    static volatile String statusText = "";

    private static final String CHANNEL = "remote";
    private static volatile RemoteService instance;

    private Relay.Subscription sub;
    private ExecutorService io;
    private ScheduledExecutorService ticker;
    private Thread lanThread;
    private volatile boolean lanRunning;
    private PowerManager.WakeLock wake;

    /** Отправляет команду доске: "cmd:next" или "cmd:prev". */
    static void send(String cmd) {
        RemoteService s = instance;
        if (s != null) s.dispatch(cmd);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        io = Executors.newSingleThreadExecutor();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Сначала обязательно переходим в режим переднего плана, иначе Android выдаст ошибку.
        startInForeground();
        String code = Prefs.code(this);
        if (!Relay.isValid(code)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (wake == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slide:remote");
        }
        if (!wake.isHeld()) wake.acquire();

        running = true;
        stopConnections();
        transport = Prefs.transport(this);
        if ("lan".equals(transport)) {
            startLan();
        } else {
            sub = Relay.subscribe(Prefs.server(this), code, this);
            ticker = Executors.newSingleThreadScheduledExecutor();
            // Раз в 15 секунд сообщаем доске о себе: она ответит своим номером слайда.
            ticker.scheduleAtFixedRate(() -> publishSafe("cmd:hello"), 0, 15, TimeUnit.SECONDS);
        }
        return START_STICKY;
    }

    private void stopConnections() {
        if (sub != null) {
            sub.stop();
            sub = null;
        }
        if (ticker != null) {
            ticker.shutdownNow();
            ticker = null;
        }
        lanRunning = false;
        if (lanThread != null) {
            lanThread.interrupt();
            lanThread = null;
        }
    }

    private void dispatch(String cmd) {
        if ("lan".equals(transport)) {
            ExecutorService pool = io;
            if (pool == null || pool.isShutdown()) return;
            String c = cmd.replace("cmd:", "");
            try {
                pool.execute(() -> lanRequest("/api/cmd", "&c=" + c));
            } catch (Exception ignored) {
                // Служба уже остановлена.
            }
        } else {
            publishSafe(cmd);
        }
    }

    // ---------- Локальная сеть ----------

    private void startLan() {
        lanRunning = true;
        lanThread = new Thread(() -> {
            while (lanRunning) {
                lanRequest("/api/state", "");
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "slide-lan-poll");
        lanThread.setDaemon(true);
        lanThread.start();
    }

    /** Один запрос к доске по локальной сети. Ответ — состояние слайдов. */
    private void lanRequest(String path, String extra) {
        String addr = Prefs.lanAddress(this);
        String code = Prefs.code(this);
        if (addr.isEmpty() || !Relay.isValid(code)) {
            relayOk = false;
            statusText = "Не указан адрес доски";
            return;
        }
        HttpURLConnection c = null;
        try {
            URL url = new URL("http://" + addr + path + "?code=" + code + extra);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(3000);
            int status = c.getResponseCode();
            if (status == 403) {
                relayOk = false;
                statusText = "Доска не принимает этот код";
                return;
            }
            if (status != 200) throw new IllegalStateException("HTTP " + status);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            JSONObject o = new JSONObject(sb.toString());
            applyState(o.optInt("index", 0), o.optInt("total", 0));
            relayOk = true;
            statusText = "";
        } catch (Exception e) {
            relayOk = false;
            statusText = "Доска не отвечает по адресу " + addr;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------- Интернет (сервис ntfy) ----------

    @Override
    public void onMessage(String msg) {
        if (!msg.startsWith("state:")) return;
        try {
            String[] parts = msg.substring(6).split("/");
            int i = Integer.parseInt(parts[0].trim());
            int t = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 0;
            applyState(i, t);
        } catch (NumberFormatException ignored) {
            // Непонятное сообщение пропускаем.
        }
    }

    @Override
    public void onStatus(boolean connected) {
        relayOk = connected;
        statusText = connected ? "" : "Нет связи с сервисом";
    }

    private void applyState(int i, int t) {
        index = i;
        total = t;
        stateAt = System.currentTimeMillis();
    }

    private void publishSafe(String cmd) {
        final String code = Prefs.code(this);
        final String server = Prefs.server(this);
        ExecutorService pool = io;
        if (pool == null || pool.isShutdown() || code.isEmpty()) return;
        try {
            pool.execute(() -> {
                try {
                    Relay.publish(server, code, cmd);
                    relayOk = true;
                    statusText = "";
                } catch (Exception e) {
                    relayOk = false;
                    statusText = "Нет связи с сервисом";
                }
            });
        } catch (Exception ignored) {
            // Служба уже остановлена.
        }
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Связь с доской", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Слайд: пульт на связи")
                .setContentText("Нажмите, чтобы открыть пульт")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(1, n);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        relayOk = false;
        instance = null;
        stopConnections();
        if (wake != null && wake.isHeld()) wake.release();
        if (io != null) io.shutdownNow();
        super.onDestroy();
    }
}
