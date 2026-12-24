package app.slide.remote;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Сканер QR-кода с доски. Камера работает только пока экран открыт.
 * Результат возвращается в MainActivity через setResult (extra EXTRA_TEXT).
 */
public final class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    static final String EXTRA_TEXT = "text";
    private static final int REQ_CAMERA = 7;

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

        hint = new TextView(this);
        hint.setText("Наведите камеру на QR-код на доске");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(16);
        hint.setGravity(Gravity.CENTER);
        hint.setBackgroundColor(0xB30F172A);
        int pad = Ui.dp(this, 14);
        hint.setPadding(pad, pad, pad, pad);
        root.addView(hint, new FrameLayout.LayoutParams(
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
            hint.setText("Нет доступа к камере. Разрешите её в настройках приложения или введите код вручную.");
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
            hint.setText("Камера недоступна. Введите код вручную.");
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
        workerHandler.post(() -> decode(data, w, h));
    }

    private void decode(byte[] data, int w, int h) {
        try {
            LuminanceSource source = new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
            Result result = reader.decode(new BinaryBitmap(new HybridBinarizer(source)), hints);
            String text = result.getText();
            if (done.compareAndSet(false, true)) {
                runOnUiThread(() -> finishWith(text));
            }
        } catch (Exception notFound) {
            // В кадре пока нет QR-кода — это нормально, пробуем следующий кадр.
        } finally {
            busy.set(false);
        }
    }

    private void finishWith(String text) {
        Intent data = new Intent();
        data.putExtra(EXTRA_TEXT, text);
        setResult(RESULT_OK, data);
        finish();
    }
}
