package app.phoneagent;

import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;

/**
 * The way back on after Pilot turned itself off for a payment app. Android lets only the person turn an
 * accessibility service on. The one-press way is Android's accessibility shortcut: once they give Pilot a shortcut
 * (on Pilot's page in accessibility settings), that press turns Pilot on again with no settings page and no
 * question (checked on Android 14, 15 and 16 test phones). Without a shortcut, the way back is Pilot's switch.
 */
final class BackOn {
    /** The person set the hardware-keys shortcut (hold both volume keys on stock Android). */
    static final String KEYS = "keys";
    /** The person put Pilot on the on-screen accessibility button (a small floating button with Pilot's face). */
    static final String BUTTON = "button";
    static final String NONE = "none";

    private BackOn() { }

    /**
     * Which shortcut brings Pilot back, as far as Android lets an app see it (both settings read fine on Android
     * 14 to 16 test phones; a phone that hides them reads as NONE, which only costs the shorter hint).
     */
    static String shortcut(Context c) {
        ComponentName me = new ComponentName(c, AgentService.class);
        if (lists(c, "accessibility_shortcut_target_service", me)) return KEYS;
        if (lists(c, "accessibility_button_targets", me)) return BUTTON;
        return NONE;
    }

    private static boolean lists(Context c, String key, ComponentName me) {
        try {
            String v = Settings.Secure.getString(c.getContentResolver(), key);
            if (v == null) return false;
            for (String s : v.split(":")) {
                if (me.equals(ComponentName.unflattenFromString(s.trim()))) return true;
            }
        } catch (Throwable ignored) { }   // a phone that doesn't let apps read it
        return false;
    }

    /** What the notice tells the person to do once their payment is done. */
    static String hint(Context c) {
        String way = shortcut(c);
        // Samsung names its key presses differently (and lets people pick them), so it gets the press by name.
        if (KEYS.equals(way) && samsung()) return "So your payment goes through. When you're done, press my shortcut keys and I'm back.";
        if (KEYS.equals(way)) return "So your payment goes through. When you're done, hold both volume keys and I'm back.";
        if (BUTTON.equals(way)) return "So your payment goes through. When you're done, tap my face at the edge of your screen and I'm back.";
        // No shortcut yet: the first time, the notice offers it. Its switch is on the same page as Pilot's own.
        if (!Prefs.shortcutOffered(c)) {
            Prefs.setShortcutOffered(c);
            return "So your payment goes through. Tap here when you're done to switch me back on. "
                    + "On my page, turn on pilot shortcut too, and next time one press brings me back.";
        }
        return "So your payment goes through. Tap here when you're done to switch me back on.";
    }

    static boolean samsung() { return "samsung".equalsIgnoreCase(android.os.Build.MANUFACTURER); }
}
