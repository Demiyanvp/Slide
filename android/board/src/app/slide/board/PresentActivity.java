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
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Показ презентации на весь экран: PDF, картинки или PowerPoint (.pptx).
 * Листается с пульта (через BoardService) или касанием: левый край назад, правый вперёд.
 * Номер страницы хранится в Prefs.index, поэтому пульт и доска всегда показывают одно и то же.
 * PPTX показывает встроенная библиотека pptx-preview в WebView (файлы в assets/pptx).
 */
public final class PresentActivity extends Activity {
    static final String EXTRA_URIS = "uris";
    static final String EXTRA_KIND = "kind";
    static final String KIND_PDF = "pdf";
    static final String KIND_IMAGES = "images";
    static final String KIND_PPTX = "pptx";

    /** Адрес, по которому страница просмотра запрашивает файл PPTX. Android отдаёт файл сам, из сети ничего не берётся. */
    private static final String DOC_HOST = "slide.local";
    private static final String DOC_URL = "https://" + DOC_HOST + "/doc.pptx";

    /** Открытый сейчас показ. Служба использует его, чтобы листать страницы с пульта. */
    static volatile PresentActivity active;

    private ImageView page;
    private WebView pptxView;
    private TextView counter;
    private String kind;
    private ArrayList<Uri> uris;
    private int pageCount;
    private boolean pptxReady;
    private boolean pptxOpened;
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

        kind = getIntent().getStringExtra(EXTRA_KIND);
        if (kind == null) kind = KIND_IMAGES;
        uris = getIntent().getParcelableArrayListExtra(EXTRA_URIS);
        if (uris == null || uris.isEmpty() || !openDocument()) {
            Toast.makeText(this, "Не удалось открыть файл", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        if (isPptx()) {
            pptxView = buildPptxView();
            root.addView(pptxView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        } else {
            page = new ImageView(this);
            page.setScaleType(ImageView.ScaleType.FIT_CENTER);
            page.setBackgroundColor(Color.BLACK);
            page.setOnTouchListener((v, e) -> {
                edgeTap(v, e);
                return true;
            });
            root.addView(page, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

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
        if (isPptx()) {
            counter.setText("Открываю…");
            pptxView.loadUrl("file:///android_asset/pptx/index.html");
        } else {
            showPage(0);
        }
        BoardService.notifyLocalChange();
    }

    private boolean isPptx() {
        return KIND_PPTX.equals(kind);
    }

    /** Открывает файл и узнаёт число страниц. Возвращает false, если открыть не удалось. */
    private boolean openDocument() {
        if (isPptx()) {
            // Число слайдов станет известно после открытия в просмотре (см. onPptxReady).
            return true;
        }
        try {
            if (KIND_PDF.equals(kind)) {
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

    /** Листание касанием у доски: левая треть назад, правая треть вперёд. */
    private void edgeTap(View v, MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return;
        float x = e.getX();
        if (x < v.getWidth() / 3f) manual(-1);
        else if (x > v.getWidth() * 2 / 3f) manual(1);
    }

    /** Листание касанием у доски. */
    private void manual(int delta) {
        if (isPptx() && !pptxReady) return;
        int idx = clamp(Prefs.index(this) + delta);
        Prefs.setIndex(this, idx);
        showPage(idx);
        BoardService.notifyLocalChange();
    }

    /** Листание с пульта. Вызывается из службы, не из интерфейса. Возвращает новый номер страницы. */
    int stepFromRemote(boolean next) {
        if (isPptx() && !pptxReady) return Prefs.index(this);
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
        if (isPptx()) {
            showPptxPage(index);
            return;
        }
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

    /** Слайд PPTX: просмотр сам рисует один слайд, здесь только переключаем номер. Вызывается в UI-потоке. */
    private void showPptxPage(int index) {
        if (!pptxReady || pptxView == null) return;
        counter.setText((index + 1) + " / " + pageCount);
        pptxView.evaluateJavascript("slideGo(" + index + ")", null);
    }

    /** Рисует страницу на фоне; вызывается только из renderPool. */
    private Bitmap render(int index) throws Exception {
        if (KIND_PDF.equals(kind)) {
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

    /** Веб-просмотр для PPTX. Файл отдаётся по адресу DOC_URL из выбранного пользователем документа. */
    private WebView buildPptxView() {
        WebView w = new WebView(this);
        w.setBackgroundColor(Color.BLACK);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        w.addJavascriptInterface(new PptxBridge(this), "SlideBridge");
        w.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (pptxOpened) return;
                pptxOpened = true;
                view.evaluateJavascript(
                        "typeof slideOpen === 'function' ? slideOpen('" + DOC_URL + "') : "
                                + "SlideBridge.error('не загрузился модуль просмотра')",
                        null);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (u == null || !DOC_HOST.equals(u.getHost())) return null;
                Map<String, String> headers = new HashMap<>();
                headers.put("Access-Control-Allow-Origin", "*");
                try {
                    InputStream in = getContentResolver().openInputStream(uris.get(0));
                    if (in != null) {
                        return new WebResourceResponse("application/octet-stream", null, 200, "OK", headers, in);
                    }
                } catch (Exception ignored) {
                    // Файл не открылся: ответим ошибкой ниже.
                }
                return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers,
                        new ByteArrayInputStream(new byte[0]));
            }
        });
        w.setOnTouchListener((v, e) -> {
            edgeTap(v, e);
            return true;
        });
        return w;
    }

    /** Мост для страницы просмотра: сообщает число слайдов или ошибку. Вызывается из фонового потока WebView. */
    public static final class PptxBridge {
        private final PresentActivity host;

        PptxBridge(PresentActivity host) {
            this.host = host;
        }

        @JavascriptInterface
        public void ready(final int count) {
            host.runOnUiThread(() -> host.onPptxReady(count));
        }

        @JavascriptInterface
        public void error(final String message) {
            host.runOnUiThread(() -> host.onPptxError(message));
        }
    }

    /** Презентация открыта: число слайдов известно, показываем сохранённый номер. Вызывается в UI-потоке. */
    void onPptxReady(int count) {
        if (isFinishing() || pptxReady) return;
        pageCount = count;
        pptxReady = true;
        showPage(clamp(Prefs.index(this)));
    }

    /** Ошибка открытия. Если презентация уже показана, ошибку игнорируем (мелкие предупреждения библиотеки). */
    void onPptxError(String message) {
        if (isFinishing() || pptxReady) return;
        Toast.makeText(this, "Не удалось открыть презентацию: " + message, Toast.LENGTH_LONG).show();
        finish();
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
        if (pptxView != null) {
            pptxView.stopLoading();
            pptxView.destroy();
            pptxView = null;
        }
        super.onDestroy();
    }
}
