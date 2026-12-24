package app.slide.remote;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = dp(16);
        root.setPadding(p, p, p, p);
        scroll.addView(root);

        // Экран ввода кода
        pairPanel = new LinearLayout(this);
        pairPanel.setOrientation(LinearLayout.VERTICAL);
        pairPanel.addView(text("Слайд · Пульт", 26, true));
        pairPanel.addView(text("Введите код, который показан на доске", 16, false));
        codeField = new EditText(this);
        codeField.setSingleLine(true);
        codeField.setHint("ABCD-EFGH");
        codeField.setGravity(Gravity.CENTER);
        codeField.setTextSize(24);
        pairPanel.addView(codeField);
        pairError = text("", 14, false);
        pairError.setTextColor(Color.parseColor("#B91C1C"));
        pairPanel.addView(pairError);
        pairPanel.addView(button("Подключить", v -> connect()));
        root.addView(pairPanel);

        // Экран пульта
        remotePanel = new LinearLayout(this);
        remotePanel.setOrientation(LinearLayout.VERTICAL);
        remotePanel.setVisibility(View.GONE);
        counterView = text("— / —", 30, true);
        counterView.setGravity(Gravity.CENTER);
        remotePanel.addView(counterView);
        connView = text("", 15, false);
        connView.setGravity(Gravity.CENTER);
        remotePanel.addView(connView);

        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.HORIZONTAL);
        Button prev = arrow("←", "#38BDF8");
        Button next = arrow("→", "#FACC15");
        prev.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) RemoteService.send("cmd:prev");
            return true;
        });
        next.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) RemoteService.send("cmd:next");
            return true;
        });
        pad.addView(prev);
        pad.addView(next);
        remotePanel.addView(pad);

        remotePanel.addView(button("Сменить код", v -> {
            stopRemoteService();
            Prefs.setCode(this, "");
            showPanel();
        }));
        root.addView(remotePanel);

        setContentView(scroll);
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
            counterView.setText("— / —");
        } else if (RemoteService.total > 0) {
            counterView.setText("Слайд " + (RemoteService.index + 1) + " из " + RemoteService.total);
        } else {
            counterView.setText("Слайд " + (RemoteService.index + 1));
        }

        String conn;
        boolean ok = false;
        if (!RemoteService.running) {
            conn = "Связь остановлена";
        } else if (!RemoteService.relayOk) {
            conn = "Нет связи с сервисом (проверьте интернет)";
        } else if (!hasState) {
            conn = "Ждём ответ доски…";
        } else if (System.currentTimeMillis() - RemoteService.stateAt < 45000) {
            conn = "Доска на связи";
            ok = true;
        } else {
            conn = "Доска не отвечает";
        }
        connView.setText(conn);
        connView.setTextColor(ok ? Color.parseColor("#15803D") : Color.parseColor("#B45309"));
    }

    private void startRemoteService() {
        Intent i = new Intent(this, RemoteService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void stopRemoteService() {
        stopService(new Intent(this, RemoteService.class));
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setPadding(0, dp(8), 0, dp(4));
        if (bold) t.setTypeface(t.getTypeface(), Typeface.BOLD);
        return t;
    }

    private Button button(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private Button arrow(String label, String color) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(72);
        b.setTextColor(Color.parseColor("#0F172A"));
        b.setTypeface(b.getTypeface(), Typeface.BOLD);
        b.setBackgroundColor(Color.parseColor(color));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(360), 1f);
        lp.setMargins(dp(4), dp(12), dp(4), dp(12));
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
