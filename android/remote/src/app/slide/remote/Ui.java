package app.slide.remote;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Общие цвета и элементы тёмного оформления. */
final class Ui {
    static final int BG = 0xFF0F172A;
    static final int SURFACE = 0xFF1E293B;
    static final int SURFACE_2 = 0xFF293548;
    static final int TEXT = 0xFFF1F5F9;
    static final int MUTED = 0xFF94A3B8;
    static final int YELLOW = 0xFFFACC15;
    static final int BLUE = 0xFF38BDF8;
    static final int GREEN = 0xFF4ADE80;
    static final int RED = 0xFFF87171;
    static final int AMBER = 0xFFFBBF24;

    private Ui() {
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable shape(Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** Скруглённый фон с эффектом нажатия. */
    static Drawable pressable(Context c, int color, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape(c, color, radiusDp), null);
    }

    /** Цветная плашка статуса: текст нужного цвета на полупрозрачном фоне. */
    static void pill(TextView t, int color) {
        Context c = t.getContext();
        t.setTextColor(color);
        t.setBackground(shape(c, (color & 0x00FFFFFF) | 0x26000000, 20));
        int h = dp(c, 6);
        int w = dp(c, 14);
        t.setPadding(w, h, w, h);
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = column(c);
        l.setBackground(shape(c, SURFACE, 22));
        int p = dp(c, 18);
        l.setPadding(p, p, p, p);
        l.setLayoutParams(matchWrap(c, 0, 14));
        return l;
    }

    static LinearLayout.LayoutParams matchWrap(Context c, int topDp, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topDp);
        lp.bottomMargin = dp(c, bottomDp);
        return lp;
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(c, 4), 0, dp(c, 4));
        return t;
    }

    static Button primary(Context c, String label, View.OnClickListener l) {
        return button(c, label, YELLOW, BG, l);
    }

    static Button secondary(Context c, String label, View.OnClickListener l) {
        return button(c, label, SURFACE_2, TEXT, l);
    }

    static Button button(Context c, String label, int bg, int fg, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        b.setBackground(pressable(c, bg, 16));
        b.setMinHeight(dp(c, 52));
        b.setOnClickListener(l);
        b.setLayoutParams(matchWrap(c, 10, 0));
        return b;
    }

    static EditText field(Context c, String hint) {
        EditText e = new EditText(c);
        e.setSingleLine(true);
        e.setHint(hint);
        e.setHintTextColor(MUTED);
        e.setTextColor(TEXT);
        e.setBackground(shape(c, SURFACE_2, 14));
        int p = dp(c, 14);
        e.setPadding(p, p, p, p);
        e.setLayoutParams(matchWrap(c, 10, 0));
        return e;
    }

    /** Большая кнопка-стрелка, растягивается по высоте. */
    static Button arrow(Context c, String label, int bg, View.OnTouchListener touch) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(72);
        b.setTextColor(BG);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        b.setBackground(pressable(c, bg, 28));
        b.setOnTouchListener(touch);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        int m = dp(c, 6);
        lp.setMargins(m, m, m, m);
        b.setLayoutParams(lp);
        return b;
    }

    /** Нажатие сразу по касанию, с подсветкой пока палец на кнопке. */
    static View.OnTouchListener press(Runnable action) {
        return (v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    action.run();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    break;
                default:
                    break;
            }
            return true;
        };
    }
}
