package app.phoneagent;

import android.content.Context;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityWindowInfo;

/**
 * The screen's size as it is now. On the emulator (Dec 31) the accessibility service kept reading portrait sizes
 * after the screen turned (its display, metrics and rotation all stayed as they were: Android doesn't pass
 * configuration changes to it, like an input method). The windows on the screen are always current, so when the
 * display changes the size is worked out from them, and kept until the next change.
 */
final class Screen {
    private Screen() {}
    private static volatile Boolean wide;   // null: trust the service's own size

    static DisplayMetrics real(Context c, WindowManager wm) {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        Boolean w = wide;
        if (w != null && w != (dm.widthPixels > dm.heightPixels) && dm.widthPixels != dm.heightPixels) {
            int t = dm.widthPixels; dm.widthPixels = dm.heightPixels; dm.heightPixels = t;
        }
        return dm;
    }

    /** After a display change: is the screen now wider than tall, going by the windows on it? */
    static void refresh(AgentService svc, WindowManager wm) {
        try {
            Rect all = new Rect();
            for (AccessibilityWindowInfo w : svc.getWindows()) {
                Rect r = new Rect();
                w.getBoundsInScreen(r);
                all.union(r);
            }
            if (all.width() <= 0 || all.height() <= 0) { wide = null; return; }
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            boolean nowWide = all.width() > all.height();
            wide = nowWide == (dm.widthPixels > dm.heightPixels) ? null : nowWide;
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST screen windows " + all.width() + "x" + all.height() + ", service " + dm.widthPixels + "x" + dm.heightPixels);
            if (wide != null) AgentLog.add("Screen: the service's size was stale after a turn; using the windows' (" + all.width() + "x" + all.height() + ")");
        } catch (Exception e) { wide = null; }
    }
}
