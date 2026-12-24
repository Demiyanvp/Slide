package app.slide.remote;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.InputStream;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Сканер QR-кода с доски: камера с пунктирной рамкой или фото из галереи.
 * Результат возвращается в MainActivity через setResult (extra EXTRA_TEXT).
 */
public final class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    static final String EXTRA_TEXT = "text";
    private static final int REQ_CAMERA = 7;
    private static final int REQ_PICK = 8;
    private static final int MAX_PHOTO_SIDE = 1600;

    private SurfaceView surface;
    private TextView hint;
    private Camera camera;
    private int previewW;
    private int previewH;
    private boolean surfaceReady;
    private HandlerThread worker;
    private Handler workerHandler;
    private final QRCodeReader reader = new QRCodeReader();
    private final Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicBoolean done = new AtomicBoolean(false);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

        worker = new HandlerThread("slide-qr");
        worker.start();
        workerHandler = new Handler(worker.getLooper());

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Пунктирная рамка: сюда нужно навести QR-код.
        int side = (int) (getResources().getDisplayMetrics().widthPixels * 0.7f);
        GradientDrawable dashed = new GradientDrawable();
        dashed.setShape(GradientDrawable.RECTANGLE);
        dashed.setCornerRadius(Ui.dp(this, 18));
        dashed.setColor(Color.TRANSPARENT);
        dashed.setStroke(Ui.dp(this, 3), Color.WHITE, Ui.dp(this, 14), Ui.dp(this, 10));
        View frame = new View(this);
        frame.setBackground(dashed);
        root.addView(frame, new FrameLayout.LayoutParams(side, side, Gravity.CENTER));

        // Нижняя панель: подсказка и выбор фото.
        LinearLayout bottom = Ui.column(this);
        bottom.setBackgroundColor(0xB30F172A);
        int pad = Ui.dp(this, 14);
        bottom.setPadding(pad, pad, pad, pad);
        hint = new TextView(this);
        hint.setText("Наведите камеру на QR-код на доске");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(16);
        hint.setGravity(Gravity.CENTER);
        bottom.addView(hint);
        bottom.addView(Ui.secondary(this, "Выбрать фото из галереи", v -> pickPhoto()));
        root.addView(bottom, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_CAMERA) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            hint.setText("Нет доступа к камере. Выберите фото из галереи или введите код вручную.");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        startCamera();
    }

    @Override
    protected void onPause() {
        releaseCamera();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        done.set(true);
        releaseCamera();
        worker.quitSafely();
        super.onDestroy();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        startCamera();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        // Размер превью выбран при открытии камеры, поворот экрана заблокирован в манифесте.
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releaseCamera();
    }

    private void startCamera() {
        if (camera != null || !surfaceReady || done.get()) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            camera = Camera.open(findBackCamera());
            Camera.Parameters p = camera.getParameters();
            Camera.Size size = pickPreviewSize(p.getSupportedPreviewSizes());
            if (size != null) p.setPreviewSize(size.width, size.height);
            List<String> focus = p.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(p);
            Camera.Size actual = camera.getParameters().getPreviewSize();
            previewW = actual.width;
            previewH = actual.height;
            camera.setDisplayOrientation(90);
            camera.setPreviewDisplay(surface.getHolder());
            camera.setPreviewCallback(this);
            camera.startPreview();
        } catch (Exception e) {
            releaseCamera();
            hint.setText("Камера недоступна. Выберите фото из галереи или введите код вручную.");
        }
    }

    private void releaseCamera() {
        Camera c = camera;
        camera = null;
        if (c == null) return;
        try {
            c.setPreviewCallback(null);
            c.stopPreview();
        } catch (Exception ignored) {
            // Камера уже остановлена.
        }
        c.release();
    }

    /** Берёт размер около 640x480: меньше — быстрее распознавание, больше — точнее. */
    private static Camera.Size pickPreviewSize(List<Camera.Size> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        Camera.Size best = null;
        long target = 640L * 480L;
        for (Camera.Size s : sizes) {
            if (s.width < 480 || s.width > 1280) continue;
            if (best == null || Math.abs((long) s.width * s.height - target) < Math.abs((long) best.width * best.height - target)) {
                best = s;
            }
        }
        return best != null ? best : sizes.get(0);
    }

    private static int findBackCamera() {
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i;
        }
        return 0;
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera cam) {
        // Если предыдущий кадр ещё распознаётся, этот пропускаем.
        if (data == null || done.get() || !busy.compareAndSet(false, true)) return;
        final int w = previewW;
        final int h = previewH;
        workerHandler.post(() -> decodeFrame(data, w, h));
    }

    private void decodeFrame(byte[] data, int w, int h) {
        try {
            LuminanceSource source = new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
            Result result = reader.decode(new BinaryBitmap(new HybridBinarizer(source)), hints);
            finishFromScan(result.getText());
        } catch (Exception notFound) {
            // В кадре пока нет QR-кода — это нормально, пробуем следующий кадр.
        } finally {
            busy.set(false);
        }
    }

    // ---------- Фото из галереи ----------

    private void pickPhoto() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        hint.setText("Ищу QR-код на фото…");
        final Uri uri = data.getData();
        workerHandler.post(() -> decodePhoto(uri));
    }

    private void decodePhoto(Uri uri) {
        String text = null;
        try {
            Bitmap bitmap = loadPhoto(uri);
            if (bitmap != null) {
                text = decodeBitmap(bitmap);
                bitmap.recycle();
            }
        } catch (Exception ignored) {
            // Файл не открылся или повреждён — покажем подсказку ниже.
        }
        final String found = text;
        runOnUiThread(() -> {
            if (found != null) {
                finishFromScan(found);
            } else if (!done.get()) {
                hint.setText("На фото QR-код не найден. Попробуйте другое фото или наведите камеру.");
            }
        });
    }

    /** Загружает фото, уменьшая его, чтобы не занимать много памяти. */
    private Bitmap loadPhoto(Uri uri) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int max = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = 1;
        while (max / sample > MAX_PHOTO_SIDE) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, opts);
        }
    }

    /** Ищет QR-код на картинке. Возвращает текст или null. */
    private String decodeBitmap(Bitmap bitmap) {
        try {
            int w = bitmap.getWidth();
            int h = bitmap.getHeight();
            int[] pixels = new int[w * h];
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
            LuminanceSource source = new RGBLuminanceSource(w, h, pixels);
            return reader.decode(new BinaryBitmap(new HybridBinarizer(source)), hints).getText();
        } catch (Exception notFound) {
            return null;
        }
    }

    // ---------- Завершение ----------

    /** Вызывается из камеры или из фото; первый найденный код побеждает. */
    private void finishFromScan(String text) {
        if (done.compareAndSet(false, true)) {
            runOnUiThread(() -> {
                Intent data = new Intent();
                data.putExtra(EXTRA_TEXT, text);
                setResult(RESULT_OK, data);
                finish();
            });
        }
    }
}
