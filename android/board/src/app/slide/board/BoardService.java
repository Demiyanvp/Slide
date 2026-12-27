package app.slide.board;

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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Фоновая служба доски: принимает команды с пульта и листает слайды в открытой презентации.
 * Команды приходят двумя путями: через интернет (сервис ntfy) и напрямую по локальной сети.
 */
public final class BoardService extends Service implements Relay.Listener {
    static volatile boolean running;
    static volatile boolean relayOk;
    static volatile boolean localOk;
    static volatile long remoteSeenAt;
    static volatile String lastEvent = "";
    /** Работающая служба: нужна, чтобы сообщить пульту об изменении из режима презентации. */
    private static volatile BoardService instance;

    private static final String CHANNEL = "board";
    private Relay.Subscription sub;
    private ExecutorService io;
    private PowerManager.WakeLock wake;
    private LocalServer local;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        io = Executors.newSingleThreadExecutor();
        instance = this;
    }

    /** Вызывается из режима презентации, когда страница переключена касанием у доски. */
    static void notifyLocalChange() {
        BoardService s = instance;
        if (s != null) s.publishState();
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
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slide:board");
        }
        if (!wake.isHeld()) wake.acquire();

        running = true;
        if (sub != null) sub.stop();
        sub = Relay.subscribe(Prefs.server(this), code, this);

        startLocalServer();
        publishState();
        return START_STICKY;
    }

    private void startLocalServer() {
        if (local == null) local = new LocalServer(this::localCommand);
        try {
            local.start();
            localOk = true;
        } catch (Exception e) {
            localOk = false;
            lastEvent = "Локальный сервер не запустился: порт " + LocalServer.PORT + " занят";
        }
    }

    /** Команда из локальной сети. Возвращает состояние или null, если код неверный. */
    private JSONObject localCommand(String code, String cmd) {
        if (!Relay.isValid(Relay.normalize(code)) || !Relay.normalize(code).equals(Prefs.code(this))) {
            return null;
        }
        remoteSeenAt = System.currentTimeMillis();
        if ("next".equals(cmd)) step(true);
        else if ("prev".equals(cmd)) step(false);
        try {
            JSONObject o = new JSONObject();
            o.put("index", Prefs.index(this));
            o.put("total", 0);
            return o;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void onMessage(String msg) {
        if ("cmd:hello".equals(msg)) {
            remoteSeenAt = System.currentTimeMillis();
            publishState();
        } else if ("cmd:next".equals(msg)) {
            remoteSeenAt = System.currentTimeMillis();
            step(true);
        } else if ("cmd:prev".equals(msg)) {
            remoteSeenAt = System.currentTimeMillis();
            step(false);
        }
    }

    @Override
    public void onStatus(boolean connected) {
        relayOk = connected;
    }

    private void step(boolean next) {
        PresentActivity show = PresentActivity.active;
        if (show != null) {
            // Открыт режим презентации: листаем его страницы, специальные возможности не нужны.
            int idx = show.stepFromRemote(next);
            lastEvent = "Презентация: слайд " + (idx + 1);
        } else {
            boolean ok = SlideAccessibilityService.flip(next, Prefs.mode(this));
            if (ok) {
                Prefs.setIndex(this, Prefs.index(this) + (next ? 1 : -1));
                lastEvent = next ? "Последнее действие: вперёд" : "Последнее действие: назад";
            } else {
                lastEvent = "Не удалось перелистнуть: включите службу «Слайд» в настройках";
            }
        }
        publishState();
    }

    private void publishState() {
        final String code = Prefs.code(this);
        final String server = Prefs.server(this);
        final String msg = "state:" + Prefs.index(this);
        ExecutorService pool = io;
        if (pool == null || pool.isShutdown()) return;
        pool.execute(() -> {
            try {
                Relay.publish(server, code, msg);
                relayOk = true;
            } catch (Exception e) {
                relayOk = false;
            }
        });
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Связь с пультом", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Слайд: доска на связи")
                .setContentText("Команды с пульта листают слайды")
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
        if (instance == this) instance = null;
        running = false;
        relayOk = false;
        localOk = false;
        if (sub != null) sub.stop();
        if (local != null) local.stop();
        if (wake != null && wake.isHeld()) wake.release();
        if (io != null) io.shutdownNow();
        super.onDestroy();
    }
}
