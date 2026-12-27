package app.slide.board;

import android.Manifest;
import android.database.Cursor;
import android.graphics.Color;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;

public final class MainActivity extends Activity {
    private TextView codeView;
    private ImageView qrView;
    private TextView qrHint;
    private ImageView lanQrView;
    private TextView lanQrHint;
    private Button lanQrButton;
    private boolean lanQrShown;
    private TextView accView;
    private TextView statusView;
    private TextView lanView;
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

        int pad = Ui.dp(this, 20);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout root = Ui.column(this);
        root.setPadding(pad, pad + Ui.dp(this, 8), pad, pad);
        scroll.addView(root);

        root.addView(Ui.text(this, "СЛАЙД · ДОСКА", 12, Ui.MUTED, true));
        root.addView(Ui.text(this, "Управление презентацией", 26, Ui.TEXT, true));

        // ---- Код для пульта ----
        LinearLayout codeCard = Ui.card(this);
        codeCard.addView(Ui.text(this, "Код для пульта", 15, Ui.MUTED, false));
        codeView = Ui.text(this, "", 40, Ui.BLUE, true);
        codeView.setLetterSpacing(0.12f);
        codeCard.addView(codeView);
        qrView = new ImageView(this);
        qrView.setBackgroundColor(Color.WHITE);
        qrView.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        qrView.setContentDescription("QR-код для пульта");
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(Ui.dp(this, 230), Ui.dp(this, 230));
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        qrLp.topMargin = Ui.dp(this, 12);
        qrView.setLayoutParams(qrLp);
        codeCard.addView(qrView);
        qrHint = Ui.text(this, "Отсканируйте QR в приложении «Слайд Пульт» или введите код вручную.", 13, Ui.MUTED, false);
        codeCard.addView(qrHint);
        codeCard.addView(Ui.secondary(this, "Новый код", v -> {
            stopBoardService();
            Prefs.setCode(this, Relay.newCode());
            refresh();
        }));
        root.addView(codeCard);

        // ---- Режим презентации ----
        LinearLayout presentCard = Ui.card(this);
        presentCard.addView(Ui.text(this, "Режим презентации", 15, Ui.MUTED, false));
        presentCard.addView(Ui.text(this, "PDF, PowerPoint (.pptx) или картинки открываются на весь экран. Листать можно с пульта или касанием: левый край назад, правый вперёд. Специальные возможности не нужны.", 13, Ui.MUTED, false));
        presentCard.addView(Ui.primary(this, "Выбрать файл и показать", v -> pickPresentation()));
        root.addView(presentCard);

        // ---- Служба управления ----
        LinearLayout accCard = Ui.card(this);
        accCard.addView(Ui.text(this, "Управление слайдами", 15, Ui.MUTED, false));
        accView = Ui.text(this, "", 15, Ui.MUTED, false);
        accCard.addView(accView);
        accCard.addView(Ui.secondary(this, "Открыть настройки службы", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        root.addView(accCard);

        // ---- Связь ----
        LinearLayout linkCard = Ui.card(this);
        linkCard.addView(Ui.text(this, "Связь с пультом", 15, Ui.MUTED, false));
        statusView = Ui.text(this, "", 15, Ui.TEXT, false);
        linkCard.addView(statusView);
        runBtn = Ui.primary(this, "", v -> {
            if (BoardService.running) stopBoardService();
            else startBoardService();
            refresh();
        });
        linkCard.addView(runBtn);
        root.addView(linkCard);

        // ---- Локальная сеть (без интернета) ----
        LinearLayout lanCard = Ui.card(this);
        lanCard.addView(Ui.text(this, "Локальная сеть (без интернета)", 15, Ui.MUTED, false));
        lanView = Ui.text(this, "", 15, Ui.TEXT, false);
        lanCard.addView(lanView);
        lanQrView = new ImageView(this);
        lanQrView.setBackgroundColor(Color.WHITE);
        lanQrView.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        lanQrView.setContentDescription("QR-код локальной сети для пульта");
        LinearLayout.LayoutParams lanLp = new LinearLayout.LayoutParams(Ui.dp(this, 230), Ui.dp(this, 230));
        lanLp.gravity = Gravity.CENTER_HORIZONTAL;
        lanLp.topMargin = Ui.dp(this, 12);
        lanQrView.setLayoutParams(lanLp);
        lanQrButton = Ui.secondary(this, "Показать QR для локальной сети", v -> {
            lanQrShown = !lanQrShown;
            updateQr();
        });
        lanCard.addView(lanQrButton);
        lanCard.addView(lanQrView);
        lanQrHint = Ui.text(this, "", 13, Ui.MUTED, false);
        lanCard.addView(lanQrHint);
        lanCard.addView(Ui.text(this, "Пульт в той же Wi-Fi сети (или на точке доступа этого телефона) вводит один из этих адресов и код выше.", 13, Ui.MUTED, false));
        root.addView(lanCard);

        // ---- Слайды ----
        LinearLayout slideCard = Ui.card(this);
        slideCard.addView(Ui.text(this, "Слайды", 15, Ui.MUTED, false));
        counterView = Ui.text(this, "", 18, Ui.TEXT, false);
        slideCard.addView(counterView);
        slideCard.addView(Ui.secondary(this, "Сбросить счётчик на первый слайд", v -> {
            Prefs.setIndex(this, 0);
            BoardService.lastEvent = "Счётчик сброшен на первый слайд";
            refresh();
        }));
        modeBtn = Ui.secondary(this, "", v -> {
            Prefs.setMode(this, "swipe".equals(Prefs.mode(this)) ? "tap" : "swipe");
            refresh();
        });
        slideCard.addView(modeBtn);
        root.addView(slideCard);

        // ---- Сервис связи ----
        LinearLayout srvCard = Ui.card(this);
        srvCard.addView(Ui.text(this, "Сервис связи", 15, Ui.MUTED, false));
        serverField = Ui.field(this, "https://ntfy.sh");
        serverField.setText(Prefs.server(this));
        srvCard.addView(serverField);
        srvCard.addView(Ui.secondary(this, "Сохранить", v -> {
            Prefs.setServer(this, serverField.getText().toString());
            serverField.setText(Prefs.server(this));
            Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show();
        }));
        root.addView(srvCard);

        TextView hint = Ui.text(this, "Откройте презентацию на доске и оставьте её открытой: приложение листает слайды в ней, когда приходит команда с пульта. Чтобы связь не обрывалась в фоне, отключите для «Слайд» оптимизацию батареи.", 14, Ui.MUTED, false);
        hint.setLayoutParams(Ui.matchWrap(this, 4, 0));
        root.addView(hint);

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

    /**
     * Верхний QR всегда содержит только код: пульт подключается через интернет.
     * QR для локальной сети (код, адрес и порт) показывается и прячется кнопкой в карточке «Локальная сеть».
     */
    private void updateQr() {
        paint(qrView, "slide:" + Prefs.code(this));

        String lan = LocalServer.firstAddress();
        lanQrButton.setText(lanQrShown ? "Спрятать QR для локальной сети" : "Показать QR для локальной сети");
        lanQrHint.setVisibility(lanQrShown ? View.VISIBLE : View.GONE);
        if (!lanQrShown) {
            lanQrView.setVisibility(View.GONE);
            return;
        }
        if (lan == null) {
            lanQrView.setVisibility(View.GONE);
            lanQrHint.setText("Локальной сети нет: включите точку доступа или Wi-Fi.");
            return;
        }
        lanQrView.setVisibility(View.VISIBLE);
        lanQrHint.setText("Отсканируйте в «Слайд Пульт»: адрес, порт и код уже внутри.");
        paint(lanQrView, "slide:" + Prefs.code(this) + ";lan=" + lan);
    }

    /** Рисует QR, только если его текст изменился. */
    private void paint(ImageView view, String text) {
        if (text.equals(view.getTag())) return;
        view.setTag(text);
        try {
            view.setImageBitmap(Qr.make(text, 512));
        } catch (Exception e) {
            view.setImageBitmap(null);
        }
    }

    private static final int REQ_PICK = 3;
    private static final String MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation";

    private void pickPresentation() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", MIME_PPTX, "image/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;
        ArrayList<Uri> picked = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) {
                picked.add(data.getClipData().getItemAt(k).getUri());
            }
        } else if (data.getData() != null) {
            picked.add(data.getData());
        }
        if (picked.isEmpty()) return;

        String kind = kindOf(picked.get(0));
        if (kind == null) {
            Toast.makeText(this, "Выберите PDF, PowerPoint (.pptx) или картинки", Toast.LENGTH_SHORT).show();
            return;
        }
        if (PresentActivity.KIND_IMAGES.equals(kind)) {
            ArrayList<Uri> images = new ArrayList<>();
            for (Uri u : picked) {
                if (PresentActivity.KIND_IMAGES.equals(kindOf(u))) images.add(u);
            }
            picked = images;
        } else {
            // Из PDF и PowerPoint показываем один файл, остальные выбранные файлы не нужны.
            picked = new ArrayList<>(picked.subList(0, 1));
        }
        if (picked.isEmpty()) {
            Toast.makeText(this, "Выберите PDF, PowerPoint (.pptx) или картинки", Toast.LENGTH_SHORT).show();
            return;
        }

        Intent show = new Intent(this, PresentActivity.class);
        show.putExtra(PresentActivity.EXTRA_KIND, kind);
        show.putParcelableArrayListExtra(PresentActivity.EXTRA_URIS, picked);
        show.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(show);
    }

    /** Тип выбранного файла: pdf, pptx, images или null. По MIME, а если он неизвестен, по имени файла. */
    private String kindOf(Uri u) {
        String type = getContentResolver().getType(u);
        if ("application/pdf".equals(type)) return PresentActivity.KIND_PDF;
        if (MIME_PPTX.equals(type)) return PresentActivity.KIND_PPTX;
        if (type != null && type.startsWith("image/")) return PresentActivity.KIND_IMAGES;
        String name = nameOf(u).toLowerCase(Locale.ROOT);
        if (name.endsWith(".pdf")) return PresentActivity.KIND_PDF;
        if (name.endsWith(".pptx")) return PresentActivity.KIND_PPTX;
        if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp")) {
            return PresentActivity.KIND_IMAGES;
        }
        return null;
    }

    /** Имя файла из провайдера документов; если его нет, последняя часть адреса. */
    private String nameOf(Uri u) {
        String name = null;
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
            // Имени нет: используем адрес ниже.
        }
        if (name != null) return name;
        String last = u.getLastPathSegment();
        return last != null ? last : "";
    }

    private void refresh() {
        codeView.setText(Relay.display(Prefs.code(this)));
        updateQr();

        boolean acc = SlideAccessibilityService.instance != null;
        accView.setText(acc
                ? "Служба включена, слайды листаются."
                : "Служба выключена. Включите «Слайд» в настройках специальных возможностей.");
        Ui.pill(accView, acc ? Ui.GREEN : Ui.RED);

        boolean running = BoardService.running;
        runBtn.setText(running ? "Остановить связь" : "Запустить связь");
        runBtn.setTextColor(running ? Ui.TEXT : Ui.BG);
        runBtn.setBackground(Ui.pressable(this, running ? Ui.SURFACE_2 : Ui.YELLOW, 16));

        String status;
        int color;
        long seen = BoardService.remoteSeenAt;
        if (!running) {
            status = "Связь не запущена";
            color = Ui.MUTED;
        } else if (!BoardService.relayOk) {
            status = "Нет связи с сервисом. Проверьте интернет.";
            color = Ui.RED;
        } else if (seen == 0 || System.currentTimeMillis() - seen > 40000) {
            status = "Связь есть, пульт не подключён";
            color = Ui.AMBER;
        } else {
            status = "● Пульт подключён";
            color = Ui.GREEN;
        }
        statusView.setText(status);
        Ui.pill(statusView, color);

        if (!running) {
            lanView.setText("Сервер выключен. Нажмите «Запустить связь».");
        } else if (BoardService.localOk) {
            lanView.setText("Адрес для пульта: " + LocalServer.addresses());
        } else {
            lanView.setText("Локальный сервер не запустился. " + BoardService.lastEvent);
        }

        counterView.setText("Номер слайда по счётчику: " + (Prefs.index(this) + 1)
                + (BoardService.lastEvent.isEmpty() ? "" : ". " + BoardService.lastEvent));

        modeBtn.setText("swipe".equals(Prefs.mode(this))
                ? "Жест: свайп справа налево"
                : "Жест: нажатие у правого края");
    }

    private void startBoardService() {
        Intent i = new Intent(this, BoardService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void stopBoardService() {
        stopService(new Intent(this, BoardService.class));
    }
}
