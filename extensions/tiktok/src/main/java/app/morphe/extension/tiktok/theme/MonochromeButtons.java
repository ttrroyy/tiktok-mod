/* Copyright 2026 ttrroyy. https://github.com/ttrroyy/tiktok-mod */
package app.morphe.extension.tiktok.theme;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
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
 * Runtime safety net for monochrome white accent builds:
 * - Converts any remaining TikTok brand-red TuxButton fill to pure white.
 * - On light backgrounds, adds a crisp thin black border to white buttons so they stay visible.
 * - Ensures text and icon tint on white buttons are crisp black (never invisible white-on-white).
 */
@SuppressWarnings("unused")
public final class MonochromeButtons {
    private static final ThreadLocal<Boolean> IN_HOOK = new ThreadLocal<>();
    private static final int ATTACH_TAG = 0x7f0a0000 ^ 0x54544d42;
    private static volatile Field gradientFillField;
    private static volatile boolean fillFieldLookedUp;

    private MonochromeButtons() {}

    /** Called after TuxButton.setButtonVariant / setBackground / setBackgroundDrawable. */
    public static void normalize(View button) {
        if (button == null || Boolean.TRUE.equals(IN_HOOK.get())) return;
        if (button.getParent() == null) {
            scheduleOnAttach(button);
        }
        IN_HOOK.set(Boolean.TRUE);
        try {
            Drawable bg = button.getBackground();
            if (bg == null) return;
            boolean lightScreen = isOnLightSurface(button);
            int strokePx = Math.max(1, Math.round(button.getResources().getDisplayMetrics().density));
            boolean changedToWhite = normalizeDrawable(bg, lightScreen, strokePx, 0);
            if (changedToWhite && button instanceof TextView) {
                ensureBlackText((TextView) button);
                ensureBlackTuxIconTint(button);
            }
        } catch (Throwable ignored) {
            // Never disrupt rendering on unexpected OEM/framework Drawable subclasses.
        } finally {
            IN_HOOK.remove();
        }
    }

    private static void scheduleOnAttach(View button) {
        try {
            if (button.getTag(ATTACH_TAG) != null) return;
            button.setTag(ATTACH_TAG, Boolean.TRUE);
            button.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    v.post(() -> normalize(v));
                }
                @Override public void onViewDetachedFromWindow(View v) {}
            });
        } catch (Throwable ignored) {}
    }

    private static boolean normalizeDrawable(Drawable drawable, boolean lightScreen, int strokePx, int depth) {
        if (drawable == null || depth > 5) return false;
        if (drawable instanceof GradientDrawable) {
            return normalizeGradient((GradientDrawable) drawable, lightScreen, strokePx);
        }
        if (drawable instanceof InsetDrawable) {
            return Build.VERSION.SDK_INT >= 19
                    && normalizeDrawable(((InsetDrawable) drawable).getDrawable(), lightScreen, strokePx, depth + 1);
        }
        if (drawable instanceof LayerDrawable) {
            LayerDrawable layer = (LayerDrawable) drawable;
            boolean changed = false;
            for (int i = 0; i < layer.getNumberOfLayers(); i++) {
                changed |= normalizeDrawable(layer.getDrawable(i), lightScreen, strokePx, depth + 1);
            }
            return changed;
        }
        if (Build.VERSION.SDK_INT >= 21 && drawable instanceof RippleDrawable) {
            return normalizeDrawable(((RippleDrawable) drawable).getCurrent(), lightScreen, strokePx, depth + 1);
        }
        if (drawable instanceof StateListDrawable) {
            return normalizeDrawable(drawable.getCurrent(), lightScreen, strokePx, depth + 1);
        }
        return false;
    }

    private static boolean normalizeGradient(GradientDrawable gd, boolean lightScreen, int strokePx) {
        Integer fill = readFillColor(gd);
        if (fill == null) return false;
        int color = fill;
        int alpha = Color.alpha(color);
        if (alpha < 180) return false;
        if (isTikTokBrandRed(color)) {
            gd.mutate();
            gd.setColor(Color.WHITE);
            if (lightScreen) {
                gd.setStroke(strokePx, Color.BLACK);
            }
            return true;
        }
        if (isLightColor(color)) {
            if (lightScreen) {
                gd.mutate();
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
        int current = view.getCurrentTextColor();
        // Force black if text is light/white or still brand-red on a white button.
        if (isLightColor(current) || isTikTokBrandRed(current) || Color.alpha(current) < 160) {
            view.setTextColor(Color.BLACK);
        }
    }

    private static void ensureBlackTuxIconTint(View button) {
        try {
            Method m = button.getClass().getMethod("setIconTintColor", int.class);
            m.invoke(button, Color.BLACK);
        } catch (Throwable ignored) {}
    }

    private static boolean isOnLightSurface(View view) {
        ViewParent parent = view.getParent();
        int hops = 0;
        while (parent instanceof View && hops < 12) {
            View p = (View) parent;
            Drawable bg = p.getBackground();
            if (bg instanceof ColorDrawable) {
                int c = ((ColorDrawable) bg).getColor();
                if (Color.alpha(c) >= 200) {
                    return isLightColor(c);
                }
            }
            parent = p.getParent();
            hops++;
        }
        Context ctx = view.getContext();
        if (ctx != null) {
            int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return uiMode != Configuration.UI_MODE_NIGHT_YES;
        }
        return false;
    }

    static boolean isLightColor(int argb) {
        double r = Color.red(argb) / 255.0;
        double g = Color.green(argb) / 255.0;
        double b = Color.blue(argb) / 255.0;
        double luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        return luma >= 0.78;
    }

    static boolean isTikTokBrandRed(int argb) {
        int r = Color.red(argb);
        int g = Color.green(argb);
        int b = Color.blue(argb);
        float[] hsv = new float[3];
        Color.RGBToHSV(r, g, b, hsv);
        float h = hsv[0];
        float s = hsv[1];
        float v = hsv[2];
        // TikTok brand red/pink: #FE2C55 / #F1204A / #FF3B5C / #FF0050 / #EE1D52
        return s >= 0.55f && v >= 0.60f && (h >= 332f || h <= 8f);
    }
}
