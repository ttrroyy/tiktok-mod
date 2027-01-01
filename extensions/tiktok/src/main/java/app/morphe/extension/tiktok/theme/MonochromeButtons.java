/* Copyright 2026 ttrroyy. https://github.com/ttrroyy/tiktok-mod */
package app.morphe.extension.tiktok.theme;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewParent;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * High-performance runtime normalizer for monochrome white accent builds:
 * - Converts any remaining TikTok brand-red TuxButton fill to white (all states, incl. pressed).
 * - On light backgrounds, adds a crisp thin black border to white buttons so they stay visible.
 * - Forces a solid black ColorStateList (normal + pressed + focused + disabled) so button text
 *   never disappears while pressed.
 * - Uses strict caching (zero reflection/allocation on steady-state scrolls) for smooth 120 Hz.
 */
@SuppressWarnings("unused")
public final class MonochromeButtons {
    private static final ThreadLocal<Boolean> IN_HOOK = new ThreadLocal<>();
    private static final ThreadLocal<float[]> HSV_BUF = new ThreadLocal<float[]>() {
        @Override protected float[] initialValue() { return new float[3]; }
    };

    private static final int ATTACH_TAG = 0x7f0a0000 ^ 0x54544d42;
    private static final int STATE_TAG = 0x7f0a0000 ^ 0x54544d53;

    private static final ColorStateList BLACK_TEXT_CSL = new ColorStateList(
            new int[][]{
                    new int[]{-android.R.attr.state_enabled},
                    new int[]{android.R.attr.state_pressed},
                    new int[]{android.R.attr.state_focused},
                    new int[0],
            },
            new int[]{
                    0x88000000,
                    Color.BLACK,
                    Color.BLACK,
                    Color.BLACK,
            }
    );
    private static final int PRESSED_WHITE_FILL = 0xFFEDEDED;

    private static volatile int cachedStrokePx;
    private static volatile Field gradientFillField;
    private static volatile boolean fillFieldLookedUp;
    private static volatile Method iconTintMethod;
    private static volatile boolean iconTintLookedUp;

    private MonochromeButtons() {}

    /** Called after TuxButton.setButtonVariant / setBackground / setBackgroundDrawable. */
    public static void normalize(View button) {
        if (button == null || Boolean.TRUE.equals(IN_HOOK.get())) return;
        if (button.getParent() == null) {
            scheduleOnAttach(button);
        }
        Drawable bg = button.getBackground();
        if (bg == null) return;
        boolean lightScreen = isOnLightSurface(button);
        int baseToken = (System.identityHashCode(bg) << 2) | (lightScreen ? 2 : 0);
        Object prev = button.getTag(STATE_TAG);
        if (prev instanceof Integer) {
            int saved = (Integer) prev;
            if ((saved & ~1) == baseToken) {
                // Fast path: 2-instruction guard in case TikTok overwrote text color back to white
                // after setBackground (e.g. RelationButton "Подписаться").
                if ((saved & 1) != 0 && button instanceof TextView) {
                    TextView tv = (TextView) button;
                    int c = tv.getCurrentTextColor();
                    if (c != Color.BLACK && c != 0x88000000 && (isLightColor(c) || isTikTokBrandRed(c) || Color.alpha(c) < 160)) {
                        tv.setTextColor(BLACK_TEXT_CSL);
                    }
                }
                return;
            }
        }
        IN_HOOK.set(Boolean.TRUE);
        try {
            int strokePx = strokePx(button);
            boolean whiteButton = normalizeDrawable(bg, lightScreen, strokePx, 0, false);
            if (whiteButton && button instanceof TextView) {
                ensureBlackText((TextView) button);
                ensureBlackTuxIconTint(button);
            }
            button.setTag(STATE_TAG, baseToken | (whiteButton ? 1 : 0));
        } catch (Throwable ignored) {
            // Never disrupt rendering on unexpected OEM/framework Drawable subclasses.
        } finally {
            IN_HOOK.remove();
        }
    }

    /** Forces crisp black text on a white badge pill/dot (e.g. bottom Inbox count pill c0x). */
    public static void forceBlackText(View view) {
        if (view instanceof TextView) {
            ((TextView) view).setTextColor(Color.BLACK);
        }
    }

    /** Primary ball color for dual-ball loading spinners (black on light, white on dark). */
    public static int dualBallColor1(View view) {
        return view != null && isOnLightSurface(view) ? 0xFF161823 : Color.WHITE;
    }

    /** Secondary ball color for dual-ball loading spinners (visible neutral gray on both themes). */
    public static int dualBallColor2(View view) {
        return 0xFF8E8E93;
    }

    /** Forces crisp black text and icons inside AndInflater's white floating Inbox notification bubble. */
    public static void applyInboxBubbleContrast(View root) {
        if (root == null) return;
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            tv.setTextColor(Color.BLACK);
            if (Build.VERSION.SDK_INT >= 23) {
                tv.setCompoundDrawableTintList(BLACK_TEXT_CSL);
            }
            return;
        }
        if (root instanceof android.widget.ImageView) {
            // Leave the white bubble pointer triangle (0x7f0a50f4) white so it matches the bubble fill.
            if (root.getId() != 0x7f0a50f4) {
                ((android.widget.ImageView) root).setColorFilter(Color.BLACK);
            }
            return;
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) root;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                applyInboxBubbleContrast(vg.getChildAt(i));
            }
        }
    }

    private static int strokePx(View view) {
        int px = cachedStrokePx;
        if (px > 0) return px;
        px = Math.max(1, Math.round(view.getResources().getDisplayMetrics().density));
        cachedStrokePx = px;
        return px;
    }

    private static void scheduleOnAttach(View button) {
        try {
            if (button.getTag(ATTACH_TAG) != null) return;
            button.setTag(ATTACH_TAG, Boolean.TRUE);
            button.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    v.setTag(ATTACH_TAG, null);
                    // Clear cached token so brightness is re-evaluated with the real parent tree.
                    v.setTag(STATE_TAG, null);
                    normalize(v);
                }
                @Override public void onViewDetachedFromWindow(View v) {}
            });
        } catch (Throwable ignored) {}
    }

    private static boolean normalizeDrawable(
            Drawable drawable,
            boolean lightScreen,
            int strokePx,
            int depth,
            boolean isPressed
    ) {
        if (drawable == null || depth > 5) return false;
        if (drawable instanceof GradientDrawable) {
            return normalizeGradient((GradientDrawable) drawable, lightScreen, strokePx, isPressed);
        }
        if (drawable instanceof InsetDrawable) {
            return Build.VERSION.SDK_INT >= 19
                    && normalizeDrawable(((InsetDrawable) drawable).getDrawable(), lightScreen, strokePx, depth + 1, isPressed);
        }
        if (drawable instanceof StateListDrawable) {
            return normalizeStateList((StateListDrawable) drawable, lightScreen, strokePx, depth + 1);
        }
        if (drawable instanceof LayerDrawable) {
            LayerDrawable layer = (LayerDrawable) drawable;
            boolean changed = false;
            int count = layer.getNumberOfLayers();
            for (int i = 0; i < count; i++) {
                changed |= normalizeDrawable(layer.getDrawable(i), lightScreen, strokePx, depth + 1, isPressed);
            }
            return changed;
        }
        if (Build.VERSION.SDK_INT >= 21 && drawable instanceof RippleDrawable) {
            RippleDrawable ripple = (RippleDrawable) drawable;
            boolean changed = false;
            int count = ripple.getNumberOfLayers();
            for (int i = 0; i < count; i++) {
                changed |= normalizeDrawable(ripple.getDrawable(i), lightScreen, strokePx, depth + 1, isPressed);
            }
            if (count == 0) {
                changed |= normalizeDrawable(ripple.getCurrent(), lightScreen, strokePx, depth + 1, isPressed);
            }
            return changed;
        }
        return false;
    }

    private static boolean normalizeStateList(StateListDrawable sld, boolean lightScreen, int strokePx, int depth) {
        boolean anyWhite = false;
        if (Build.VERSION.SDK_INT >= 29) {
            int count = sld.getStateCount();
            for (int i = 0; i < count; i++) {
                int[] stateSet = sld.getStateSet(i);
                boolean pressed = hasAttr(stateSet, android.R.attr.state_pressed);
                anyWhite |= normalizeDrawable(sld.getStateDrawable(i), lightScreen, strokePx, depth, pressed);
            }
            return anyWhite;
        }
        Drawable.ConstantState cs = sld.getConstantState();
        if (cs instanceof DrawableContainer.DrawableContainerState) {
            Drawable[] children = ((DrawableContainer.DrawableContainerState) cs).getChildren();
            if (children != null) {
                for (Drawable child : children) {
                    anyWhite |= normalizeDrawable(child, lightScreen, strokePx, depth, false);
                }
                return anyWhite;
            }
        }
        return normalizeDrawable(sld.getCurrent(), lightScreen, strokePx, depth, false);
    }

    private static boolean hasAttr(int[] stateSet, int attr) {
        if (stateSet == null) return false;
        for (int s : stateSet) if (s == attr) return true;
        return false;
    }

    private static boolean normalizeGradient(GradientDrawable gd, boolean lightScreen, int strokePx, boolean isPressed) {
        Integer fill = readFillColor(gd);
        if (fill == null) return false;
        int color = fill;
        if (Color.alpha(color) < 160) return false;
        if (isTikTokBrandRed(color)) {
            gd.mutate();
            gd.setColor(isPressed ? PRESSED_WHITE_FILL : Color.WHITE);
            if (lightScreen) {
                gd.setStroke(strokePx, Color.BLACK);
            }
            return true;
        }
        if (isLightColor(color)) {
            if (lightScreen) {
                gd.mutate();
                if (isPressed) gd.setColor(PRESSED_WHITE_FILL);
                gd.setStroke(strokePx, Color.BLACK);
            }
            return true;
        }
        return false;
    }

    private static Integer readFillColor(GradientDrawable gd) {
        if (Build.VERSION.SDK_INT >= 24) {
            ColorStateList csl = gd.getColor();
            if (csl != null) return csl.getDefaultColor();
        }
        if (!fillFieldLookedUp) {
            fillFieldLookedUp = true;
            try {
                Field f = GradientDrawable.class.getDeclaredField("mGradientState");
                f.setAccessible(true);
                gradientFillField = f;
            } catch (Throwable ignored) {}
        }
        try {
            Field f = gradientFillField;
            if (f == null) return null;
            Object state = f.get(gd);
            if (state == null) return null;
            Field solidField = state.getClass().getDeclaredField("mSolidColors");
            solidField.setAccessible(true);
            ColorStateList csl = (ColorStateList) solidField.get(state);
            return csl == null ? null : csl.getDefaultColor();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void ensureBlackText(TextView view) {
        // Apply a solid black ColorStateList covering normal, pressed and focused states so
        // pressed text never flashes white-on-white.
        ColorStateList existing = view.getTextColors();
        if (existing == BLACK_TEXT_CSL) return;
        int normal = view.getCurrentTextColor();
        int pressed = existing == null ? normal : existing.getColorForState(
                new int[]{android.R.attr.state_pressed, android.R.attr.state_enabled}, normal);
        if (isLightColor(normal) || isTikTokBrandRed(normal) || Color.alpha(normal) < 160
                || isLightColor(pressed) || isTikTokBrandRed(pressed) || Color.alpha(pressed) < 160) {
            view.setTextColor(BLACK_TEXT_CSL);
        }
    }

    private static void ensureBlackTuxIconTint(View button) {
        if (!iconTintLookedUp) {
            iconTintLookedUp = true;
            try {
                iconTintMethod = button.getClass().getMethod("setIconTintColor", int.class);
            } catch (Throwable ignored) {}
        }
        Method m = iconTintMethod;
        if (m == null) return;
        try {
            m.invoke(button, Color.BLACK);
        } catch (Throwable ignored) {}
    }

    private static boolean isOnLightSurface(View view) {
        ViewParent parent = view.getParent();
        int hops = 0;
        while (parent instanceof View && hops < 6) {
            Drawable bg = ((View) parent).getBackground();
            if (bg instanceof ColorDrawable) {
                int c = ((ColorDrawable) bg).getColor();
                if (Color.alpha(c) >= 200) return isLightColor(c);
            }
            parent = parent.getParent();
            hops++;
        }
        Context ctx = view.getContext();
        if (ctx != null) {
            return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    != Configuration.UI_MODE_NIGHT_YES;
        }
        return false;
    }

    static boolean isLightColor(int argb) {
        int r = Color.red(argb);
        int g = Color.green(argb);
        int b = Color.blue(argb);
        // Fast integer luma approximation (2126*R + 7152*G + 722*B) / 2550000 >= 0.78 -> >= 1989000
        return (2126 * r + 7152 * g + 722 * b) >= 1989000;
    }

    static boolean isTikTokBrandRed(int argb) {
        int r = Color.red(argb);
        int g = Color.green(argb);
        int b = Color.blue(argb);
        if (r < 160 || g > 120 || b > 140) return false;
        float[] hsv = HSV_BUF.get();
        Color.RGBToHSV(r, g, b, hsv);
        float h = hsv[0];
        return hsv[1] >= 0.55f && hsv[2] >= 0.60f && (h >= 332f || h <= 8f);
    }
}
