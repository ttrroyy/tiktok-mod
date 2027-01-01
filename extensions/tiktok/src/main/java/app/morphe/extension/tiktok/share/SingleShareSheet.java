/* Copyright 2026 ttrroyy. https://github.com/ttrroyy/tiktok-mod */
package app.morphe.extension.tiktok.share;

import android.app.Activity;
import android.app.Dialog;
import android.os.SystemClock;
import app.morphe.extension.tiktok.blockauthor.Reflect;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Coalesces the host's share-sheet requests while its fragment transaction is pending or visible. */
public final class SingleShareSheet {
    static final long PENDING_MS = 2000;
    private static final WeakHashMap<Activity, Opening> openings = new WeakHashMap<>();

    private static final class Opening {
        final long at = SystemClock.uptimeMillis();
        final WeakReference<Object> sheet;
        Opening(Object sheet) { this.sheet = new WeakReference<>(sheet); }
    }

    private SingleShareSheet() {}

    public static synchronized boolean begin(Activity activity) {
        if (activity == null) return false;
        if (activity.isFinishing() || activity.isDestroyed()) {
            openings.remove(activity);
            return false;
        }
        Opening opening = openings.get(activity);
        if (opening != null) {
            Object sheet = opening.sheet.get();
            if (sheet != null) {
                boolean dismissed = Boolean.TRUE.equals(Reflect.readField(sheet, "mDismissed"))
                        || Boolean.TRUE.equals(Reflect.invoke(sheet, "isRemoving"))
                        || Boolean.TRUE.equals(Reflect.invoke(sheet, "isDetached"));
                if (!dismissed) {
                    Object dialog = Reflect.invoke(sheet, "getDialog");
                    if (dialog instanceof Dialog) {
                        // Trust the actual dialog window: if it is no longer showing, allow reopening immediately.
                        if (((Dialog) dialog).isShowing()) return false;
                    } else {
                        if (Boolean.TRUE.equals(Reflect.invoke(sheet, "isAdded"))) return false;
                        if (SystemClock.uptimeMillis() - opening.at < PENDING_MS) return false;
                    }
                }
            } else if (SystemClock.uptimeMillis() - opening.at < PENDING_MS) {
                return false;
            }
        }
        openings.put(activity, new Opening(null));
        return true;
    }

    /** A null native result releases the reservation immediately, so a failed open can be retried. */
    public static synchronized void completed(Activity activity, Object sheet) {
        if (activity == null) return;
        if (sheet == null || activity.isFinishing() || activity.isDestroyed()) openings.remove(activity);
        else openings.put(activity, new Opening(sheet));
    }

    /** Also accounts for a sheet restored by Android after Activity recreation. */
    public static void started(Object sheet) {
        if (sheet == null) return;
        // TikTok 48.4.2 TuxSheet fragment content field.
        Object content = Reflect.readField(sheet, "LLLFF");
        if (content == null || !"com.ss.android.ugc.aweme.share.core.ui.SkeletonSharePanelFragment"
                .equals(content.getClass().getName())) return;
        Object activity = Reflect.invoke(sheet, "getActivity");
        if (activity instanceof Activity) completed((Activity) activity, sheet);
    }

    /** Clears a tracked share sheet immediately when its DialogFragment is dismissed. */
    public static synchronized void dismissed(Object sheet) {
        if (sheet == null) return;
        openings.entrySet().removeIf(entry -> entry.getValue().sheet.get() == sheet);
    }

    static synchronized void resetForTests() { openings.clear(); }
}
