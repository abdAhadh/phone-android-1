package app.phoneagent;

import android.content.Context;
import android.content.SharedPreferences;

/** Settings kept on the phone only. */
public final class Prefs {
    public static final String GEMINI = "gemini";
    /** The model name the app asks the server for; the server maps it to its gateway model. */
    public static final String[] GEMINI_MODELS = {"gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-3.1-flash-lite"};

    private Prefs() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("phone_agent", Context.MODE_PRIVATE);
    }

    // ---- Pilot's server (v0.3)
    public static String serverOverride(Context c) { return p(c).getString("server_url", ""); }
    public static void setServerOverride(Context c, String s) { p(c).edit().putString("server_url", s.trim()).putString("device_token", "").apply(); }
    public static String installId(Context c) { return p(c).getString("install_id", ""); }
    public static void setInstallId(Context c, String s) { p(c).edit().putString("install_id", s).apply(); }
    public static String deviceToken(Context c) { return p(c).getString("device_token", ""); }
    public static void setDeviceToken(Context c, String s) { p(c).edit().putString("device_token", s).apply(); }
    /** Comma-separated models the server last said it offers, or null if it hasn't been asked yet. */
    public static String serverModels(Context c, String provider) { return p(c).getString("srv_models_" + provider, null); }
    public static void setServerModels(Context c, String provider, String s) { p(c).edit().putString("srv_models_" + provider, s).apply(); }

    /** True if the server offers this model (or hasn't said yet). */
    private static boolean allowed(Context c, String model) {
        String l = serverModels(c, GEMINI);
        if (l == null) return true;
        for (String m : l.split(",")) if (m.trim().equals(model)) return true;
        return false;
    }

    /** The model to ask the server for: the first one it offers. */
    public static String modelId(Context c) {
        for (String m : GEMINI_MODELS) if (allowed(c, m)) return m;
        return GEMINI_MODELS[0];
    }

    public static boolean fast(Context c) { return p(c).getBoolean("fast", false); }

    // ---- Voice dot (v0.4)
    public static boolean voiceDot(Context c) { return p(c).getBoolean("voice_dot", true); }
    public static void setVoiceDot(Context c, boolean b) { p(c).edit().putBoolean("voice_dot", b).apply(); }
    /** Where the dot sits: x is 0 (left edge) or 1 (right edge), y is a fraction of the screen height. */
    public static float dotX(Context c) { return p(c).getFloat("dot_x", 1f); }
    public static float dotY(Context c) { return p(c).getFloat("dot_y", 0.74f); }
    public static void setDotPosition(Context c, float x, float y) { p(c).edit().putFloat("dot_x", x).putFloat("dot_y", y).apply(); }

    // ---- v0.5

    /** Pilot turned itself off for a payment app and isn't back on yet: the tile and side button lead to its switch. */
    public static boolean steppedAside(Context c) { return p(c).getBoolean("stepped_aside", false); }
    public static void setSteppedAside(Context c, boolean v) { p(c).edit().putBoolean("stepped_aside", v).apply(); }
    /** The notice has once offered the shortcut to someone who had none (it offers it the first time only). */
    public static boolean shortcutOffered(Context c) { return p(c).getBoolean("shortcut_offered", false); }
    public static void setShortcutOffered(Context c) { p(c).edit().putBoolean("shortcut_offered", true).apply(); }

    // ---- Test hooks (set only by TestReceiver): a gateway model for the server to use, and saving each AI step
    public static String serverModel(Context c) { return p(c).getString("server_model", ""); }
    public static void setServerModel(Context c, String v) { p(c).edit().putString("server_model", v == null ? "" : v.trim()).apply(); }
    /** First-run tutorial on the dot: 0 not started, 1 tap shown, 2 tried a request, 3 done. */
    public static int tutorial(Context c) { return p(c).getInt("tutorial", 0); }
    public static void setTutorial(Context c, int s) { p(c).edit().putInt("tutorial", s).apply(); }
    /** The home screen's summary of Pilot's notes, and which version of the notes it was written for. */
    public static String memSummary(Context c) { return p(c).getString("mem_summary", ""); }
    public static String memSummaryKey(Context c) { return p(c).getString("mem_summary_key", ""); }
    public static void setMemSummary(Context c, String key, String json) { p(c).edit().putString("mem_summary_key", key).putString("mem_summary", json).apply(); }
    /** The side button calls Pilot (set up by Pilot itself; off in Settings stops it). */
    public static boolean sideButton(Context c) { return p(c).getBoolean("side_on", AgentService.isAssistant(c)); }
    public static void setSideButton(Context c, boolean b) { p(c).edit().putBoolean("side_on", b).apply(); }
    /** Pilot offered once to set up the side button itself (after it says hi). */
    public static boolean sideOffered(Context c) { return p(c).getBoolean("side_offered", false); }
    public static void setSideOffered(Context c, boolean b) { p(c).edit().putBoolean("side_offered", b).apply(); }
    /** Realtime voice: a Live model hears the audio and opens the right app mid-sentence (falls back to the transcript). */
    /** Pilot turns itself off when a payment app opens, so the app takes the payment. */
    public static boolean offForPayments(Context c) { return p(c).getBoolean("off_for_payments", true); }
    public static boolean realtimeVoice(Context c) { return p(c).getBoolean("realtime_voice", true); }
    /** Start acting while the person is still speaking. */
    public static boolean earlyStart(Context c) { return p(c).getBoolean("early_start", true); }

    public static boolean dumpSteps(Context c) { return p(c).getBoolean("dump_steps", false); }
    public static void setDumpSteps(Context c, boolean b) { p(c).edit().putBoolean("dump_steps", b).apply(); }
    /** True once the person has finished the setup screens. */
    public static String setupStep(Context c) { return p(c).getString("setup_step", "Welcome"); }
    public static void setSetupStep(Context c, String v) { p(c).edit().putString("setup_step", v).apply(); }
    public static boolean setupDone(Context c) { return p(c).getBoolean("setup_done", false); }
    /** v0.11: the ears (one voice AI that hears every request) are on. Tests turn them off to check the fallback. */
    public static boolean ears(Context c) { return p(c).getBoolean("ears", true); }
    public static void setEars(Context c, boolean on) { p(c).edit().putBoolean("ears", on).apply(); }
    /** Pilot asked once for permission to show notices (Android 13 and later). */
    public static boolean askedNotices(Context c) { return p(c).getBoolean("asked_notices", false); }
    public static void setAskedNotices(Context c) { p(c).edit().putBoolean("asked_notices", true).apply(); }
    public static void setSetupDone(Context c, boolean b) {
        p(c).edit().putBoolean("setup_done", b).apply();
        AgentService s = AgentService.get();
        if (b && s != null) s.setupFinished();   // the dot shows its first-run tutorial now
    }
}
