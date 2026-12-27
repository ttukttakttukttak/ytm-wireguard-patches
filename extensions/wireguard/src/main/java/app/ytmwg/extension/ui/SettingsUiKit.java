package app.ytmwg.extension.ui;

import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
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
    private final int switchTrackOffFill;
    private final int switchTrackOffStroke;
    private final int switchThumbOn;
    private final int switchThumbOff;

    private static final int SWITCH_TRACK_WIDTH_DP = 44;
    private static final int SWITCH_TRACK_HEIGHT_DP = 22;

    private final Context context;

    /**
     * Resolves whether the settings screen should render in dark mode.
     *
     * <p>When Morphe's Theme patch is active in YouTube Music, Morphe's Light Theme works by
     * inverting the app's dark UI via {@code ThemeColorPatch.isInverted()} + {@code ThemeFilterPatch}.
     * We check {@code ThemeColorPatch.isInverted()} first so our native light/dark palette matches
     * the Morphe theme setting, and fall back to Android system night mode when unavailable.
     */
    static boolean isDarkMode(Context context) {
        Boolean morpheInverted = isMorpheThemeInverted();
        if (morpheInverted != null) {
            return !morpheInverted;
        }
        return isSystemDarkMode(context);
    }

    static Boolean isMorpheThemeInverted() {
        try {
            Class<?> cls = Class.forName("app.morphe.extension.shared.theme.ThemeColorPatch");
            Method method = cls.getMethod("isInverted");
            Object result = method.invoke(null);
            if (result instanceof Boolean) {
                return (Boolean) result;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static boolean isSystemDarkMode(Context context) {
        try {
            UiModeManager uiModeManager = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
            if (uiModeManager != null) {
                int nightMode = uiModeManager.getNightMode();
                if (nightMode == UiModeManager.MODE_NIGHT_YES) {
                    return true;
                }
                if (nightMode == UiModeManager.MODE_NIGHT_NO) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            int sysMode = Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            if (sysMode == Configuration.UI_MODE_NIGHT_YES) {
                return true;
            }
            if (sysMode == Configuration.UI_MODE_NIGHT_NO) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        int appMode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return appMode == Configuration.UI_MODE_NIGHT_YES;
    }

    SettingsUiKit(Context context) {
        this(context, isDarkMode(context));
    }

    SettingsUiKit(Context context, boolean isDark) {
        this.context = context;
        this.isDark = isDark;

        if (isDark) {
            colorBg = 0xFF0F0F0F;
            colorCard = 0xFF1C1C1E;
            colorInput = 0xFF141416;
            colorBorder = 0xFF2E2E32;
            colorText = 0xFFF5F5F7;
            colorSubtext = 0xFFA8A8B2;
            colorHint = 0xFF63636E;
            colorSecondaryBtnBg = 0xFF2A2A2E;
            colorPrimaryAction = 0xFF2563EB;
            colorAccent = 0xFFFF2D55;
            colorOk = 0xFF30D158;
            colorOkBadgeText = Color.BLACK;
            colorWarn = 0xFFFF9F0A;
            colorWarnBg = 0xFF2B2110;
            colorWarnBtnBg = 0xFFFF9F0A;
            colorWarnBtnText = Color.BLACK;
            colorErr = 0xFFFF453A;

            switchTrackOn = 0xFF30D158;
            switchTrackOffFill = 0xFF3A3A42;
            switchTrackOffStroke = 0xFF5A5A66;
            switchThumbOn = Color.WHITE;
            switchThumbOff = 0xFFD4D4DC;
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
            colorOk = 0xFF15803D;
            colorOkBadgeText = Color.WHITE;
            colorWarn = 0xFFB45309;
            colorWarnBg = 0xFFFFFBEB;
            colorWarnBtnBg = 0xFFD97706;
            colorWarnBtnText = Color.WHITE;
            colorErr = 0xFFDC2626;

            switchTrackOn = 0xFF16A34A;
            switchTrackOffFill = 0xFFCBD5E1;
            switchTrackOffStroke = 0xFF94A3B8;
            switchThumbOn = Color.WHITE;
            switchThumbOff = Color.WHITE;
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
        int trackH = dp(SWITCH_TRACK_HEIGHT_DP);
        float radius = trackH / 2f;

        GradientDrawable onTrack = new GradientDrawable();
        onTrack.setShape(GradientDrawable.RECTANGLE);
        onTrack.setCornerRadius(radius);
        onTrack.setColor(switchTrackOn);
        onTrack.setSize(trackW, trackH);

        GradientDrawable offTrack = new GradientDrawable();
        offTrack.setShape(GradientDrawable.RECTANGLE);
        offTrack.setCornerRadius(radius);
        offTrack.setColor(switchTrackOffFill);
        offTrack.setStroke(dp(1), switchTrackOffStroke);
        offTrack.setSize(trackW, trackH);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_checked}, onTrack);
        sld.addState(new int[]{}, offTrack);
        return sld;
    }

    private StateListDrawable makeSwitchThumbDrawable() {
        int containerSize = dp(SWITCH_TRACK_HEIGHT_DP);
        CircleThumbDrawable onThumb = new CircleThumbDrawable(containerSize, dpF(2.5f), switchThumbOn);
        CircleThumbDrawable offThumb = new CircleThumbDrawable(containerSize, dpF(3.5f), switchThumbOff);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_checked}, onThumb);
        sld.addState(new int[]{}, offThumb);
        return sld;
    }

    /**
     * Draws a geometrically perfect anti-aliased circle centered inside whatever bounds
     * {@link Switch} assigns, preventing vertical or horizontal oval distortion across OEMs.
     */
    private static final class CircleThumbDrawable extends Drawable {
        private final int intrinsicSize;
        private final float insetPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CircleThumbDrawable(int intrinsicSize, float insetPx, int color) {
            this.intrinsicSize = intrinsicSize;
            this.insetPx = insetPx;
            this.paint.setStyle(Paint.Style.FILL);
            this.paint.setColor(color);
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
            if (radius > 0f) {
                canvas.drawCircle(cx, cy, radius, paint);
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
            paint.setAlpha(alpha);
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
