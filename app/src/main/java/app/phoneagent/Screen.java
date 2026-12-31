package app.phoneagent;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

/**
 * The screen's size as it is now. On the emulator (Dec 31) the accessibility service kept reading portrait sizes
 * after the screen turned: Android doesn't pass configuration changes to it, like an input method. So the size is
 * checked against the display's own mode and rotation, which are always current, and turned when they disagree.
 */
final class Screen {
    private Screen() {}
    private static boolean logged;

    static DisplayMetrics real(Context c, WindowManager wm) {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        try {
            DisplayManager dmgr = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dmgr == null ? null : dmgr.getDisplay(Display.DEFAULT_DISPLAY);
            if (d == null) return dm;
            int rot = d.getRotation();
            Display.Mode mode = d.getMode();
            int pw = mode.getPhysicalWidth(), ph = mode.getPhysicalHeight();
            boolean turned = rot == android.view.Surface.ROTATION_90 || rot == android.view.Surface.ROTATION_270;
            int w = turned ? Math.max(pw, ph) : Math.min(pw, ph), h = turned ? Math.min(pw, ph) : Math.max(pw, ph);
            // Physical sizes can be larger than the logical ones (a phone set to a lower resolution): only the shape counts.
            boolean wide = w > h, nowWide = dm.widthPixels > dm.heightPixels;
            if (wide != nowWide && dm.widthPixels != dm.heightPixels) {
                int t = dm.widthPixels; dm.widthPixels = dm.heightPixels; dm.heightPixels = t;
                if (!logged) { logged = true; AgentLog.add("Screen: the service's size was stale after a turn; using the display's own"); }
            }
        } catch (Exception ignored) { }
        return dm;
    }
}
