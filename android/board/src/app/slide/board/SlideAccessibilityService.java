package app.slide.board;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;

/**
 * Листает слайды в открытом на доске приложении жестом на экране.
 * Android не даёт приложению посылать клавиши другим приложениям, поэтому
 * используется служба специальных возможностей: она отправляет свайп или
 * нажатие в активное окно (презентация, PDF, PowerPoint, Google Slides и т.п.).
 */
public final class SlideAccessibilityService extends AccessibilityService {
    static volatile SlideAccessibilityService instance;

    /** Листает слайд. Возвращает false, если служба не включена. */
    static boolean flip(boolean next, String mode) {
        SlideAccessibilityService s = instance;
        return s != null && s.dispatchFlip(next, mode);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // События окон не нужны: только отправляем жесты.
    }

    @Override
    public void onInterrupt() {
        // Нечего прерывать.
    }

    private boolean dispatchFlip(boolean next, String mode) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float w = dm.widthPixels;
        float h = dm.heightPixels;
        float y = h * 0.5f;

        Path path = new Path();
        long duration;
        if ("tap".equals(mode)) {
            float x = next ? w * 0.92f : w * 0.08f;
            path.moveTo(x, y);
            path.lineTo(x + 1f, y);
            duration = 60L;
        } else {
            float from = next ? w * 0.8f : w * 0.2f;
            float to = next ? w * 0.2f : w * 0.8f;
            path.moveTo(from, y);
            path.lineTo(to, y);
            duration = 220L;
        }

        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0L, duration);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        return dispatchGesture(gesture, null, null);
    }
}
