package app.phoneagent;

import android.os.SystemClock;

/**
 * The start of a spoken request, in milliseconds since the tap, in Pilot's log and so in every trace (Dec 31: the
 * part before the task started was missing from the traces, so the slow first words couldn't be split up).
 */
final class Timing {
    private Timing() {}
    private static long tapAt;
    private static final java.util.Set<String> once = new java.util.HashSet<String>();

    /** The tap (or side button) that starts listening. */
    static synchronized void tap(String how) {
        tapAt = SystemClock.elapsedRealtime();
        once.clear();
        AgentLog.add("Timing: " + how + " at 0 ms");
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST timing " + how + " at 0 ms");
    }

    static synchronized long sinceTap() { return tapAt == 0 ? -1 : SystemClock.elapsedRealtime() - tapAt; }

    static synchronized void mark(String what) {
        if (tapAt == 0) return;
        long ms = SystemClock.elapsedRealtime() - tapAt;
        AgentLog.add("Timing: " + what + " at " + ms + " ms after the tap");
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST timing " + what + " at " + ms + " ms");
    }

    /** Only the first time after a tap. */
    static synchronized void once(String what) {
        String key = what.contains(" (") ? what.substring(0, what.indexOf(" (")) : what;
        if (tapAt == 0 || !once.add(key)) return;
        mark(what);
    }
}
