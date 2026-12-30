package app.phoneagent;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Locale;

/**
 * Setting up the side button to call Pilot, done by Pilot itself after it says hi (his ask: the last setup step,
 * skippable, done by the agent on a spoken yes).
 *
 * Samsung lets the side button's double press open an app, not an assistant, and opening Pilot only showed the app.
 * So there is a second app entry, "talk to pilot", that starts the dot listening; the double press opens that one.
 * Other phones: Pilot as the default digital assistant, so holding the side button starts it.
 */
final class SideButton {
    private SideButton() {}

    static boolean samsung() { return "samsung".equalsIgnoreCase(Build.MANUFACTURER); }

    /** Puts "talk to pilot" in the app list (it's off until now, so it isn't there for nothing). */
    static void enableTalkEntry(Context c) {
        try {
            c.getPackageManager().setComponentEnabledSetting(new ComponentName(c, "app.phoneagent.TalkToPilot"),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
            AgentLog.add("Side button: \"talk to pilot\" is in the app list");
        } catch (Exception e) { AgentLog.add("Side button: couldn't add \"talk to pilot\": " + e.getMessage()); }
    }

    /** Off in Settings: "talk to pilot" leaves the app list and the side button no longer calls Pilot. */
    static void turnOff(Context c) {
        Prefs.setSideButton(c, false);
        try {
            c.getPackageManager().setComponentEnabledSetting(new ComponentName(c, "app.phoneagent.TalkToPilot"),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        } catch (Exception ignored) { }
        AgentLog.add("Side button: off");
    }

    /** The task Pilot does for them, in their words. */
    static String task() {
        if (samsung()) return "Set up my side button: in Settings, open Advanced features, then Side button. Turn on Double press, "
                + "choose Open app, and pick the app \"talk to pilot\". Then go back to the home screen.";
        // Holding the power button opens the digital assistant on these phones already (a test run spent 18 steps
        // looking for a separate setting the phone didn't have).
        return "Make Pilot my default digital assistant app in Settings (Apps, Default apps, Digital assistant app), "
                + "then go back to the home screen.";
    }

    /** Opens the phone's digital assistant setting. False if this phone has no such page. */
    static boolean openAssistantPage(Context c) {
        try {
            c.startActivity(new android.content.Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Exception e) { return false; }
    }

    /** The task once that page is open. */
    static String pickTask() {
        return "The digital assistant setting is open. Make Pilot my default digital assistant app (open Digital assistant app "
                + "if it's a separate step, choose Pilot, and confirm), then go back to the home screen.";
    }

    /** How they call Pilot with the button once it's set. */
    static String how() { return samsung() ? "double press the side button" : "hold the side button"; }

    /**
     * True if the phone shows the button is set; null if it can't tell (Samsung keeps its side button setting where
     * an app may not be able to read it).
     */
    static Boolean isSet(Context c) {
        if (!samsung()) return AgentService.isAssistant(c);
        try {
            String v = android.provider.Settings.System.getString(c.getContentResolver(), "double_tab_launch_component");
            if (v == null) return null;
            return v.toLowerCase(Locale.ROOT).contains("talktopilot");
        } catch (Exception e) { return null; }
    }

    /** -1 not a yes or no, 0 no, 1 yes. */
    static int yesNo(String said) {
        if (said == null) return -1;
        String t = " " + said.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ']", " ").replaceAll("\\s+", " ").trim() + " ";
        if (t.trim().isEmpty()) return -1;
        if (t.matches(".* (no|nope|nah|not now|not yet|later|skip|skip it|don't|do not|no thanks|cancel|leave it|never mind) .*")) return 0;
        if (t.matches(".* (yes|yeah|yep|yup|ya|sure|ok|okay|alright|please|go ahead|do it|set it up|haan|ha|of course|why not|definitely) .*")) return 1;
        return -1;
    }
}
