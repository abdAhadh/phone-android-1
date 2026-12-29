package app.phoneagent;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CountDownLatch;

/**
 * The one owner of whether Pilot's own windows (the dot, the bubble and the guide circle) are on screen and touchable.
 * Only a screenshot hides them, for as short as possible. Pilot's own taps and swipes leave them on screen and let
 * the touch pass through. Both use counters, so overlapping callers can't bring them back too early or leave them
 * hidden. Callers on any thread; the windows are changed on the main thread.
 */
final class Overlays {
    private final Handler main = new Handler(Looper.getMainLooper());
    private VoiceDot dot;
    private ChatPanel chat;
    private GuideOverlay guide;
    private int hideCount, passCount;   // main thread only
    private long hiddenAt;
    /** Pilot's own gesture is under way: a touch that still reaches the dot is Pilot's, not the person's. */
    volatile boolean passing;
    // Pilot's own gesture, in uptime ms: a touch that starts in this window is Pilot's, never the person's.
    private volatile long selfStart = -1, selfEnd = -1;
    void selfGestureStarts() { selfStart = android.os.SystemClock.uptimeMillis(); selfEnd = -1; }
    void selfGestureEnds() { selfEnd = android.os.SystemClock.uptimeMillis(); }
    /** True if a touch that went down at this time came from Pilot's own tap or swipe. */
    boolean selfTouch(long downTime) {
        long s0 = selfStart, e0 = selfEnd;
        if (s0 < 0 || downTime < s0 - 50) return false;
        return e0 < 0 || downTime <= e0 + 300;
    }

    /** Main thread: a window was made (or removed, with null); it starts in the current state. */
    void attach(VoiceDot d, ChatPanel c, GuideOverlay g) {
        dot = d; chat = c; guide = g;
        apply();
    }

    boolean hidden() { return hideCount > 0; }

    // Where the dot and the bubble are on the screen (any thread reads them).
    private volatile android.graphics.Rect dotRect, bubbleRect;
    void setDotRect(android.graphics.Rect r) { dotRect = r == null ? null : new android.graphics.Rect(r); }
    void setBubbleRect(android.graphics.Rect r) { bubbleRect = r == null ? null : new android.graphics.Rect(r); }

    /** True if a touch at this point would land on the dot or the bubble. */
    boolean covers(int x, int y) {
        android.graphics.Rect d = dotRect, b = bubbleRect;
        return (d != null && d.contains(x, y)) || (b != null && b.contains(x, y));
    }

    private void apply() {
        boolean h = hideCount > 0, p = passCount > 0 || h;
        try {
            if (chat != null) { chat.setHidden(h); chat.setPassThrough(p); }
            if (guide != null) guide.setHidden(h);
            if (dot != null) { dot.setHidden(h); dot.setPassThrough(p); }
        } catch (Exception ignored) { }
    }

    /** For a screenshot: hides the windows and waits until two frames are drawn without them. */
    void hideForScreenshot() {
        final CountDownLatch done = new CountDownLatch(1);
        // At the front of the main thread's queue: animations waiting there don't delay the hide (or the show).
        main.postAtFrontOfQueue(new Runnable() {
            @Override public void run() {
                if (hideCount++ == 0) { hiddenAt = System.currentTimeMillis(); apply(); }
                // Window alpha needs no redraw: one frame later the screen is composed without the dot and bubble.
                android.view.Choreographer.getInstance().postFrameCallback(new android.view.Choreographer.FrameCallback() {
                    @Override public void doFrame(long t) { done.countDown(); }
                });
            }
        });
        AgentService.await(done, 1000);
        AgentService.sleep(32);
    }

    /** The screenshot is taken: the windows come back (once every caller is done). */
    void showAfterScreenshot() {
        final long asked = System.currentTimeMillis();
        main.postAtFrontOfQueue(new Runnable() {
            @Override public void run() {
                if (hideCount == 0) return;
                if (--hideCount == 0) {
                    apply();
                    if (Tests.on()) {
                        long now = System.currentTimeMillis();
                        android.util.Log.i("PhoneAgent", "TEST overlays hidden for " + (now - hiddenAt) + " ms");
                        android.util.Log.i("PhoneAgent", "TEST overlays back " + (now - asked) + " ms after the screenshot");
                    }
                }
            }
        });
    }

    /** For Pilot's own taps and swipes: the windows stay on screen, and touches go through them. */
    void passThroughOn() {
        final CountDownLatch done = new CountDownLatch(1);
        main.postAtFrontOfQueue(new Runnable() {
            @Override public void run() {
                if (passCount++ == 0) apply();
                passing = true;
                if (Tests.on())
                    android.util.Log.i("PhoneAgent", "TEST gesture with the dot " + (dot != null && dot.hiddenNow() ? "hidden" : "on screen"));
                // Two drawn frames, so the window manager has the new touch flags before the gesture starts.
                android.view.Choreographer.getInstance().postFrameCallback(new android.view.Choreographer.FrameCallback() {
                    @Override public void doFrame(long t) {
                        android.view.Choreographer.getInstance().postFrameCallback(new android.view.Choreographer.FrameCallback() {
                            @Override public void doFrame(long t2) { done.countDown(); }
                        });
                    }
                });
            }
        });
        AgentService.await(done, 1000);
        AgentService.sleep(16);
    }

    void passThroughOff() {
        main.post(new Runnable() {
            @Override public void run() { if (passCount > 0 && --passCount == 0) { apply(); passing = false; } }
        });
    }
}
