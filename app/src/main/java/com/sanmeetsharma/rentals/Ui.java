package com.sanmeetsharma.rentals;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.transition.TransitionSet;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BG = 0xfff5f8f7;
    static final int CARD = 0xffffffff;
    static final int INK = 0xff132f2c;
    static final int MUTED = 0xff526964;
    static final int LINE = 0xffdce7e3;
    static final int GREEN = 0xff0b5b4c;
    static final int SOFT = 0xffdef2e9;
    static final int FOREST = 0xff103d37;
    static final int GOLD = 0xfff5d779;
    static final int ALERT = 0xff9b3b23;
    static final int RED = 0xffa92e3d;
    static final int BLUE = 0xff214e87;
    static final int BLUE_SOFT = 0xffe2edff;
    static final int GREEN_PATTERN_BG = 0xfff2f7f3;
    static final int GREEN_PATTERN_LINE = 0x15173e2e;
    static final int GREEN_CARD_LINE = 0xffcfe0d3;
    static final int BLUE_PATTERN_BG = 0xfff2f6fc;
    static final int BLUE_PATTERN_LINE = 0x1525446b;
    static final int BLUE_CARD_LINE = 0xffceddf0;

    final Activity activity;

    Ui(Activity activity) { this.activity = activity; }

    int dp(float size) { return Math.round(size * activity.getResources().getDisplayMetrics().density); }

    boolean compact() {
        var config = activity.getResources().getConfiguration();
        return config.screenWidthDp / config.fontScale < 330;
    }

    void inset(View view) {
        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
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
        view.setTypeface(Typeface.create(Typeface.SANS_SERIF, bold ? (size >= 19 ? 700 : 600) : 400, false));
        if (size >= 19) view.setLetterSpacing(-0.025f);
        if (Build.VERSION.SDK_INT >= 29) {
            view.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        }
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

    void backdrop(View view, int light, int dark) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{light, dark});
        drawable.setCornerRadius(dp(20));
        view.setBackground(drawable);
    }

    Drawable pattern(int baseColor, int lineColor) {
        int step = Math.max(16, dp(22));
        Bitmap tile = Bitmap.createBitmap(step, step, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(tile);
        canvas.drawColor(baseColor);
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setColor(lineColor);
        stroke.setStrokeWidth(Math.max(1f, dp(0.8f)));
        canvas.drawLine(0, step, step, 0, stroke);
        canvas.drawLine(-step, step, step, -step, stroke);
        canvas.drawLine(0, step * 2f, step * 2f, 0, stroke);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(lineColor);
        canvas.drawCircle(step / 2f, step / 2f, Math.max(1.2f, dp(1)), dot);
        Paint fill = new Paint();
        fill.setShader(new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        return new Drawable() {
            @Override public void draw(Canvas target) { target.drawRect(getBounds(), fill); }
            @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); }
            @Override public void setColorFilter(ColorFilter filter) { fill.setColorFilter(filter); }
            @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }

    void click(View view, int color, float radius, int stroke, Runnable action) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22173e2e), shape(color, radius, stroke),
                shape(Color.WHITE, radius, Color.TRANSPARENT)));
        view.setOnClickListener(ignored -> action.run());
        view.setFocusable(true);
    }

    TextView button(String label, boolean primary, Runnable action) {
        int icon = switch (label) {
            case "Add floor" -> R.drawable.ic_floor_add;
            case "Add tenant" -> R.drawable.ic_person_add;
            default -> label.startsWith("Add ") || label.equals("Add") ? R.drawable.ic_add
                    : label.startsWith("Edit ") || label.equals("Edit") ? R.drawable.ic_edit : 0;
        };
        return button(label, icon, primary ? Color.WHITE : GREEN, primary ? GREEN : SOFT, action);
    }

    TextView button(String label, int icon, int foreground, int background, Runnable action) {
        TextView button = text(label, 14, foreground, true);
        button.setPadding(dp(13), dp(11), dp(13), dp(11));
        button.setMinHeight(dp(48));
        button.setGravity(Gravity.CENTER);
        if (icon != 0) {
            button.setCompoundDrawablesRelative(tintedIcon(icon, foreground, 18), null, null, null);
            button.setCompoundDrawablePadding(dp(7));
        }
        click(button, background, 13, Color.TRANSPARENT, action);
        return button;
    }

    TextView inlineButton(String label, int foreground, int background, Runnable action) {
        TextView button = text(label, 13, foreground, true);
        button.setPadding(dp(5), dp(8), dp(5), dp(8));
        button.setMinHeight(dp(48));
        button.setGravity(Gravity.CENTER);
        click(button, background, 11, Color.TRANSPARENT, action);
        return button;
    }

    ImageView icon(int resource, int color, int size) {
        ImageView view = new ImageView(activity);
        view.setImageDrawable(tintedIcon(resource, color, size));
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    ImageView iconBadge(int resource, int foreground, int background) {
        ImageView badge = icon(resource, foreground, 22);
        badge.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        fill(badge, background, 13, Color.TRANSPARENT);
        return badge;
    }

    private Drawable tintedIcon(int resource, int color, int size) {
        Drawable icon = activity.getDrawable(resource).mutate();
        icon.setTint(color);
        icon.setBounds(0, 0, dp(size), dp(size));
        return icon;
    }

    void gap(LinearLayout parent, int height) {
        parent.addView(new View(activity), new LinearLayout.LayoutParams(1, dp(height)));
    }

    void weight(LinearLayout line, View child) {
        line.addView(child, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
    }

    void equalTile(LinearLayout row, View tile, int spacing) {
        // Keep every child match-parent so a fixed-height spacer cannot collapse the row.
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
        if (row.getChildCount() > 0) params.setMarginStart(dp(spacing));
        row.addView(tile, params);
    }

    void divider(LinearLayout column, int color) {
        View divider = new View(activity);
        divider.setBackgroundColor(color);
        column.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.7f))));
    }

    void space(LinearLayout row, int size) {
        row.addView(new View(activity), new LinearLayout.LayoutParams(dp(size), 1));
    }

    ImageView forward(int color) {
        ImageView indicator = icon(R.drawable.ic_chevron, color, 20);
        indicator.setRotation(-90);
        indicator.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        return indicator;
    }

    void toggleDetails(LinearLayout container, View details, View arrow, boolean expanded) {
        if (ValueAnimator.areAnimatorsEnabled() && container.isLaidOut()) {
            AutoTransition change = new AutoTransition();
            change.setOrdering(TransitionSet.ORDERING_TOGETHER);
            change.setDuration(190);
            change.setInterpolator(new DecelerateInterpolator());
            TransitionManager.beginDelayedTransition(container, change);
            arrow.animate().rotation(expanded ? 180 : 0).setDuration(190).start();
        } else {
            arrow.setRotation(expanded ? 180 : 0);
        }
        details.setVisibility(expanded ? View.VISIBLE : View.GONE);
    }

    void selectIcon(View icon) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        icon.setScaleX(.84f);
        icon.setScaleY(.84f);
        icon.animate().scaleX(1).scaleY(1).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
    }

    void enter(View page) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        page.setAlpha(0f);
        page.setTranslationY(dp(9));
        page.animate().alpha(1f).translationY(0f).setDuration(200)
                .setInterpolator(new DecelerateInterpolator()).start();
    }
}
