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
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private LinearLayout pairPanel;
    private LinearLayout remotePanel;
    private EditText codeField;
    private EditText lanField;
    private TextView pairError;
    private TextView counterView;
    private TextView connView;
    private Button relayBtn;
    private Button lanBtn;
    private String selectedTransport = "relay";

    private static final int REQ_SCAN = 1;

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
        pairPanel.addView(Ui.text(this, "Наведите камеру на QR-код на доске или введите код с экрана", 16, Ui.MUTED, false));

        LinearLayout codeCard = Ui.card(this);
        codeCard.addView(Ui.primary(this, "Сканировать QR-код", v -> startScan()));
        codeCard.addView(Ui.text(this, "или введите код вручную", 14, Ui.MUTED, false));
        codeField = Ui.field(this, "ABCD-EFGH");
        codeField.setGravity(Gravity.CENTER);
        codeField.setTextSize(28);
        codeField.setTypeface(Typeface.DEFAULT_BOLD);
        codeField.setLetterSpacing(0.12f);
        codeCard.addView(codeField);

        codeCard.addView(Ui.text(this, "Как связаться", 14, Ui.MUTED, false));
        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        relayBtn = modeButton("Интернет");
        lanBtn = modeButton("Локальная сеть");
        relayBtn.setOnClickListener(v -> selectTransport("relay"));
        lanBtn.setOnClickListener(v -> selectTransport("lan"));
        modes.addView(relayBtn);
        modes.addView(lanBtn);
        codeCard.addView(modes);

        lanField = Ui.field(this, "IP доски, например 192.168.43.20:8765");
        lanField.setText(Prefs.lanAddress(this));
        codeCard.addView(lanField);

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

        TextView switchLink = Ui.text(this, "Переключить связь: интернет / сеть", 15, Ui.MUTED, false);
        switchLink.setGravity(Gravity.CENTER);
        switchLink.setPadding(0, Ui.dp(this, 14), 0, 0);
        switchLink.setOnClickListener(v -> {
            String next = "lan".equals(Prefs.transport(this)) ? "relay" : "lan";
            Prefs.setTransport(this, next);
            startRemoteService();
            refresh();
        });
        remotePanel.addView(switchLink);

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
        selectTransport(Prefs.transport(this));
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
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SCAN || resultCode != RESULT_OK || data == null) return;
        Pairing p = Pairing.parse(data.getStringExtra(ScanActivity.EXTRA_TEXT));
        if (p == null) {
            pairError.setText("Это не QR-код Слайда. Наведите камеру на QR-код на доске.");
            return;
        }
        // Если доска передала адрес своей сети, подключаемся по сети; иначе через интернет.
        String transport = p.lan != null ? "lan" : "relay";
        if (p.lan != null) {
            Prefs.setLanAddress(this, p.lan);
            lanField.setText(p.lan);
        }
        selectTransport(transport);
        pairError.setText("");
        Prefs.setTransport(this, transport);
        Prefs.setCode(this, p.code);
        codeField.setText("");
        startRemoteService();
        showPanel();
    }

    private void startScan() {
        startActivityForResult(new Intent(this, ScanActivity.class), REQ_SCAN);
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

    private Button modeButton(String label) {
        Button b = Ui.button(this, label, Ui.SURFACE_2, Ui.TEXT, null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = Ui.dp(this, 4);
        lp.setMargins(0, Ui.dp(this, 10), m, 0);
        b.setLayoutParams(lp);
        b.setTextSize(14);
        return b;
    }

    private void selectTransport(String transport) {
        selectedTransport = "lan".equals(transport) ? "lan" : "relay";
        boolean lan = "lan".equals(selectedTransport);
        styleMode(relayBtn, !lan);
        styleMode(lanBtn, lan);
        lanField.setVisibility(lan ? View.VISIBLE : View.GONE);
    }

    private void styleMode(Button b, boolean selected) {
        b.setBackground(Ui.pressable(this, selected ? Ui.YELLOW : Ui.SURFACE_2, 16));
        b.setTextColor(selected ? Ui.BG : Ui.TEXT);
    }

    private void connect() {
        String code = Relay.normalize(codeField.getText().toString());
        if (!Relay.isValid(code)) {
            pairError.setText("Код из 8 символов, например ABCD-EFGH");
            return;
        }
        if ("lan".equals(selectedTransport)) {
            String addr = normalizeAddress(lanField.getText().toString());
            if (addr == null) {
                pairError.setText("Укажите адрес доски, например 192.168.43.20:8765");
                return;
            }
            Prefs.setLanAddress(this, addr);
        }
        pairError.setText("");
        Prefs.setTransport(this, selectedTransport);
        Prefs.setCode(this, code);
        codeField.setText("");
        startRemoteService();
        showPanel();
    }

    /** Приводит адрес к виду "хост:порт". Порт по умолчанию 8765. */
    static String normalizeAddress(String raw) {
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (s.indexOf(':') < 0) s = s + ":" + Prefs.DEFAULT_LAN_PORT;
        if (!s.matches("[A-Za-z0-9.\\-]+:[0-9]{2,5}")) return null;
        return s;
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

        String via = "lan".equals(RemoteService.transport) ? " · по сети" : " · через интернет";
        String conn;
        int color;
        if (!RemoteService.running) {
            conn = "Связь остановлена";
            color = Ui.MUTED;
        } else if (!RemoteService.relayOk) {
            conn = RemoteService.statusText.isEmpty() ? "Подключаемся…" : RemoteService.statusText;
            color = RemoteService.statusText.isEmpty() ? Ui.AMBER : Ui.RED;
        } else if (!hasState) {
            conn = "Ждём ответ доски…";
            color = Ui.AMBER;
        } else if (System.currentTimeMillis() - RemoteService.stateAt < 45000) {
            conn = "● Доска на связи" + via;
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
