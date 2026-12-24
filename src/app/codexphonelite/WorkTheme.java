package app.codexphonelite;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.Typeface;
import android.widget.Button;

/** Native palette and controls adapted from the supplied Work UI APK design tokens. */
record WorkTheme(boolean dark, int background, int elevated, int editor, int text, int secondary,
                 int border, int onPrimary, int link, int danger) {
    static WorkTheme current(Context context) {
        boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        boolean dark = switch (Policy.prefs(context).getString("theme", "system")) {
            case "dark" -> true;
            case "light" -> false;
            default -> night;
        };
        return dark
                ? new WorkTheme(true, 0xff000000, 0xff1b1b1b, 0xff212121, 0xffededed, 0xffcdcdcd,
                        0x26ffffff, 0xff0d0d0d, 0xff63a8f8, 0xffffb4ab)
                : new WorkTheme(false, 0xfffcfcfc, 0xffffffff, 0xfff9f9f9, 0xff0d0d0d, 0xff5d5d5d,
                        0x1a000000, 0xffffffff, 0xff3a83f7, 0xff8b241c);
    }

    int chatAccent() { return dark ? 0xffa9bbff : 0xff344da9; }
    int chatOnAccent() { return dark ? 0xff12214b : 0xffffffff; }
    int chatSurface() { return dark ? 0xff1c202c : 0xffedf0f9; }

    void styleButton(Button view, boolean primary) {
        Context context = view.getContext();
        int[] disabled = {-android.R.attr.state_enabled};
        int[] focused = {android.R.attr.state_focused};
        int[] normal = {};
        view.setAllCaps(false);
        view.setTextSize(primary ? 16 : 14);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextColor(new ColorStateList(new int[][]{disabled, normal},
                new int[]{secondary, primary ? onPrimary : text}));
        view.setMinHeight(dp(context, primary ? 52 : 48));
        view.setMinimumHeight(dp(context, primary ? 52 : 48));
        view.setStateListAnimator(null);
        int radius = primary ? 18 : 10;
        int fill = primary ? text : background;
        var states = new StateListDrawable();
        states.addState(disabled, shape(context, editor, radius, border));
        states.addState(focused, shape(context, fill, radius, link));
        states.addState(normal, shape(context, fill, radius, primary ? text : border));
        int ripple = primary ? (dark ? 0x20000000 : 0x40ffffff) : border;
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), states, null));
        view.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        view.setFilterTouchesWhenObscured(true);
    }

    static GradientDrawable shape(Context context, int fill, int radius, int stroke) {
        var drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, radius));
        if (stroke != 0) drawable.setStroke(dp(context, 1), stroke);
        return drawable;
    }

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
