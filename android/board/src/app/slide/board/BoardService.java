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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Фоновая служба доски: держит связь с пультом, даже когда приложение свёрнуто,
 * и по командам листает слайды в открытой презентации.
 */
public final class BoardService extends Service implements Relay.Listener {
    static volatile boolean running;
    static volatile boolean relayOk;
    static volatile long remoteSeenAt;
    static volatile String lastEvent = "";

    private static final String CHANNEL = "board";
    private Relay.Subscription sub;
    private ExecutorService io;
    private PowerManager.WakeLock wake;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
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
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slide:board");
        }
        if (!wake.isHeld()) wake.acquire();
        if (sub != null) sub.stop();
        running = true;
        sub = Relay.subscribe(Prefs.server(this), code, this);
        publishState();
        return START_STICKY;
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
        boolean ok = SlideAccessibilityService.flip(next, Prefs.mode(this));
        if (ok) {
            Prefs.setIndex(this, Prefs.index(this) + (next ? 1 : -1));
            lastEvent = next ? "Последнее действие: вперёд" : "Последнее действие: назад";
        } else {
            lastEvent = "Не удалось перелистнуть: включите службу «Слайд» в настройках";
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
        running = false;
        relayOk = false;
        if (sub != null) sub.stop();
        if (wake != null && wake.isHeld()) wake.release();
        if (io != null) io.shutdownNow();
        super.onDestroy();
    }
}
