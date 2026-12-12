package com.sanmeetsharma.rentals;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BG = 0xfff6f7f2;
    static final int CARD = 0xffffffff;
    static final int INK = 0xff172d25;
    static final int MUTED = 0xff4c6357;
    static final int LINE = 0xffe0e7df;
    static final int GREEN = 0xff173e2e;
    static final int SOFT = 0xffe5f0e7;
    static final int GOLD = 0xfff5d779;
    static final int ALERT = 0xff9b3b23;

    final Activity activity;

    Ui(Activity activity) { this.activity = activity; }

    int dp(float size) { return Math.round(size * activity.getResources().getDisplayMetrics().density); }

    void inset(View view) {
        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = activity.getWindow().getInsetsController();
            if (controller != null) {
                int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(flags, flags);
            }
            view.setOnApplyWindowInsetsListener((target, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                target.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
    }

    LinearLayout vertical() {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout horizontal() {
        LinearLayout view = new LinearLayout(activity);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    TextView text(String value, float size, int color, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(2), 1f);
        return view;
    }

    GradientDrawable shape(int color, float radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    void fill(View view, int color, float radius, int stroke) { view.setBackground(shape(color, radius, stroke)); }

    void click(View view, int color, float radius, int stroke, Runnable action) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22173e2e), shape(color, radius, stroke),
                shape(Color.WHITE, radius, Color.TRANSPARENT)));
        view.setOnClickListener(ignored -> action.run());
        view.setFocusable(true);
    }

    TextView button(String label, boolean primary, Runnable action) {
        TextView button = text(label, 14, primary ? Color.WHITE : GREEN, true);
        button.setPadding(dp(16), dp(11), dp(16), dp(11));
        button.setMinHeight(dp(46));
        button.setGravity(Gravity.CENTER);
        click(button, primary ? GREEN : SOFT, 13, Color.TRANSPARENT, action);
        return button;
    }

    void gap(LinearLayout parent, int height) {
        parent.addView(new View(activity), new LinearLayout.LayoutParams(1, dp(height)));
    }

    void weight(LinearLayout line, View child) {
        line.addView(child, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
    }
}
