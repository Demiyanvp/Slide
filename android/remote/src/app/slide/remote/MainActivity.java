package app.slide.remote;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private LinearLayout pairPanel;
    private LinearLayout remotePanel;
    private EditText codeField;
    private TextView pairError;
    private TextView counterView;
    private TextView connView;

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
        // Пока пульт открыт, экран не гаснет.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        int pad = Ui.dp(this, 20);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(pad, pad + Ui.dp(this, 8), pad, pad);

        // ---- Подключение ----
        pairPanel = Ui.column(this);
        pairPanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pairPanel.addView(Ui.text(this, "СЛАЙД · ПУЛЬТ", 12, Ui.MUTED, true));
        pairPanel.addView(Ui.text(this, "Подключиться к доске", 28, Ui.TEXT, true));
        pairPanel.addView(Ui.text(this, "Введите код, который показан на экране доски", 16, Ui.MUTED, false));

        LinearLayout codeCard = Ui.card(this);
        codeField = Ui.field(this, "ABCD-EFGH");
        codeField.setGravity(Gravity.CENTER);
        codeField.setTextSize(28);
        codeField.setTypeface(Typeface.DEFAULT_BOLD);
        codeField.setLetterSpacing(0.12f);
        codeCard.addView(codeField);
        pairError = Ui.text(this, "", 14, Ui.RED, false);
        pairError.setGravity(Gravity.CENTER);
        codeCard.addView(pairError);
        codeCard.addView(Ui.primary(this, "Подключить", v -> connect()));
        pairPanel.addView(codeCard);
        root.addView(pairPanel);

        // ---- Пульт ----
        remotePanel = Ui.column(this);
        remotePanel.setVisibility(View.GONE);
        remotePanel.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout top = Ui.column(this);
        top.setGravity(Gravity.CENTER_HORIZONTAL);
        top.addView(Ui.text(this, "СЛАЙД", 12, Ui.MUTED, true));
        counterView = Ui.text(this, "—", 44, Ui.TEXT, true);
        counterView.setGravity(Gravity.CENTER);
        top.addView(counterView);
        connView = Ui.text(this, "", 14, Ui.MUTED, false);
        connView.setGravity(Gravity.CENTER);
        top.addView(connView);
        remotePanel.addView(top);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        rowLp.topMargin = Ui.dp(this, 16);
        row.setLayoutParams(rowLp);
        row.addView(Ui.arrow(this, "←", Ui.BLUE, Ui.press(() -> RemoteService.send("cmd:prev"))));
        row.addView(Ui.arrow(this, "→", Ui.YELLOW, Ui.press(() -> RemoteService.send("cmd:next"))));
        remotePanel.addView(row);

        TextView change = Ui.text(this, "Сменить код", 15, Ui.MUTED, false);
        change.setGravity(Gravity.CENTER);
        change.setPadding(0, Ui.dp(this, 14), 0, 0);
        change.setOnClickListener(v -> {
            stopRemoteService();
            Prefs.setCode(this, "");
            showPanel();
        });
        remotePanel.addView(change);
        root.addView(remotePanel);

        setContentView(root);
        showPanel();
        if (Relay.isValid(Prefs.code(this))) startRemoteService();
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

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Громкость тоже листает слайды, если пульт открыт.
        if (remotePanel.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                RemoteService.send("cmd:next");
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                RemoteService.send("cmd:prev");
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void connect() {
        String code = Relay.normalize(codeField.getText().toString());
        if (!Relay.isValid(code)) {
            pairError.setText("Код из 8 символов, например ABCD-EFGH");
            return;
        }
        pairError.setText("");
        Prefs.setCode(this, code);
        codeField.setText("");
        startRemoteService();
        showPanel();
    }

    private void showPanel() {
        boolean paired = Relay.isValid(Prefs.code(this));
        pairPanel.setVisibility(paired ? View.GONE : View.VISIBLE);
        remotePanel.setVisibility(paired ? View.VISIBLE : View.GONE);
        refresh();
    }

    private void refresh() {
        if (remotePanel.getVisibility() != View.VISIBLE) return;
        boolean hasState = RemoteService.stateAt != 0;
        if (!hasState) {
            counterView.setText("—");
        } else if (RemoteService.total > 0) {
            counterView.setText((RemoteService.index + 1) + " из " + RemoteService.total);
        } else {
            counterView.setText("Слайд " + (RemoteService.index + 1));
        }

        String conn;
        int color;
        if (!RemoteService.running) {
            conn = "Связь остановлена";
            color = Ui.MUTED;
        } else if (!RemoteService.relayOk) {
            conn = "Нет связи с сервисом";
            color = Ui.RED;
        } else if (!hasState) {
            conn = "Ждём ответ доски…";
            color = Ui.AMBER;
        } else if (System.currentTimeMillis() - RemoteService.stateAt < 45000) {
            conn = "● Доска на связи";
            color = Ui.GREEN;
        } else {
            conn = "Доска не отвечает";
            color = Ui.RED;
        }
        connView.setText(conn);
        Ui.pill(connView, color);
    }

    private void startRemoteService() {
        Intent i = new Intent(this, RemoteService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void stopRemoteService() {
        stopService(new Intent(this, RemoteService.class));
    }
}
