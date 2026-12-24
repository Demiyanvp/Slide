package app.slide.board;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private TextView codeView;
    private TextView accView;
    private TextView statusView;
    private TextView counterView;
    private Button runBtn;
    private Button modeBtn;
    private EditText serverField;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        if (!Relay.isValid(Prefs.code(this))) Prefs.setCode(this, Relay.newCode());

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = column();
        scroll.addView(root);

        root.addView(text("Слайд · Доска", 26, true));
        root.addView(text("Код для пульта (введите его на телефоне):", 15, false));
        codeView = text("", 40, true);
        codeView.setTextColor(Color.parseColor("#1D4ED8"));
        root.addView(codeView);
        root.addView(button("Новый код", v -> {
            stopBoardService();
            Prefs.setCode(this, Relay.newCode());
            refresh();
        }));

        root.addView(text("1. Управление слайдами", 18, true));
        accView = text("", 15, false);
        root.addView(accView);
        root.addView(button("Включить службу «Слайд» в настройках", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));

        root.addView(text("2. Связь с пультом", 18, true));
        statusView = text("", 15, false);
        root.addView(statusView);
        runBtn = button("", v -> {
            if (BoardService.running) stopBoardService();
            else startBoardService();
            refresh();
        });
        root.addView(runBtn);

        root.addView(text("3. Слайды", 18, true));
        counterView = text("", 15, false);
        root.addView(counterView);
        root.addView(button("Сбросить счётчик: сейчас открыт первый слайд", v -> {
            Prefs.setIndex(this, 0);
            BoardService.lastEvent = "Счётчик сброшен на первый слайд";
            refresh();
        }));
        modeBtn = button("", v -> {
            Prefs.setMode(this, "swipe".equals(Prefs.mode(this)) ? "tap" : "swipe");
            refresh();
        });
        root.addView(modeBtn);

        root.addView(text("Сервис связи", 15, true));
        serverField = new EditText(this);
        serverField.setSingleLine(true);
        serverField.setText(Prefs.server(this));
        root.addView(serverField);
        root.addView(button("Сохранить сервис связи", v -> {
            Prefs.setServer(this, serverField.getText().toString());
            serverField.setText(Prefs.server(this));
            Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show();
        }));

        root.addView(text("Откройте презентацию на доске и оставьте её открытой: приложение листает слайды в ней, когда приходит команда с пульта. Чтобы связь не обрывалась в фоне, отключите для «Слайд» оптимизацию батареи.", 14, false));

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        super.onPause();
    }

    private void refresh() {
        codeView.setText(Relay.display(Prefs.code(this)));

        boolean acc = SlideAccessibilityService.instance != null;
        accView.setText(acc
                ? "Управление слайдами: включено"
                : "Управление слайдами выключено. Включите службу «Слайд» в настройках.");
        accView.setTextColor(acc ? Color.parseColor("#15803D") : Color.parseColor("#B91C1C"));

        runBtn.setText(BoardService.running ? "Остановить связь" : "Запустить связь");

        String status;
        long seen = BoardService.remoteSeenAt;
        if (!BoardService.running) status = "Связь не запущена";
        else if (!BoardService.relayOk) status = "Нет связи с сервисом (проверьте интернет)";
        else if (seen == 0 || System.currentTimeMillis() - seen > 40000) status = "Связь есть, пульт не подключён";
        else status = "Пульт подключён";
        statusView.setText(status);

        counterView.setText("Номер слайда по счётчику: " + (Prefs.index(this) + 1)
                + (BoardService.lastEvent.isEmpty() ? "" : ". " + BoardService.lastEvent));

        modeBtn.setText("swipe".equals(Prefs.mode(this))
                ? "Режим жеста: свайп справа налево"
                : "Режим жеста: нажатие у правого края");
    }

    private void startBoardService() {
        Intent i = new Intent(this, BoardService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void stopBoardService() {
        stopService(new Intent(this, BoardService.class));
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        l.setPadding(p, p, p, p);
        l.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setPadding(0, dp(8), 0, dp(4));
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    private Button button(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
