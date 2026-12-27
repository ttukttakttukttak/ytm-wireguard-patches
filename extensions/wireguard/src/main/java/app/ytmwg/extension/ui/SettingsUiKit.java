package app.ytmwg.extension.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.lang.reflect.Method;

/**
 * Adaptive light/dark palette and pure-Android-Framework UI builders for {@link WireGuardSettingsActivity}.
 */
final class SettingsUiKit {
    final boolean isDark;

    final int colorBg;
    final int colorCard;
    final int colorInput;
    final int colorBorder;
    final int colorText;
    final int colorSubtext;
    final int colorHint;
    final int colorSecondaryBtnBg;
    final int colorPrimaryAction;
    final int colorAccent;
    final int colorOk;
    final int colorOkBadgeText;
    final int colorWarn;
    final int colorWarnBg;
    final int colorWarnBtnBg;
    final int colorWarnBtnText;
    final int colorErr;

    private final int switchTrackOn;
    private final int switchTrackOff;
    private final int switchThumbOn;
    private final int switchThumbOff;
    private final int switchThumbStroke;
    private final int switchThumbShadow;

    private static final int SWITCH_TRACK_WIDTH_DP = 35;
    private static final int SWITCH_TRACK_HEIGHT_DP = 14;
    private static final int SWITCH_THUMB_CONTAINER_DP = 24;

    private final Context context;

    /**
     * Invokes a zero-arg static method reflectively, falling back to {@code getDeclaredMethod}
     * so package-private or protected Morphe theme helpers are also accessible.
     */
    private static Object invokeStaticNoArg(String className, String methodName) {
        try {
            Class<?> cls = Class.forName(className);
            Method method;
            try {
                method = cls.getMethod(methodName);
            } catch (NoSuchMethodException e) {
                method = cls.getDeclaredMethod(methodName);
                method.setAccessible(true);
            }
            return method.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Reads Morphe's Light Theme inversion state ({@code ThemeColorPatch.isInverted()}).
     * Returns {@code true} when Morphe Light Theme is active, {@code false} for Dark/AMOLED,
     * or {@code null} if the Theme patch is absent.
     */
    static Boolean isMorpheThemeInverted() {
        Object result = invokeStaticNoArg("app.morphe.extension.shared.theme.ThemeColorPatch", "isInverted");
        return (result instanceof Boolean) ? (Boolean) result : null;
    }

    /**
     * Returns the exact inverse {@link ColorMatrixColorFilter} of Morphe's active window filter
     * ({@code ThemeFilterPatch.createCurrentPhotoMatrix()}), matching how Morphe's own
     * {@code LightThemePatch} preserves true colors inside an inverted window.
     */
    static ColorMatrixColorFilter createMorpheInverseFilter() {
        Object result = invokeStaticNoArg("app.morphe.extension.shared.theme.ThemeFilterPatch", "createCurrentPhotoMatrix");
        if (result instanceof float[]) {
            return new ColorMatrixColorFilter((float[]) result);
        }
        return null;
    }

    /**
     * Reads Morphe's configured dark theme background color (e.g. {@code #000000} for AMOLED Black
     * or a custom dark background color) from {@code ThemeUtils.getThemeDarkColor()}.
     */
    static Integer getMorpheDarkBackgroundColor() {
        Object result = invokeStaticNoArg("app.morphe.extension.shared.theme.ThemeUtils", "getThemeDarkColor");
        if (result instanceof Integer) {
            return ((Integer) result) | 0xFF000000;
        }
        return null;
    }

    /**
     * Resolves whether to render in dark mode strictly based on Morphe's in-app theme,
     * completely ignoring Android's system light/dark mode setting.
     * YouTube Music is natively dark, so dark mode is always the default unless Morphe's
     * Light Theme inversion is explicitly active.
     */
    static boolean isMorpheDarkMode(Boolean morpheInverted, ColorMatrixColorFilter inverseFilter) {
        if (morpheInverted != null) {
            return !morpheInverted;
        }
        return inverseFilter == null;
    }

    private static int colorLuma(int color) {
        return (299 * Color.red(color) + 587 * Color.green(color) + 114 * Color.blue(color)) / 1000;
    }

    private static int blendColor(int base, int overlay, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(base) * inv + Color.red(overlay) * ratio);
        int g = Math.round(Color.green(base) * inv + Color.green(overlay) * ratio);
        int b = Math.round(Color.blue(base) * inv + Color.blue(overlay) * ratio);
        return Color.rgb(r, g, b);
    }

    SettingsUiKit(Context context, boolean isDark) {
        this.context = context;
        this.isDark = isDark;

        if (isDark) {
            Integer morpheDarkBg = getMorpheDarkBackgroundColor();
            int bg = (morpheDarkBg != null && colorLuma(morpheDarkBg) < 128) ? morpheDarkBg : 0xFF000000;
            colorBg = bg;
            if (bg == 0xFF000000) {
                // Pure AMOLED Black surface with subtle elevated dark cards.
                colorCard = 0xFF121214;
                colorInput = 0xFF09090B;
                colorBorder = 0xFF242428;
                colorSecondaryBtnBg = 0xFF1C1C20;
            } else {
                colorCard = blendColor(bg, Color.WHITE, 0.06f);
                colorInput = blendColor(bg, Color.BLACK, 0.25f);
                colorBorder = blendColor(bg, Color.WHITE, 0.14f);
                colorSecondaryBtnBg = blendColor(bg, Color.WHITE, 0.11f);
            }
            colorText = 0xFFF5F5F7;
            colorSubtext = 0xFFA8A8B2;
            colorHint = 0xFF63636E;
            colorPrimaryAction = 0xFF2563EB;
            colorAccent = 0xFFFF2D55;
            colorOk = 0xFF4ADE80;
            colorOkBadgeText = Color.BLACK;
            colorWarn = 0xFFFF9F0A;
            colorWarnBg = 0xFF2B2110;
            colorWarnBtnBg = 0xFFFF9F0A;
            colorWarnBtnText = Color.BLACK;
            colorErr = 0xFFFF453A;

            // Matches Morphe AMOLED/dark settings switch (deep navy track + vivid YouTube blue thumb).
            switchTrackOn = 0xFF19364F;
            switchTrackOff = 0xFF3D3D42;
            switchThumbOn = 0xFF3EA6FF;
            switchThumbOff = 0xFFB9B9C0;
            switchThumbStroke = 0x00000000;
            switchThumbShadow = 0x45000000;
        } else {
            colorBg = 0xFFF4F5F7;
            colorCard = 0xFFFFFFFF;
            colorInput = 0xFFF8F9FA;
            colorBorder = 0xFFD8DCE3;
            colorText = 0xFF111318;
            colorSubtext = 0xFF4B5563;
            colorHint = 0xFF8B95A5;
            colorSecondaryBtnBg = 0xFFECEFF4;
            colorPrimaryAction = 0xFF2563EB;
            colorAccent = 0xFFE11D48;
            colorOk = 0xFF0F6D31;
            colorOkBadgeText = Color.WHITE;
            colorWarn = 0xFFB45309;
            colorWarnBg = 0xFFFFFBEB;
            colorWarnBtnBg = 0xFFD97706;
            colorWarnBtnText = Color.WHITE;
            colorErr = 0xFFDC2626;

            // Matches Morphe Light Theme settings switch (soft sky-blue slim track + elevated white thumb).
            switchTrackOn = 0xFFC2DDF8;
            switchTrackOff = 0xFFD5D9E0;
            switchThumbOn = 0xFFFAFAFA;
            switchThumbOff = 0xFFF5F5F5;
            switchThumbStroke = 0x1F000000;
            switchThumbShadow = 0x24000000;
        }
    }

    LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.setBackground(makeRoundedBg(colorCard, colorBorder, dp(14)));
        return card;
    }

    Switch makeSwitchRow(
            LinearLayout parent,
            String titleText,
            String descText,
            CompoundButton.OnCheckedChangeListener listener
    ) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(context);
        t.setText(titleText);
        t.setTextColor(colorText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        textCol.addView(t);

        TextView d = new TextView(context);
        d.setText(descText);
        d.setTextColor(colorSubtext);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        d.setPadding(0, dp(2), dp(12), 0);
        textCol.addView(d);

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(context);
        sw.setTextOn("");
        sw.setTextOff("");
        sw.setShowText(false);
        sw.setThumbTextPadding(0);
        sw.setSwitchMinWidth(dp(SWITCH_TRACK_WIDTH_DP));
        sw.setMinHeight(0);
        sw.setMinimumHeight(0);
        // Clear theme-inherited tints so OEM light/dark themes never wash out custom switch colors.
        sw.setTrackTintList(null);
        sw.setThumbTintList(null);
        sw.setTrackDrawable(makeSwitchTrackDrawable());
        sw.setThumbDrawable(makeSwitchThumbDrawable());
        if (listener != null) {
            sw.setOnCheckedChangeListener(listener);
        }
        row.addView(sw);
        row.setOnClickListener(v -> sw.toggle());
        parent.addView(row);
        return sw;
    }

    private StateListDrawable makeSwitchTrackDrawable() {
        int trackW = dp(SWITCH_TRACK_WIDTH_DP);
        int containerH = dp(SWITCH_THUMB_CONTAINER_DP);
        float pillH = dpF(SWITCH_TRACK_HEIGHT_DP);
        float hInset = dpF(1f);

        PillTrackDrawable onTrack = new PillTrackDrawable(trackW, containerH, pillH, hInset, switchTrackOn);
        PillTrackDrawable offTrack = new PillTrackDrawable(trackW, containerH, pillH, hInset, switchTrackOff);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_checked}, onTrack);
        sld.addState(new int[]{}, offTrack);
        return sld;
    }

    private StateListDrawable makeSwitchThumbDrawable() {
        int containerSize = dp(SWITCH_THUMB_CONTAINER_DP);
        float insetPx = dpF(2f);
        float strokePx = dpF(0.75f);
        float shadowOffsetY = dpF(1f);
        CircleThumbDrawable onThumb = new CircleThumbDrawable(
                containerSize, insetPx, switchThumbOn, switchThumbStroke, strokePx, switchThumbShadow, shadowOffsetY);
        CircleThumbDrawable offThumb = new CircleThumbDrawable(
                containerSize, insetPx, switchThumbOff, switchThumbStroke, strokePx, switchThumbShadow, shadowOffsetY);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_checked}, onThumb);
        sld.addState(new int[]{}, offThumb);
        return sld;
    }

    /**
     * Draws a slim Material-style pill track vertically centered behind the larger circular thumb.
     */
    private static final class PillTrackDrawable extends Drawable {
        private final int intrinsicWidth;
        private final int intrinsicHeight;
        private final float pillHeightPx;
        private final float horizontalInsetPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        PillTrackDrawable(int intrinsicWidth, int intrinsicHeight, float pillHeightPx, float horizontalInsetPx, int color) {
            this.intrinsicWidth = intrinsicWidth;
            this.intrinsicHeight = intrinsicHeight;
            this.pillHeightPx = pillHeightPx;
            this.horizontalInsetPx = horizontalInsetPx;
            this.paint.setStyle(Paint.Style.FILL);
            this.paint.setColor(color);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) {
                return;
            }
            float cy = bounds.exactCenterY();
            float halfH = Math.min(pillHeightPx, bounds.height()) / 2f;
            float left = bounds.left + horizontalInsetPx;
            float right = bounds.right - horizontalInsetPx;
            if (right <= left || halfH <= 0f) {
                return;
            }
            rect.set(left, cy - halfH, right, cy + halfH);
            canvas.drawRoundRect(rect, halfH, halfH, paint);
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsicWidth;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicHeight;
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            // Ignore external color filters so the track keeps its exact theme color.
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Draws a geometrically perfect elevated Material-style circle centered inside whatever bounds
     * {@link Switch} assigns, with a subtle drop shadow and hairline rim.
     */
    private static final class CircleThumbDrawable extends Drawable {
        private final int intrinsicSize;
        private final float insetPx;
        private final float shadowOffsetY;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean hasStroke;

        CircleThumbDrawable(
                int intrinsicSize,
                float insetPx,
                int fillColor,
                int strokeColor,
                float strokeWidthPx,
                int shadowColor,
                float shadowOffsetY
        ) {
            this.intrinsicSize = intrinsicSize;
            this.insetPx = insetPx;
            this.shadowOffsetY = shadowOffsetY;
            this.fillPaint.setStyle(Paint.Style.FILL);
            this.fillPaint.setColor(fillColor);
            this.hasStroke = Color.alpha(strokeColor) > 0;
            this.strokePaint.setStyle(Paint.Style.STROKE);
            this.strokePaint.setColor(strokeColor);
            this.strokePaint.setStrokeWidth(strokeWidthPx);
            this.shadowPaint.setStyle(Paint.Style.FILL);
            this.shadowPaint.setColor(shadowColor);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) {
                return;
            }
            float cx = bounds.exactCenterX();
            float cy = bounds.exactCenterY();
            float radius = Math.min(bounds.width(), bounds.height()) / 2f - insetPx;
            if (radius <= 0f) {
                return;
            }
            canvas.drawCircle(cx, cy + shadowOffsetY, radius, shadowPaint);
            canvas.drawCircle(cx, cy, radius, fillPaint);
            if (hasStroke) {
                canvas.drawCircle(cx, cy, radius - strokePaint.getStrokeWidth() / 2f, strokePaint);
            }
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsicSize;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicSize;
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            shadowPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            // Ignore external color filters (e.g. Morphe LightThemePatch's thumb inversion workaround)
            // so the switch thumb always keeps its exact native color.
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    Button makePrimaryButton(String text, int bgColor, int textColor) {
        Button b = new Button(context);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        b.setBackground(makeRoundedBg(bgColor, bgColor, dp(12)));
        return b;
    }

    Button makeSecondaryButton(String text) {
        Button b = new Button(context);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(colorText);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setBackground(makeRoundedBg(colorSecondaryBtnBg, colorBorder, dp(8)));
        b.setMinHeight(dp(36));
        b.setMinimumHeight(dp(36));
        return b;
    }

    Button makeCompactButton(String text) {
        Button b = makeSecondaryButton(text);
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(32));
        b.setMinimumHeight(dp(32));
        return b;
    }

    ScrollView createNestedScrollView() {
        ScrollView sv = new ScrollView(context) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                    if (getParent() != null && (canScrollVertically(1) || canScrollVertically(-1))) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        sv.setBackground(makeRoundedBg(colorInput, colorBorder, dp(10)));
        sv.setPadding(dp(10), dp(8), dp(10), dp(8));
        sv.setVerticalScrollBarEnabled(true);
        sv.setScrollbarFadingEnabled(false);
        sv.setNestedScrollingEnabled(true);
        sv.setSmoothScrollingEnabled(true);
        return sv;
    }

    LinearLayout.LayoutParams marginRightParams(int rightMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.rightMargin = rightMarginPx;
        return lp;
    }

    GradientDrawable makeRoundedBg(int fillColor, int strokeColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setStroke(dp(1), strokeColor);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    void addDivider(LinearLayout parent) {
        View v = new View(context);
        v.setBackgroundColor(colorBorder);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(8);
        parent.addView(v, lp);
    }

    void addSpacer(LinearLayout parent, int heightDp) {
        View v = new View(context);
        parent.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
    }

    LinearLayout.LayoutParams weightParams(float weight, int leftMargin, int rightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.leftMargin = leftMargin;
        lp.rightMargin = rightMargin;
        return lp;
    }

    int dp(int value) {
        return Math.round(dpF(value));
    }

    float dpF(float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                context.getResources().getDisplayMetrics()
        );
    }
}
