package app.phoneagent;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Test builds only: logs when the main thread is busy for more than 300 ms, with where it was, so a late word in the
 * bubble or a slow tap can be traced to what held it up (Dec 31: words reached the bubble up to 1 s after Gemini sent them).
 */
final class MainWatch {
    private MainWatch() { }
    private static volatile boolean running;

    static void start() {
        if (running) return;   // called only from the test build's TestReceiver
        running = true;
        final Handler main = new Handler(Looper.getMainLooper());
        final Thread mainThread = Looper.getMainLooper().getThread();
        new Thread("pa-mainwatch") {
            @Override public void run() {
                final long[] answered = { SystemClock.uptimeMillis() };
                while (running) {
                    final long sent = SystemClock.uptimeMillis();
                    main.post(new Runnable() { @Override public void run() { answered[0] = SystemClock.uptimeMillis(); } });
                    try { Thread.sleep(300); } catch (InterruptedException e) { return; }
                    if (answered[0] < sent) {
                        StringBuilder where = new StringBuilder();
                        int n = 0;
                        for (StackTraceElement e : mainThread.getStackTrace()) {
                            if (n++ >= 8) break;
                            where.append(e.getClassName().replace("app.phoneagent.", "")).append('.').append(e.getMethodName())
                                    .append(':').append(e.getLineNumber()).append(" < ");
                        }
                        long busy = SystemClock.uptimeMillis() - sent;
                        // Wait for it to answer, so one long block is logged once.
                        while (running && answered[0] < sent) { try { Thread.sleep(50); } catch (InterruptedException e) { return; } }
                        android.util.Log.i("PhoneAgent", "TEST main thread busy " + (SystemClock.uptimeMillis() - sent) + " ms (at " + busy + " ms: " + where + ")");
                    }
                }
            }
        }.start();
    }
}
