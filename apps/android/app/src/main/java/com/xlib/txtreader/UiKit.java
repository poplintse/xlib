package com.xlib.txtreader;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.View;
import android.view.Gravity;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.SeekBar;
import android.widget.EditText;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class UiKit {
    static final int TOUCH_TARGET = 48;
    static final int DIALOG_RADIUS = 28;
    static final int CONTROL_RADIUS = 16;
    static final int LIGHT_BACKGROUND = Color.rgb(246, 247, 244);
    static final int LIGHT_SURFACE = Color.rgb(255, 255, 252);
    static final int LIGHT_SURFACE_VARIANT = Color.rgb(232, 239, 236);
    static final int LIGHT_TEXT = Color.rgb(28, 31, 29);
    static final int LIGHT_MUTED = Color.rgb(99, 107, 102);
    static final int LIGHT_ACCENT = Color.rgb(26, 104, 91);
    static final int LIGHT_ACCENT_CONTAINER = Color.rgb(210, 239, 230);
    static final int LIGHT_SWITCH_DISABLED_TRACK = Color.rgb(216, 224, 220);

    static final int DARK_BACKGROUND = Color.rgb(16, 19, 18);
    static final int DARK_SURFACE = Color.rgb(28, 32, 30);
    static final int DARK_SURFACE_VARIANT = Color.rgb(42, 49, 46);
    static final int DARK_TEXT = Color.rgb(237, 241, 237);
    static final int DARK_MUTED = Color.rgb(174, 183, 178);
    static final int DARK_ACCENT = Color.rgb(137, 216, 197);
    static final int DARK_ACCENT_CONTAINER = Color.rgb(30, 79, 69);
    static final int DARK_SWITCH_DISABLED_TRACK = Color.rgb(54, 62, 58);

    private UiKit() {
    }

    static CharSequence searchResultLabel(double progress, String snippet, int firstMatch,
                                          Pattern pattern, boolean dark) {
        String percent = String.format(Locale.getDefault(), "%.2f%%", progress * 100);
        SpannableStringBuilder label = new SpannableStringBuilder(percent).append("  ");
        label.setSpan(new StyleSpan(Typeface.BOLD), 0, percent.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int prefixLength = label.length();
        label.append(snippet.replace('\n', ' ').replace('\r', ' '));
        int color = dark ? Color.rgb(126, 92, 0) : Color.rgb(255, 224, 130);
        Matcher matches = pattern.matcher(snippet).region(firstMatch, snippet.length());
        while (matches.find()) {
            label.setSpan(new BackgroundColorSpan(color), prefixLength + matches.start(),
                    prefixLength + matches.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return label;
    }

    static int dp(Context context, int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
    }

    static void hideKeyboard(View view) {
        InputMethodManager manager = view.getContext().getSystemService(InputMethodManager.class);
        if (manager != null) manager.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    static Drawable rounded(Context context, int color, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(context, radiusDp));
        return shape;
    }

    static Drawable roundedStroke(Context context, int color, int strokeColor,
                                  int radiusDp, int strokeDp) {
        GradientDrawable shape = (GradientDrawable) rounded(context, color, radiusDp);
        shape.setStroke(dp(context, strokeDp), strokeColor);
        return shape;
    }

    static Drawable interactive(Context context, int color, int radiusDp, int rippleColor) {
        Drawable content = rounded(context, color, radiusDp);
        Drawable mask = rounded(context, Color.WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    static void styleCard(Context context, View view, int color, int radiusDp, float elevationDp) {
        view.setBackground(rounded(context, color, radiusDp));
        view.setElevation(dp(context, (int) elevationDp));
        view.setClipToOutline(true);
    }

    static void styleIconButton(Context context, ImageButton button, int foreground,
                                int container, int radiusDp) {
        button.setColorFilter(foreground);
        button.setBackground(interactive(context, container, Math.max(CONTROL_RADIUS,radiusDp),
                withAlpha(foreground, 30)));
        button.setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));
        button.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        button.setBackgroundTintList(null);
        button.setMinimumWidth(dp(context, TOUCH_TARGET));
        button.setMinimumHeight(dp(context, TOUCH_TARGET));
    }

    interface SearchAction { void start(boolean fromBeginning); }

    static void addSearchActions(LinearLayout row, boolean dark, SearchAction action) {
        addSearchAction(row, dark, false, action);
        addSearchAction(row, dark, true, action);
    }

    private static void addSearchAction(LinearLayout row, boolean dark, boolean fromBeginning,
                                        SearchAction action) {
        Context context = row.getContext();
        ImageButton button = new ImageButton(context);
        int icon = fromBeginning ? R.drawable.ic_search_from_start : R.drawable.ic_search_forward;
        int label = fromBeginning ? R.string.search_from_book_start : R.string.search_from_current_page;
        button.setImageResource(icon);
        button.setContentDescription(context.getString(label));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            button.setTooltipText(context.getString(label));
        }
        styleIconButton(context, button, dark ? DARK_ACCENT : LIGHT_ACCENT,
                dark ? DARK_ACCENT_CONTAINER : LIGHT_ACCENT_CONTAINER, CONTROL_RADIUS);
        button.setPadding(dp(context, 10), dp(context, 12), dp(context, 10), dp(context, 12));
        button.setOnClickListener(v -> action.start(fromBeginning));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(
                dp(context, TOUCH_TARGET), dp(context, 52));
        size.setMarginStart(dp(context, 6));
        row.addView(button, size);
    }

    static void styleButton(Context context, Button button, int background, int foreground,
                            int radiusDp) {
        button.setBackground(interactive(context, background, Math.max(CONTROL_RADIUS,radiusDp),
                withAlpha(foreground, 28)));
        button.setBackgroundTintList(null);
        button.setTextColor(foreground);
        button.setAllCaps(false);
        button.setTypeface(Typeface.create("sans", Typeface.BOLD));
        button.setStateListAnimator(null);
        button.setMinHeight(dp(context, TOUCH_TARGET));
        button.setMinWidth(dp(context, TOUCH_TARGET));
        button.setMinimumHeight(dp(context, TOUCH_TARGET));
        button.setMinimumWidth(dp(context, TOUCH_TARGET));
    }

    static void styleInput(Context context, EditText input, boolean dark) {
        input.setTextColor(dark ? DARK_TEXT : LIGHT_TEXT);
        input.setHintTextColor(dark ? DARK_MUTED : LIGHT_MUTED);
        input.setTextSize(16);
        input.setMinHeight(dp(context, 56));
        input.setPadding(dp(context,16),dp(context,8),dp(context,16),dp(context,8));
        StateListDrawable outlines=new StateListDrawable();
        int surface=dark?DARK_SURFACE_VARIANT:LIGHT_SURFACE_VARIANT;
        outlines.addState(new int[]{android.R.attr.state_focused},roundedStroke(context,surface,dark?DARK_ACCENT:LIGHT_ACCENT,CONTROL_RADIUS,2));
        outlines.addState(new int[]{},roundedStroke(context,surface,dark?DARK_MUTED:LIGHT_MUTED,CONTROL_RADIUS,1));
        input.setBackground(outlines);
        input.setBackgroundTintList(null);
    }

    static void styleTitle(TextView view, int color, float sizeSp) {
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTypeface(Typeface.create("sans", Typeface.BOLD));
        view.setIncludeFontPadding(false);
    }

    static void styleReaderSeekBar(Context context, SeekBar seekBar, boolean dark) {
        int trackColor = dark ? Color.rgb(96, 112, 103) : Color.rgb(128, 142, 134);
        int progressColor = dark ? DARK_ACCENT : Color.rgb(14, 71, 60);
        Drawable track = rounded(context, trackColor, 3);
        ClipDrawable progress = new ClipDrawable(rounded(context, progressColor, 3),
                Gravity.LEFT, ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(new Drawable[]{track, progress});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        for (int i = 0; i < 2; i++) {
            layers.setLayerHeight(i, dp(context, 6));
            layers.setLayerGravity(i, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
        }
        // Clear inherited widget tints so both themes keep the full track visible.
        seekBar.setProgressTintList(null);
        seekBar.setProgressBackgroundTintList(null);
        seekBar.setProgressDrawable(layers);
        seekBar.setSplitTrack(false);
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(progressColor);
        thumb.setSize(dp(context, 20), dp(context, 20));
        thumb.setStroke(dp(context, 2), dark ? DARK_SURFACE : LIGHT_SURFACE);
        seekBar.setThumbTintList(null);
        seekBar.setThumb(thumb);
        seekBar.setThumbOffset(dp(context, 10));
    }

    static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}
