package app.slide.board;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Показ презентации на весь экран: PDF или картинки.
 * Листается с пульта (через BoardService) или касанием: левый край назад, правый вперёд.
 * Номер страницы хранится в Prefs.index, поэтому пульт и доска всегда показывают одно и то же.
 */
public final class PresentActivity extends Activity {
    static final String EXTRA_URIS = "uris";
    static final String EXTRA_PDF = "pdf";

    /** Открытый сейчас показ. Служба использует его, чтобы листать страницы с пульта. */
    static volatile PresentActivity active;

    private ImageView page;
    private TextView counter;
    private boolean isPdf;
    private ArrayList<Uri> uris;
    private int pageCount;
    private int screenW;
    private int screenH;
    private PdfRenderer renderer;
    private ParcelFileDescriptor pdfFd;
    /** Все отрисовки идут в одном потоке: PdfRenderer не потокобезопасен. */
    private ExecutorService renderPool;
    private int showSeq;
    private Bitmap shown;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;

        isPdf = getIntent().getBooleanExtra(EXTRA_PDF, false);
        uris = getIntent().getParcelableArrayListExtra(EXTRA_URIS);
        if (uris == null || uris.isEmpty() || !openDocument()) {
            Toast.makeText(this, "Не удалось открыть файл", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        page = new ImageView(this);
        page.setScaleType(ImageView.ScaleType.FIT_CENTER);
        page.setBackgroundColor(Color.BLACK);
        page.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                float x = e.getX();
                if (x < v.getWidth() / 3f) manual(-1);
                else if (x > v.getWidth() * 2 / 3f) manual(1);
            }
            return true;
        });
        root.addView(page, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        counter = new TextView(this);
        counter.setTextColor(Color.WHITE);
        counter.setTextSize(16);
        counter.setBackgroundColor(0x99000000);
        int padH = Ui.dp(this, 14);
        int padV = Ui.dp(this, 6);
        counter.setPadding(padH, padV, padH, padV);
        root.addView(counter, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END));

        setContentView(root);

        renderPool = Executors.newSingleThreadExecutor();
        active = this;
        Prefs.setIndex(this, 0);
        showPage(0);
        BoardService.notifyLocalChange();
    }

    /** Открывает файл и узнаёт число страниц. Возвращает false, если открыть не удалось. */
    private boolean openDocument() {
        try {
            if (isPdf) {
                pdfFd = getContentResolver().openFileDescriptor(uris.get(0), "r");
                if (pdfFd == null) return false;
                renderer = new PdfRenderer(pdfFd);
                pageCount = renderer.getPageCount();
            } else {
                pageCount = uris.size();
            }
        } catch (Exception e) {
            return false;
        }
        return pageCount > 0;
    }

    /** Листание касанием у доски. */
    private void manual(int delta) {
        int idx = clamp(Prefs.index(this) + delta);
        Prefs.setIndex(this, idx);
        showPage(idx);
        BoardService.notifyLocalChange();
    }

    /** Листание с пульта. Вызывается из службы, не из интерфейса. Возвращает новый номер страницы. */
    int stepFromRemote(boolean next) {
        int idx = clamp(Prefs.index(this) + (next ? 1 : -1));
        Prefs.setIndex(this, idx);
        runOnUiThread(() -> showPage(idx));
        return idx;
    }

    private int clamp(int i) {
        return Math.max(0, Math.min(pageCount - 1, i));
    }

    /** Показывает страницу. Отрисовка идёт в фоне; показывается только последний запрошенный номер. */
    private void showPage(int index) {
        counter.setText((index + 1) + " / " + pageCount);
        final int seq = ++showSeq;
        renderPool.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = render(index);
            } catch (Throwable ignored) {
                // Страницу не удалось открыть: покажем пустой экран.
            }
            final Bitmap result = bmp;
            runOnUiThread(() -> {
                if (isFinishing() || seq != showSeq) {
                    if (result != null) result.recycle();
                    return;
                }
                page.setImageBitmap(result);
                if (shown != null && shown != result) shown.recycle();
                shown = result;
            });
        });
    }

    /** Рисует страницу на фоне; вызывается только из renderPool. */
    private Bitmap render(int index) throws Exception {
        if (isPdf) {
            PdfRenderer.Page p = renderer.openPage(index);
            try {
                float scale = Math.min(screenW / (float) p.getWidth(), screenH / (float) p.getHeight());
                int w = Math.max(1, Math.round(p.getWidth() * scale));
                int h = Math.max(1, Math.round(p.getHeight() * scale));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return bmp;
            } finally {
                p.close();
            }
        }
        Uri uri = uris.get(index);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int max = Math.max(bounds.outWidth, bounds.outHeight);
        int limit = Math.max(screenW, screenH) * 2;
        int sample = 1;
        while (max / sample > limit) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, opts);
        }
    }

    @Override
    protected void onDestroy() {
        if (active == this) active = null;
        BoardService.notifyLocalChange();
        if (renderPool != null) {
            // Закрываем PDF в том же потоке, после всех незавершённых отрисовок.
            renderPool.execute(() -> {
                try {
                    if (renderer != null) renderer.close();
                } catch (Exception ignored) {
                }
                try {
                    if (pdfFd != null) pdfFd.close();
                } catch (Exception ignored) {
                }
            });
            renderPool.shutdown();
        }
        if (shown != null) {
            shown.recycle();
            shown = null;
        }
        super.onDestroy();
    }
}
