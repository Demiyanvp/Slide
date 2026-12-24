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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Фоновая служба пульта: держит связь с доской, пока приложение свёрнуто,
 * и отправляет команды переключения слайдов.
 */
public final class RemoteService extends Service implements Relay.Listener {
    static volatile boolean running;
    static volatile boolean relayOk;
    static volatile long stateAt;
    static volatile int index;
    static volatile int total;

    private static final String CHANNEL = "remote";
    private static volatile RemoteService instance;

    private Relay.Subscription sub;
    private ExecutorService io;
    private ScheduledExecutorService ticker;
    private PowerManager.WakeLock wake;

    /** Отправляет команду доске: "cmd:next" или "cmd:prev". */
    static void send(String cmd) {
        RemoteService s = instance;
        if (s != null) s.publishSafe(cmd);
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
        if (sub != null) sub.stop();
        running = true;
        sub = Relay.subscribe(Prefs.server(this), code, this);
        if (ticker != null) ticker.shutdownNow();
        ticker = Executors.newSingleThreadScheduledExecutor();
        // Раз в 15 секунд сообщаем доске о себе: она ответит своим номером слайда.
        ticker.scheduleAtFixedRate(() -> publishSafe("cmd:hello"), 0, 15, TimeUnit.SECONDS);
        return START_STICKY;
    }

    @Override
    public void onMessage(String msg) {
        if (!msg.startsWith("state:")) return;
        try {
            String[] parts = msg.substring(6).split("/");
            index = Integer.parseInt(parts[0].trim());
            total = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 0;
            stateAt = System.currentTimeMillis();
        } catch (NumberFormatException ignored) {
            // Непонятное сообщение пропускаем.
        }
    }

    @Override
    public void onStatus(boolean connected) {
        relayOk = connected;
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
                } catch (Exception e) {
                    relayOk = false;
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
        if (sub != null) sub.stop();
        if (ticker != null) ticker.shutdownNow();
        if (wake != null && wake.isHeld()) wake.release();
        if (io != null) io.shutdownNow();
        super.onDestroy();
    }
}
