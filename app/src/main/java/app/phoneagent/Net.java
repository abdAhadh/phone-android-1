package app.phoneagent;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/** Whether the phone has a working internet connection, and waiting for it to come back. */
final class Net {
    private Net() { }

    static boolean online(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
            return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Exception e) {
            return true;   // can't tell: let the caller try
        }
    }

    /** Waits until online or maxMs passes, or stillWanted says stop. Returns the ms waited, or -1 if still offline. */
    static long waitOnline(Context ctx, long maxMs, java.util.function.BooleanSupplier stillWanted) {
        long t0 = System.currentTimeMillis(), end = t0 + Math.max(0, maxMs);
        boolean wasOff = false;
        while (true) {
            if (online(ctx)) {
                // Just back: a moment for the link to settle, so the next try doesn't hit a half-ready connection.
                if (wasOff) AgentService.sleep(800);
                return System.currentTimeMillis() - t0;
            }
            wasOff = true;
            if (System.currentTimeMillis() >= end || (stillWanted != null && !stillWanted.getAsBoolean())) return -1;
            AgentService.sleep(250);
        }
    }
}
