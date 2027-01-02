package app.phoneagent;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;


import org.json.JSONArray;

import app.phoneagent.VoiceRules.Mode;
import app.phoneagent.VoiceRules.State;

/**
 * The floating voice dot. Hold it to talk: the words show up live in a chat bubble beside it. Let go and
 * the bubble goes, the dot spins while the task starts, then keeps spinning while the agent works (tap it
 * to stop). Drag it to move it; it settles against the nearest side of the screen.
 * Speech-to-text is Gemini live transcription through Pilot's server. The states and what a tap does in each are
 * in {@link VoiceRules}.
 */
final class VoiceDot {

    private static final long HOLD_MS = 300;          // press this long (without moving) and the dot lifts to be dragged
    private static final long FINAL_WAIT_MS = 2500;    // after release, wait this long at most for the last words

    private final AgentService svc;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int touchSlop;

    private DotView dot;
    private WindowManager.LayoutParams dotLp;
    private boolean hidden;

    private State state = State.IDLE;
    private LiveTranscriber live;
    private volatile boolean micOn;
    private volatile int micPeak;
    private volatile boolean micSilenced;
    private JSONArray vocab;
    private boolean holding, delivered;
    private final StringBuilder committed = new StringBuilder();
    private volatile String partial = "";
    private long downAt;
    private float downX, downY;
    private int startX, startY;
    private boolean dragging;
    private int listenSession = 0;
    // Early start: the run that began from the words so far, while the dot is still held.
    private Agent early;
    private boolean earlyAllowed;
    private String lastWords = "";
    private long lastWordsAt;
    /** How the current listening started: hold, tap to talk (stays on until the next tap) or side button (ends after a pause). */
    private volatile Mode mode = Mode.NONE;
    private long stickySince, stickyLastSpeech;
    private static final long STICKY_IDLE_MS = 120000;   // nobody spoke for 2 minutes: stop listening
    private static final String GREETING = "Hey, how can I help you?";
    static final String VOICE_DOWN = "I can't hear you right now because my voice connection isn't working. Tap me to try again.";
    /** Test hook: the next n listens are refused, as Gemini refused them on Dec 31 (a quota). */
    static volatile int testRefuse;
    private volatile long lastLoudAt, wordsChangedAt;
    private volatile String lastSeg = "";
    private int noiseFloor = 600;   // the room's loudness (mic thread only)
    private int loudest;            // the loudest speech this listening session (mic thread only)
    private volatile boolean heardSpeech;
    private volatile int lastPeak;
    private volatile boolean endPosted;
    // Drag to the close target to hide the dot.
    private CloseTarget closeTarget;
    private boolean tempShown;

    VoiceDot(AgentService svc, WindowManager wm) {
        this.svc = svc;
        this.wm = wm;
        this.touchSlop = ViewConfiguration.get(svc).getScaledTouchSlop();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.getResources().getDisplayMetrics());
    }

    private DisplayMetrics screen() { return Screen.real(svc, wm); }

    // ------------------------------------------------------------------ show / hide

    void show() {
        if (dot != null) return;
        dot = new DotView(svc);
        screenHeld = false;
        int size = dp(76);
        dotLp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        dotLp.gravity = Gravity.TOP | Gravity.LEFT;
        DisplayMetrics dm = screen();
        lastW = dm.widthPixels; lastH = dm.heightPixels;
        float fx = Prefs.dotX(svc), fy = Prefs.dotY(svc);
        dotLp.x = fx < 0.5f ? -dp(4) : dm.widthPixels - size + dp(4);
        dotLp.y = clampY((int) (fy * dm.heightPixels) - size / 2, dm);
        dot.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) { return onDotTouch(e); }
        });
        try { wm.addView(dot, dotLp); } catch (Exception e) {
            AgentLog.add("Could not show the voice dot: " + e.getMessage());
            dot = null;
            return;
        }
        shownLook = null; showLook();
        final DotView launched = dot;
        dot.post(new Runnable() { @Override public void run() { if (dot == launched) launched.playLaunch(); } });
        reportPosition();
        updateGaze("shown");
        watchDisplay(true);
        logVoice();
        maybeTutorial();
        if (useLive()) { warmUp("dot shown"); keepWarm(); }
        LiveTranscriber.warmLost = new Runnable() { @Override public void run() { if (dot != null && inWarmWindow()) rewarmSoon(); } };
        watchScreen(true);
    }

    /**
     * Keeps the voice connections (the transcriber and realtime voice) open and ready, so a tap never waits for one
     * (Dec 31 traces: 6 to 7 s to the first words after a stop or an idle phone). They are kept while the screen is on
     * and the dot was used, or the screen came on, in the last 5 minutes (closed after that and when the screen goes
     * off); each is replaced before it is 4 minutes
     * old. An open connection costs nothing while no audio is sent; each new one is one token from Pilot's server.
     */
    private long lastUsedAt = SystemClock.elapsedRealtime(), screenOnAt = SystemClock.elapsedRealtime();
    /**
     * How long the two voice connections are kept ready after the screen comes on or Pilot is used. Each one counts
     * as an open Gemini voice session against the key's limit while it waits, so not for long (it was 20 minutes; with
     * many phones that would use up the limit on sessions open at once).
     */
    static final long WARM_WINDOW_MS = 5 * 60 * 1000L;
    private boolean inWarmWindow() {
        long now = SystemClock.elapsedRealtime();   // counts while the phone sleeps (uptimeMillis doesn't)
        return now - Math.max(lastUsedAt, screenOnAt) < WARM_WINDOW_MS && screenOn();
    }
    private boolean screenOn() {
        android.os.PowerManager pm = (android.os.PowerManager) svc.getSystemService(android.content.Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }
    static int warmUps;   // for the cost report: connections opened ahead of time since the app started
    /**
     * A warm connection closed: another is opened, but with growing gaps when they keep closing (on Dec 31 a quota
     * error closed each one at once and they were reopened every second), and not at all after four in a row until
     * the next tap or screen on.
     */
    private int lostInARow;
    private long lastRewarmAt, lastLostAt;
    private final Runnable rewarm = new Runnable() { @Override public void run() { if (dot != null && inWarmWindow()) warmUp("warm connection was closed", false); } };
    private void rewarmSoon() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastLostAt < 2000) return;   // the transcriber and the realtime one close together: one loss
        lastLostAt = now;
        lostInARow = now - lastRewarmAt < 30000 ? lostInARow + 1 : 0;
        if (lostInARow >= 4) { AgentLog.add("Voice: the warm connections keep closing; not reopening them until you next use pilot"); main.removeCallbacks(rewarm); return; }
        long delay = lostInARow == 0 ? 0 : 5000L * (long) Math.pow(3, lostInARow - 1);
        lastRewarmAt = now + delay;
        main.removeCallbacks(rewarm);
        main.postDelayed(rewarm, delay);
    }
    private void warmUp(String why) { warmUp(why, true); }
    private void warmUp(String why, boolean fresh) {
        if (fresh) lostInARow = 0;
        if (dot == null || !useLive()) return;
        warmUps++;
        AgentLog.add("Voice: keeping the connections ready (" + why + ")");
        LiveTranscriber.prewarm(svc, vocabulary());
        RealtimeEars.prefetch(svc);
        RealtimeEars.prewarm(svc);
    }
    private final Runnable warmTick = new Runnable() {
        @Override public void run() {
            main.removeCallbacks(this);
            if (dot == null || !useLive()) return;
            if (!inWarmWindow()) { closeWarm("not used for a while"); return; }
            LiveTranscriber.prewarm(svc, vocabulary());   // no-ops while the warm ones are fresh
            RealtimeEars.prewarm(svc);
            main.postDelayed(this, 60 * 1000L);
        }
    };
    private void closeWarm(String why) {
        main.removeCallbacks(rewarm);
        LiveTranscriber.closeWarm();
        RealtimeEars.closeWarm();
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST warm connections closed: " + why);
    }
    private void keepWarm() { main.removeCallbacks(warmTick); main.postDelayed(warmTick, 60 * 1000L); }

    /** The screen coming on (or the phone unlocked) gets the connections ready before the first tap. */
    private android.content.BroadcastReceiver screenWatch;
    private void watchScreen(boolean on) {
        if (screenWatch != null) { try { svc.unregisterReceiver(screenWatch); } catch (Exception ignored) { } screenWatch = null; }
        if (!on) return;
        screenWatch = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, android.content.Intent i) {
                if (android.content.Intent.ACTION_SCREEN_OFF.equals(i.getAction())) { if (state != State.LISTENING) closeWarm("screen off"); return; }
                screenOnAt = SystemClock.elapsedRealtime();
                if (dot != null && useLive()) { warmUp(android.content.Intent.ACTION_USER_PRESENT.equals(i.getAction()) ? "unlocked" : "screen on"); keepWarm(); }
            }
        };
        android.content.IntentFilter f = new android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON);
        f.addAction(android.content.Intent.ACTION_USER_PRESENT);
        f.addAction(android.content.Intent.ACTION_SCREEN_OFF);
        try { svc.registerReceiver(screenWatch, f); } catch (Exception e) { screenWatch = null; }
    }

    /** Gemini's live transcription through Pilot's server (the only voice engine). */
    private boolean useLive() { return Server.configured(svc); }

    /** App names help the transcription spell them right ("Swiggy", "Hinge"). */
    private JSONArray vocabulary() {
        if (vocab != null) return vocab;
        JSONArray a = new JSONArray();
        // No app names go to the transcriber any more (Jan 1 traces): only the first 100 fit, alphabetically, so on a
        // phone with many apps "Swish" was missing and was heard as "Swiggy"; and once, with little said, it wrote the
        // list itself out as if the user had said it. The AIs that choose the app get the whole list instead, and the
        // one that hears the audio itself matches the name it hears against it.
        vocab = a;
        return a;
    }

    void remove() {
        cancelListening();
        hideBubble();
        hideCloseTarget();
        watchDisplay(false);
        watchScreen(false);
        LiveTranscriber.warmLost = null;
        if (dot != null) { try { wm.removeView(dot); } catch (Exception ignored) { } dot = null; }
        screenHeld = false;
        svc.dotGone();
    }

    boolean showing() { return dot != null; }

    private void reportPosition() {
        if (dot == null) return;
        int size = dp(76);
        svc.dotMoved(new android.graphics.Rect(dotLp.x, dotLp.y, dotLp.x + size, dotLp.y + size));
        if (Tests.on()) {
            long now = SystemClock.uptimeMillis();
            if (now - lastPosLog > 250) { lastPosLog = now; android.util.Log.i("PhoneAgent", "TEST dot at " + (dotLp.x + size / 2) + "," + (dotLp.y + size / 2)); }
        }
    }
    private long lastPosLog;

    /** Test hook: where the dot's centre is now. */
    void logPosition() {
        if (dot == null) { android.util.Log.i("PhoneAgent", "TEST dot not shown"); return; }
        int size = dp(76);
        android.util.Log.i("PhoneAgent", "TEST dot at " + (dotLp.x + size / 2) + "," + (dotLp.y + size / 2));
    }

    /** Shows the dot for this conversation only (it was hidden, and the side button called Pilot). */
    void showTemporarily() { if (dot == null) { tempShown = true; show(); } }

    /** The conversation ended: a dot shown only for it goes away again. */
    void onSessionEnded() { if (tempShown && !Prefs.voiceDot(svc)) { tempShown = false; remove(); } }

    /** During Pilot's own taps and swipes: touches go through the dot, but it stays on screen. */
    void setPassThrough(boolean on) {
        if (dot == null) return;
        int f = dotLp.flags;
        if (on || hidden) f |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else f &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (f == dotLp.flags) return;   // unchanged: no window update
        dotLp.flags = f;
        try { wm.updateViewLayout(dot, dotLp); } catch (Exception ignored) { }
    }

    /** Test check: the dot exists but is hidden right now. */
    boolean hiddenNow() { return dot != null && dotLp.alpha == 0f; }

    /** Hides the dot and bubble (for screenshots) and lets touches pass through. Main thread only. */
    void setHidden(boolean h) {
        hidden = h;
        if (dot != null) {
            int f = dotLp.flags;
            if (h) f |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            else f &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            float a = h ? 0f : 1f;
            if (f == dotLp.flags && dotLp.alpha == a) return;   // unchanged: no window update
            dotLp.flags = f;
            dotLp.alpha = a;   // window alpha: hidden in the next frame with no redraw (see ChatPanel.setHidden)
            try { wm.updateViewLayout(dot, dotLp); } catch (Exception ignored) { }
        }
    }

    /** Called by the service when a task starts or ends. Main thread only. */
    /** Guide mode waits on the person: the dot shows the plane with a slow pulse, not the working spinner. */
    void setYourTurn(boolean on) { if (dot != null) dot.setYourTurn(on); }

    // ------------------------------------------------------------------ where pilot glances (Gaze)

    private Gaze.Zone zone;
    private int lastW, lastH;

    /** Where pilot may glance from where the dot is now. Worked out once it has settled, never during a drag. */
    private void updateGaze(String why) {
        if (dot == null) return;
        Rect a = visibleArea();
        int size = dp(76);
        float cx = dotLp.x + size / 2f, cy = dotLp.y + size / 2f;
        zone = Gaze.zone(cx, cy, a.left, a.top, a.right, a.bottom, zone);
        int looks = Gaze.looks(zone);
        dot.setLooks(looks);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST gaze " + why + ": dot at " + (int) cx + "," + (int) cy + " in "
                + a.left + "," + a.top + "," + a.right + "," + a.bottom + " zone " + zone + " looks " + Gaze.names(looks));
    }

    /** The screen less the status and navigation bars and the camera cutout. */
    private Rect visibleArea() {
        DisplayMetrics dm = screen();
        Rect r = new Rect(0, 0, dm.widthPixels, dm.heightPixels);
        try {
            android.view.WindowMetrics m = wm.getCurrentWindowMetrics();
            android.graphics.Insets in = m.getWindowInsets().getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            Rect b = m.getBounds();
            // The service's window metrics can stay portrait after a turn (see Screen): then the whole screen is used.
            if ((b.width() > b.height()) == (dm.widthPixels > dm.heightPixels)) r.set(b.left + in.left, b.top + in.top, b.right - in.right, b.bottom - in.bottom);
        } catch (Exception ignored) { }
        return r;
    }

    /** Rotation, fold and unfold come as display changes (the service's own configuration call didn't come on the emulator). */
    private android.hardware.display.DisplayManager.DisplayListener displayWatch;
    private void watchDisplay(boolean on) {
        android.hardware.display.DisplayManager dmgr = (android.hardware.display.DisplayManager) svc.getSystemService(android.content.Context.DISPLAY_SERVICE);
        if (dmgr == null) return;
        if (displayWatch != null) { dmgr.unregisterDisplayListener(displayWatch); displayWatch = null; }
        if (!on) return;
        displayWatch = new android.hardware.display.DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) { }
            @Override public void onDisplayRemoved(int id) { }
            @Override public void onDisplayChanged(int id) {
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST display changed " + id);
                // The turn takes a moment to reach the windows: look a few times.
                main.removeCallbacks(screenChanged);
                main.postDelayed(screenChanged, 300);
                main.postDelayed(screenChanged, 1200);
                main.postDelayed(screenChanged, 2500);
            }
        };
        dmgr.registerDisplayListener(displayWatch, main);
    }
    private final Runnable screenChanged = new Runnable() { @Override public void run() { Screen.refresh(svc, wm); onScreenChanged(); } };

    /** The screen changed (rotation, fold, unfold, size): the dot keeps its side and height, and its glances follow. */
    void onScreenChanged() {
        if (dot == null || dragging || settleFrame != null) {
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST screen change put off: " + (dot == null ? "no dot" : dragging ? "dragging" : "settling"));
            if (dot != null) { main.removeCallbacks(screenChanged); main.postDelayed(screenChanged, 500); }
            return;
        }
        DisplayMetrics dm = screen();
        if (dm.widthPixels == lastW && dm.heightPixels == lastH) return;
        lastW = dm.widthPixels; lastH = dm.heightPixels;
        int size = dp(76);
        float fx = Prefs.dotX(svc), fy = Prefs.dotY(svc);
        dotLp.x = fx < 0.5f ? -dp(4) : dm.widthPixels - size + dp(4);
        dotLp.y = clampY((int) (fy * dm.heightPixels) - size / 2, dm);
        try { wm.updateViewLayout(dot, dotLp); } catch (Exception ignored) { }
        reportPosition();
        zone = null;
        updateGaze("screen changed to " + dm.widthPixels + "x" + dm.heightPixels);
    }

    /** Test hook: a blink or a glance now, and where pilot may look from here. */
    void testGlance(boolean glance) {
        if (dot == null) return;
        int size = dp(76);
        android.util.Log.i("PhoneAgent", "TEST gaze now: dot at " + (dotLp.x + size / 2) + "," + (dotLp.y + size / 2) + " zone " + zone
                + " looks " + (zone == null ? "?" : Gaze.names(Gaze.looks(zone))));
        dot.testIdleMove(glance);
    }

    /** Test hook: the face in one look, for the cost checks. */
    void testLook(String look) {
        if (dot == null) return;
        dot.setState("working".equals(look) ? State.WORKING : "listening".equals(look) ? State.LISTENING : State.IDLE);
        if ("done".equals(look)) dot.playDone();
        android.util.Log.i("PhoneAgent", "TEST face look " + look);
    }

    /** A task finished well: pilot's face plays its done piece once. */
    void onTaskDone() { if (dot != null) dot.playDone(); }

    void onTaskRunning(boolean running) {
        taskOn = running;
        // While tap to talk listens, the dot stays in listening (the bubble shows the task working).
        if (state == State.LISTENING) { showLook(); return; }
        if (running) setState(State.WORKING);
        else if (state == State.WORKING || state == State.THINKING) setState(State.IDLE);
    }

    private long lastWarm = -100000;
    private State shownLook;
    private boolean taskOn, screenHeld;
    /**
     * While pilot listens or works, the phone must not lock (Jan 1, Galaxy Fold: it locked while he was still talking).
     * The dot's own window keeps the screen on, so the hold ends by itself if Pilot stops or crashes (the window goes
     * with it), and it is let go the moment pilot is idle again: the phone's own timeout counts from then.
     */
    private void keepScreenOn(boolean on) {
        if (dot == null || dotLp == null || on == screenHeld) return;
        screenHeld = on;
        if (on) dotLp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        else dotLp.flags &= ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        try { wm.updateViewLayout(dot, dotLp); } catch (Exception ignored) { }
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST screen kept on: " + on);
    }
    private void setState(State s) {
        state = s;
        showLook();
    }
    /**
     * What the dot looks like. While a task runs, tap to talk listens between requests; with no words heard yet the
     * dot keeps its working look, so it doesn't switch back and forth every few seconds (it looked like flicker).
     */
    private void showLook() {
        keepScreenOn(state == State.LISTENING || state == State.WORKING || state == State.THINKING || taskOn);
        State look = state;
        if (state == State.LISTENING && svc.isRunning() && segment(partial).isEmpty()) look = State.WORKING;
        if (dot != null && look != shownLook) { shownLook = look; dot.setState(look); }
    }

    // ------------------------------------------------------------------ touch

    /** Held without moving: the dot lifts, ready to drag, and the bubble moves with it (holding never listens). */
    private boolean lifted;
    private final Runnable liftForDrag = new Runnable() {
        @Override public void run() {
            if (dragging || dot == null) return;
            lifted = true;
            dot.setPressedLook(false);
            dot.setLifted(true);
            dot.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            svc.dotDragging(true);
        }
    };

    private boolean onDotTouch(MotionEvent e) {
        // A touch during Pilot's own tap or swipe is Pilot's, never the person's (it must not stop the task).
        // (The window can still get the touch for a moment after it is made untouchable, so the touch's own start
        // time decides.)
        if (svc.overlays.passing || svc.overlays.selfTouch(e.getDownTime())) {
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST dot ignored a touch during Pilot's own gesture");
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                grabbedWhileSettling = settleFrame != null;
                stopSettle();   // grabbed again while it was settling: it stays under the finger
                if (velocity != null) velocity.recycle();
                velocity = VelocityTracker.obtain();
                velocity.addMovement(e);
                downAt = SystemClock.uptimeMillis();
                downX = e.getRawX();
                downY = e.getRawY();
                startX = dotLp.x;
                startY = dotLp.y;
                dragging = false;
                lifted = false;
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST dot touched in state " + state);
                main.postDelayed(liftForDrag, HOLD_MS);
                dot.setPressedLook(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (velocity != null) velocity.addMovement(e);
                float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                if (!dragging && Math.hypot(dx, dy) > touchSlop * 1.5) {
                    // Dragging moves the dot and nothing else: listening and the task carry on.
                    dragging = true;
                    main.removeCallbacks(liftForDrag);
                    dot.setPressedLook(false);
                    dot.setLifted(true);
                    showCloseTarget();
                    if (!lifted) svc.dotDragging(true);
                    lifted = true;
                }
                if (dragging) {
                    dotLp.x = startX + (int) dx;
                    dotLp.y = clampY(startY + (int) dy, screen());
                    try { wm.updateViewLayout(dot, dotLp); } catch (Exception ignored) { }
                    reportPosition();
                    if (closeTarget != null) closeTarget.setHot(overClose(e.getRawX(), e.getRawY()));
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                main.removeCallbacks(liftForDrag);
                dot.setPressedLook(false);
                dot.setLifted(false);
                // (dragging used to stay true after the drop until the next touch, so a turn or fold after any drag
                // was ignored: the glances kept the old screen's sides.)
                boolean wasDragging = dragging;
                dragging = false;
                if (wasDragging) {
                    boolean close = overClose(e.getRawX(), e.getRawY());
                    hideCloseTarget();
                    if (close) { closeDot(); return true; }
                    float vx = 0f;
                    if (velocity != null) { velocity.addMovement(e); velocity.computeCurrentVelocity(1000); vx = velocity.getXVelocity(); }
                    snapToEdge(vx);   // the bubble comes back once the dot has settled
                    return true;
                }
                // Caught while it was settling and let go without a drag: it finishes going to its side.
                if (grabbedWhileSettling) { snapToEdge(0f); return true; }
                if (lifted) { svc.dotDragging(false); return true; }   // held and let go in place
                if (e.getActionMasked() == MotionEvent.ACTION_UP) onTap();
                return true;
        }
        return false;
    }

    /** A short tap: what it does depends on the state (see VoiceRules). */
    private void onTap() {
        VoiceRules.Tap t = VoiceRules.onTap(state, mode, svc.waitingOnUser());
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST dot tap in " + state + "/" + mode + ": " + t);
        switch (t) {
            case START_TAP_TALK:
                // A tap starts listening, and it stays on until the next tap (hold-to-talk still works too).
                AgentLog.add("Dot tapped: listening until you tap again");
                startSticky();
                break;
            case STOP_TAP_TALK:
                // "Press the icon again and pause the agent": listening stops, and so does a task that's running.
                if (svc.isRunning() && !svc.waitingOnUser()) {
                    AgentLog.add("Voice: you tapped the dot, so I stopped listening and stopped the task");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST tap to talk off");
                    svc.chatPlaceholder(null);
                    cancelListening(); svc.stopByUser(); hideBubble(); break;
                }
                stopSticky();
                break;
            case STOP_LISTENING: release(); break;
            case ANSWER:
                // A question or Allow is showing: listen for the answer (it ends after a pause), don't stop the task.
                AgentLog.add("Dot tapped during a question: listening for your answer");
                startHandsFree();
                break;
            case STOP_TASK:
                dot.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                svc.stopByUser();
                setState(State.IDLE);
                break;
            default: break;
        }
    }

    private int clampY(int y, DisplayMetrics dm) {
        return Math.max(dp(24), Math.min(dm.heightPixels - dp(76) - dp(24), y));
    }

    private VelocityTracker velocity;
    private boolean grabbedWhileSettling;
    private Choreographer.FrameCallback settleFrame;

    /**
     * Let go after a drag: the dot springs to the nearer side (a quick flick carries it to the side it was thrown
     * toward), keeping the finger's speed, with no bounce at the wall. When it rests, the bubble comes back (Motion).
     */
    private void snapToEdge(float vx) {
        final DisplayMetrics dm = screen();
        final int size = dp(76);
        stopSettle();
        boolean right = Motion.toRight(dotLp.x + size / 2f, vx, dm.widthPixels);
        final boolean left = !right;
        final int to = left ? -dp(4) : dm.widthPixels - size + dp(4);
        final Motion.Spring sp = new Motion.Spring(dotLp.x, vx, to);
        final long[] last = { System.nanoTime() };
        // The phone's animation speed setting applies here too (0: it lands at once).
        final float pace = android.provider.Settings.Global.getFloat(svc.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        Prefs.setDotPosition(svc, left ? 0f : 1f, (dotLp.y + size / 2f) / dm.heightPixels);
        settleFrame = new Choreographer.FrameCallback() {
            @Override public void doFrame(long now) {
                if (dot == null) { settleFrame = null; return; }
                float dt = Math.min(.05f, Math.max(.001f, (now - last[0]) / 1e9f));
                last[0] = now;
                if (pace > 0f) sp.step(dt / pace);
                boolean done = pace <= 0f || sp.done();
                dotLp.x = done ? to : Math.round(sp.x);
                try { wm.updateViewLayout(dot, dotLp); } catch (Exception ignored) { }
                reportPosition();
                if (done) { settleFrame = null; updateGaze("settled"); svc.dotDragging(false); return; }
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        Choreographer.getInstance().postFrameCallback(settleFrame);
    }

    private void stopSettle() {
        if (settleFrame != null) { Choreographer.getInstance().removeFrameCallback(settleFrame); settleFrame = null; }
    }

    // ------------------------------------------------------------------ drag to close

    private void showCloseTarget() {
        if (closeTarget == null) closeTarget = new CloseTarget(svc, wm);
        closeTarget.show();
    }

    private void hideCloseTarget() { if (closeTarget != null) closeTarget.hide(); }

    /** True when the finger is over the close target (bottom centre, three quarters down the screen). */
    private boolean overClose(float x, float y) {
        DisplayMetrics dm = screen();
        return Math.hypot(x - dm.widthPixels / 2f, y - dm.heightPixels * 0.75f) < dp(64);
    }

    private void closeDot() {
        AgentLog.add("Voice dot hidden (dragged to close)");
        dot.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        if (svc.isRunning()) svc.stopByUser();
        Prefs.setVoiceDot(svc, false);
        tempShown = false;
        remove();
        // A short system toast, not the bubble: the bubble goes away with the dot.
        android.widget.Toast.makeText(svc, "i'm hidden now. open my app or press the side button to bring me back.",
                android.widget.Toast.LENGTH_SHORT).show();
    }



    // ------------------------------------------------------------------ listening

    private boolean micAllowed() {
        return svc.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void logVoice() {
        AgentLog.add("Voice dot on. Microphone " + (micAllowed() ? "allowed." : "not allowed yet."));
    }

    private void startListening(Mode m) {
        Timing.tap("listening starts (" + m + ")");
        earlyAllowed = Prefs.earlyStart(svc);   // a request starts mid-sentence whenever no task is running
        early = null;
        // A request is about to come: open the connection to Pilot's server now, so the first AI step doesn't wait for it.
        if (SystemClock.uptimeMillis() - lastWarm > 20000) { lastWarm = SystemClock.uptimeMillis(); Server.warm(svc); }
        lastWords = "";
        heardSpeech = false;
        lastLoudAt = SystemClock.uptimeMillis();
        if (!micAllowed()) {
            flash("I need the microphone first. I'm opening my app…", 2500);
            Intent i = new Intent(svc, MainActivity.class).putExtra(MainActivity.EXTRA_ASK_MIC, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { svc.startActivity(i); } catch (Exception ignored) { }
            return;
        }
        Server.warm(svc);
        if (!useLive()) {
            AgentLog.add("Voice: Gemini voice is off");
            flash(VOICE_DOWN, 3500);
            return;
        }
        // A tap always tries again at once, however recently voice was refused.
        mode = m;
        startLive();
    }

    private String spoken() {
        String c = committed.toString().trim(), p = partial.trim();
        return (c + (c.isEmpty() || p.isEmpty() ? "" : " ") + p).trim();
    }

    // ------------------------------------------------------------------ live transcription (Gemini)

    private void startLive() {
        sentSoFar = "";
        holding = true;
        delivered = false;
        committed.setLength(0);
        partial = "";
        final int session = ++listenSession;
        if (testRefuse > 0) {
            testRefuse--;
            main.postDelayed(new Runnable() { @Override public void run() {
                if (session != listenSession) return;
                LiveTranscriber l = live; if (l != null) l.cancel();
                liveDone("", "Voice stopped: You exceeded your current quota (test)");
            } }, 800);
        }
        setState(State.LISTENING);
        dot.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        showBubble("", true);
        AgentLog.add("Voice: listening (Gemini live transcription)");
        earsAnswered = false;
        svc.earsListen(svc.foregroundPackage());
        live = newLive(session);
        live.start();
        startMic(session);
        lastUsedAt = SystemClock.elapsedRealtime();
        keepWarm();
    }

    private LiveTranscriber newLive(final int session) {
        return LiveTranscriber.obtain(svc, vocabulary(), new LiveTranscriber.Listener() {
            @Override public void onText(String shown) {
                if (session != listenSession) return;
                partial = shown;
                if (!holding) return;
                String seg = segment(shown);
                if (seg.isEmpty()) return;
                if (!seg.equals(lastSeg)) { lastSeg = seg; wordsChangedAt = SystemClock.uptimeMillis(); endPosted = false; }
                if (background()) return;   // words with no close voice behind them: not shown, not sent
                Timing.once("first words");
                // The first AI step comes soon: the connection to Pilot's server is opened again if it may have gone stale.
                if (SystemClock.uptimeMillis() - lastWarm > 60000) { lastWarm = SystemClock.uptimeMillis(); Server.warm(svc); }
                showLook();
                showBubble(seg, false);
                spokenSoFar(seg);
            }
            @Override public void onDone(String text, String error) {
                if (session != listenSession) return;
                liveDone(text, error);
            }
        });
    }

    /** Reads the microphone in 100 ms pieces and streams them to the transcriber. */
    private void startMic(final int session) {
        micOn = true;
        micPeak = 0;
        loudest = 0;
        micSilenced = false;
        new Thread("pa-mic") {
            @Override public void run() {
                android.media.AudioRecord ar = null;
                android.media.audiofx.NoiseSuppressor ns = null;
                try {
                    int sr = LiveTranscriber.SAMPLE_RATE;
                    int min = android.media.AudioRecord.getMinBufferSize(sr, android.media.AudioFormat.CHANNEL_IN_MONO,
                            android.media.AudioFormat.ENCODING_PCM_16BIT);
                    ar = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                            android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
                            Math.max(min, 3200 * 8));
                    if (ar.getState() != android.media.AudioRecord.STATE_INITIALIZED) throw new Exception("microphone not ready");
                    ar.startRecording();
                    // The phone's own noise suppression, where it has one: steady sound (a fan, traffic, a cafe's hum)
                    // is taken out before the words are heard.
                    try {
                        if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
                            ns = android.media.audiofx.NoiseSuppressor.create(ar.getAudioSessionId());
                            if (ns != null) ns.setEnabled(true);
                        }
                    } catch (Throwable t) { ns = null; }
                    byte[] buf = new byte[1600];   // 50 ms pieces: the first sound goes out sooner
                    boolean firstBuffer = true;
                    long began = SystemClock.uptimeMillis();
                    boolean checked = false;
                    while (micOn && session == listenSession) {
                        int n = ar.read(buf, 0, buf.length);
                        if (n <= 0) { if (n < 0) throw new Exception("microphone error " + n); continue; }
                        LiveTranscriber l = live;
                        if (l != null) l.feed(buf, n);
                        if (firstBuffer) { firstBuffer = false; Timing.mark("mic first sound"); }
                        heard(buf, n, session, began);
                        svc.earsFeed(buf, n, SystemClock.uptimeMillis() - lastLoudAt < 150);
                        if (!checked && SystemClock.uptimeMillis() - began > 600) {
                            checked = true;
                            try {
                                android.media.AudioRecordingConfiguration rc = ar.getActiveRecordingConfiguration();
                                if (rc != null && rc.isClientSilenced()) { micSilenced = true; AgentLog.add("Voice: Android silenced the microphone for Pilot"); }
                            } catch (Throwable ignored) { }
                        }
                    }
                } catch (final Exception e) {
                    AgentLog.add("Voice: microphone problem: " + e.getMessage());
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (session != listenSession) return;
                            if (live != null) live.cancel();
                            live = null;
                            holding = false;
                            listenSession++;
                            mode = Mode.NONE;
                            svc.chatPlaceholder(null);
                            setState(svc.isRunning() ? VoiceRules.State.WORKING : VoiceRules.State.IDLE);
                            // Nothing is switched for good: the next tap simply tries the microphone again.
                            flash("The microphone didn't start. Tap me to try again.", 4000);
                        }
                    });
                } finally {
                    if (ns != null) { try { ns.release(); } catch (Throwable ignored) { } }
                    if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); }
                }
            }
        }.start();
    }

    /**
     * One piece of audio (the microphone's, or a test file's): the loudness, and whether the request is over
     * (SpeechRules: quiet after speech, or words that stopped changing). Any thread.
     */
    private void heard(byte[] buf, int n, final int session, long began) {
        int peak = 0;
        for (int i = 0; i + 1 < n; i += 2) {
            int v = Math.abs((short) ((buf[i] & 0xff) | (buf[i + 1] << 8)));
            if (v > peak) peak = v;
        }
        if (peak > micPeak) micPeak = peak;
        // Speech is loud compared with the room; the room's level is tracked (SpeechRules.noiseFloor).
        int bar = SpeechRules.bar(noiseFloor, loudest);
        if (peak > bar) {
            if (peak * 2 >= loudest) loudInSeg = true;   // about as loud as their own voice: someone close to the phone
            lastLoudAt = SystemClock.uptimeMillis(); heardSpeech = true; lastPeak = peak; if (peak > loudest) loudest = peak;
        }
        noiseFloor = SpeechRules.noiseFloor(noiseFloor, peak, bar);
        if (mode == Mode.TAP && session == listenSession) {
            long now = SystemClock.uptimeMillis();
            String seg = segment(partial);
            if (heardSpeech || !seg.isEmpty() && now - wordsChangedAt < 1000) stickyLastSpeech = now;
            final String why = SpeechRules.ended(seg, soundsUnfinished(seg), heardSpeech, now - lastLoudAt, now - wordsChangedAt);
            if (why != null && !endPosted) {
                endPosted = true;
                // The request is over: it goes, and the same listening session carries straight on.
                heardSpeech = false;
                AgentLog.add("Voice: end of speech (" + why + "; last peak " + lastPeak + ", bar " + bar + ", room " + noiseFloor + ")");
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST end of speech: " + why);
                Timing.mark("end of speech");
                main.post(new Runnable() { @Override public void run() { if (session == listenSession && holding) segmentDone(); } });
            } else if (now - stickyLastSpeech > STICKY_IDLE_MS) {
                main.post(new Runnable() { @Override public void run() { if (session == listenSession) { stopSticky(); flash("I stopped listening. Tap me to talk again.", 3000); } } });
            }
        } else if (mode == Mode.SIDE && session == listenSession) {
            long now = SystemClock.uptimeMillis();
            String seg = segment(partial);
            boolean over = SpeechRules.ended(seg, soundsUnfinished(seg), heardSpeech, now - lastLoudAt, now - wordsChangedAt) != null;
            if (over || now - began > 20000 || (!heardSpeech && seg.isEmpty() && now - began > (askingSide ? 12000 : 6000))) {
                main.post(new Runnable() { @Override public void run() { if (session == listenSession && holding) release(); } });
            }
        }
    }

    private void liveDone(String text, String error) {
        if (mode != Mode.TAP) svc.earsQuiet();
        if (useLive()) main.postDelayed(new Runnable() { @Override public void run() { warmUp("after a request"); } }, 400);
        if (delivered) { if (earsAnswered) earsLeftover(text); return; }
        text = text == null ? null : segment(text);
        delivered = true;
        if (mode != Mode.TAP) mode = Mode.NONE;   // a hold or side-button take is over; tap to talk carries on
        listenSession++;
        live = null;
        micOn = false;
        if ((text == null || text.trim().isEmpty()) && mode == Mode.TAP && error != null) {
            // Tap to talk, and voice was refused: it stops listening (it used to start again at once, and again, on
            // "listening…") and says so; the next tap tries again.
            mode = Mode.NONE;
            setState(svc.isRunning() ? State.WORKING : State.IDLE);
            svc.chatPlaceholder(null);
            hideBubble();   // the listening words go, so the hint shows (listening outranks a hint in the bubble)
            AgentLog.add("Voice: " + error);
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST voice refused, the bubble says so");
            flash(VOICE_DOWN, 4000);
            return;
        }
        if ((text == null || text.trim().isEmpty()) && mode == Mode.TAP) {
            hideBubble();
            setState(svc.isRunning() ? State.WORKING : State.IDLE);
            continueSticky();
            return;
        }
        if ((text == null || text.trim().isEmpty()) && askingSide) {
            hideBubble();
            AssistActivity.release();
            sideAnswer("");   // no answer to the side button question: it stays up for the next words
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            hideBubble();
            Agent e = early;
            early = null;
            if (e != null && e.working()) svc.earlyFinal(e, "");
            setState(svc.isRunning() ? State.WORKING : State.IDLE);
            if (error != null && !micSilenced) {
                // Voice was refused or dropped (a quota, the network): plain words, and no listening again by itself.
                AgentLog.add("Voice: " + error);
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST voice refused, the bubble says so");
                flash(VOICE_DOWN, 4000);
            } else if (micSilenced || (micPeak == 0 && !simulatedAudio)) {
                AgentLog.add("Voice: the microphone gave only silence (peak " + micPeak + ")");
                flash("Your phone kept the microphone from me just now. Tap me to try again.", 4500);
            } else {
                AgentLog.add("Voice: let go, heard nothing"); AssistActivity.release();
                flash("I didn't catch that. Tap me and speak.", 2500);
            }
            return;
        }
        text = text.trim();
        handOver(text);
    }

    // ------------------------------------------------------------------ one request at a time, in one session

    /**
     * Tap to talk is one listening session from tap to tap. Each pause after speech closes a request: its words go
     * (to the run that started on them mid-sentence, to the running task, or as a new task), and the session keeps
     * listening. sentSoFar is the session's transcript as it stood when the last request went: the next request is
     * the words after it, found by whole words (the transcript gets revised as it goes, so a count of characters cut
     * the next request mid-word and lost its first words: "s to Palakkad").
     */
    private String sentSoFar = "";

    private static final java.util.regex.Pattern DANGLING = java.util.regex.Pattern.compile(
            "(?i)\\b(a|an|the|my|your|to|of|for|from|in|on|at|and|or|but|so|with|about|can you|could you|will you|please|"
            + "show me|tell me|i want|i need|open|go to|search|find|change|set|send|read|how|what|is|are|like|um|uh)\\s*$");
    /**
     * True if the words so far sound cut off ("Can you", "read my", "from Bangalore to"): the request then waits
     * for a longer pause before it goes, so a short pause to think doesn't split one sentence into two tasks.
     */
    static boolean soundsUnfinished(String seg) {
        if (seg == null) return false;
        String t = seg.trim();
        if (t.isEmpty()) return false;
        if (t.matches(".*[.?!]$")) return DANGLING.matcher(t.replaceAll("[.?!]+$", "")).find() && t.split("\\s+").length < 3;
        return t.split("\\s+").length < 3 || DANGLING.matcher(t).find();
    }

    private String segment(String all) {
        if (all == null) return "";
        return SegWords.after(all, sentSoFar);
    }

    /**
     * Tap to talk keeps listening after a request, and it used to turn any voice in the room into a new request (Jan 1,
     * Galaxy Fold: it transcribed every background sound). Words that come with a voice about as loud as the user's
     * own go through as before. Words with only a much quieter voice behind them (a TV, people nearby, or the person
     * further from the phone) aren't shown or sent at once: a fast AI reads them with the earlier request and judges
     * whether they were said to Pilot (ForMe). The first request of a tap is never judged this way.
     */
    private volatile boolean loudInSeg;
    private boolean background() {
        return mode == Mode.TAP && !sentSoFar.isEmpty() && !loudInSeg;
    }

    private void segmentDone() {
        final String seg = segment(partial);
        if (seg.isEmpty()) return;
        if (svc.earsUp()) { earsSegment(seg); return; }
        wordsSegmentDone(seg);
    }

    // ---------------------------------------------------------------- the ears (v0.11)

    /** The ears have handed over a request in this listen: from then on, only they say what else was said to Pilot. */
    private boolean earsAnswered;
    private static final long EARS_WAIT_MS = 2500;
    private final Runnable earsFallback = new Runnable() { @Override public void run() {
        String seg = segment(partial);
        if (seg.isEmpty() || earsAnswered) return;
        AgentLog.add("Ears: no answer " + EARS_WAIT_MS + " ms after the words ended; going on with the running words");
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears fallback to the running words: " + seg);
        wordsSegmentDone(seg);
    } };

    /** The running words ended (by the speech rules). With the ears up, they decide; their silence is a fallback. */
    private void earsSegment(String seg) {
        main.removeCallbacks(earsFallback);
        // The ears showed no sign of hearing these words (a session that came up deaf, or lost sound): the running
        // words go on at once rather than after a wait.
        if (!svc.earsHeardSince(System.currentTimeMillis() - EARS_HEARD_WINDOW_MS)) {
            AgentLog.add("Ears: heard nothing of these words; going on with the running words");
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears deaf, running words at once: " + seg);
            wordsSegmentDone(seg);
            svc.earsRefresh("heard nothing of the last words");   // a fresh session for what comes next
            return;
        }
        if (earsAnswered) { AgentLog.add("Voice: words ended; left to the ears: " + seg); return; }
        main.postDelayed(earsFallback, EARS_WAIT_MS);
    }
    private static final long EARS_HEARD_WINDOW_MS = 10000;

    /** When the ears last took words (a request, a stop, or words not said to Pilot). */
    private long earsTookAt;

    /**
     * The listen ended after the ears handed over a request, with more words after it in the running words. The ears
     * can end a request early ("start a timer for 3 minutes" while "then open the display settings" was still being
     * said) and then not send the rest. They get a moment to send it; if they don't, the running words go on, so no
     * part of what was said is dropped.
     */
    private void earsLeftover(final String all) {
        if (all == null || segment(all).trim().isEmpty()) return;
        final long at = System.currentTimeMillis();
        AgentLog.add("Voice: words after the ears' last request, waiting for the ears: " + segment(all).trim());
        main.postDelayed(new Runnable() { @Override public void run() {
            if (earsTookAt >= at) return;   // the ears took them
            String rest = SegWords.after(all, sentSoFar).trim();
            if (rest.isEmpty()) return;
            sentSoFar = all;
            AgentLog.add("Voice: the ears didn't send the last words; going on with the running words: " + rest);
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears leftover, running words: " + rest);
            handSegment(rest);
        } }, EARS_WAIT_MS);
    }

    /** The ears heard a whole request (main thread). It goes where the running words would have gone, with the ears' reading. */
    void earsRequest(String goal, String said, String kind) {
        main.removeCallbacks(earsFallback);
        String words = said == null || said.trim().isEmpty() ? goal : said.trim();
        if (words == null || words.trim().isEmpty()) return;
        String text = words;
        if (goal != null && !goal.trim().isEmpty() && !goal.trim().equalsIgnoreCase(words))
            text = words + " (Pilot's ears, which heard the whole sentence, understood: " + goal.trim() + ")";
        // Two hearings of the same words: the ears can mishear (the emulator's ears once heard "5 45" for "6:45"), so
        // the running words go along too, and the hands weigh them.
        // The ears can end a request before the running words do ("then open the" while the running words already
        // have "then open the display"): only the words the ears covered count as sent, and the rest go on with
        // what comes next, so no words fall between two hearings.
        String through = SegWords.sentThrough(partial, sentSoFar, words);
        String running = SegWords.after(through, sentSoFar).trim();
        if (through.length() < (partial == null ? 0 : partial.trim().length()))
            AgentLog.add("Ears: their request ended before the running words; kept for what comes next: " + SegWords.after(partial, through));
        if (!running.isEmpty() && !sameWords(running, words))
            text = text + " (The speech-to-text heard these words as: \"" + running + "\". Where the two differ on "
                    + "a number, time, name or app, go by the one that fits, and ask if you can't tell. Words only one "
                    + "of them heard were most likely said too, where they fit the request.)";
        earsAnswered = true;
        earsTookAt = System.currentTimeMillis();
        sentSoFar = through;
        loudInSeg = false;
        endPosted = true;
        delivered = true;
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears request (" + kind + "): " + words);
        handSegment(words, text);
        if (mode != Mode.TAP) setState(svc.isRunning() ? State.WORKING : State.IDLE);
    }

    private static boolean sameWords(String a, String b) {
        String x = a.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        String y = b.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return x.equals(y);
    }

    /** The ears judged the last words not said to Pilot: they are dropped. */
    void earsNotForMe(String heard) {
        main.removeCallbacks(earsFallback);
        earsTookAt = System.currentTimeMillis();
        sentSoFar = partial;
        hideBubble();
        AgentLog.add("Voice: left out words not said to me: " + heard);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST left out background words: " + heard);
    }

    /** The ears heard a stop: the words that said it don't go on as a request. */
    void earsHeard() { main.removeCallbacks(earsFallback); earsTookAt = System.currentTimeMillis(); sentSoFar = partial; hideBubble(); }

    /** The ears are gone: anything waiting on them goes on with the running words now. */
    void earsLost() { main.removeCallbacks(earsFallback); if (!earsAnswered && !segment(partial).isEmpty() && holding) earsFallback.run(); earsAnswered = false; }

    /** Listening in any form: the listening look, or tap to talk still hearing while a task runs or after it. */
    boolean listeningNow() { return state == State.LISTENING || (mode == Mode.TAP && live != null); }

    /** Without the ears: the words end by the speech rules and quiet words are judged by a fast AI (ForMe). */
    private void wordsSegmentDone(final String seg) {
        if (background()) {
            final String before = sentSoFar;
            sentSoFar = partial;
            LiveTranscriber l = live; if (l != null) l.firstRequestDone();
            hideBubble();
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST quiet words, asking the AI: " + seg);
            ForMe.judge(svc, seg, before, svc.isRunning(), new ForMe.Answer() {
                @Override public void done(final boolean forMe, final String why) {
                    dot.post(new Runnable() {
                        @Override public void run() {
                            if (forMe) { handSegment(seg); return; }
                            AgentLog.add("Voice: left out words heard with no close voice (background): " + seg);
                            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST left out background words: " + seg);
                        }
                    });
                }
            });
            return;
        }
        loudInSeg = false;
        sentSoFar = partial;
        LiveTranscriber l = live; if (l != null) l.firstRequestDone();
        handSegment(seg);
    }

    /** One finished part of what they said: it goes to the early run, the running task, or a new one. */
    private void handSegment(String seg) { handSegment(seg, seg); }

    /** shown: their words, for the chat; seg: what the agent gets (their words, with the ears' reading if any). */
    private void handSegment(String shown, String seg) {
        showLook();
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST request done, still listening: " + shown);
        hideBubble();
        svc.chatHandedOver(shown);
        if (sideAnswer(seg)) return;
        Agent e = early;
        early = null;
        if (e != null && e.working()) { svc.earlyFinal(e, seg); return; }
        if (svc.isRunning()) { svc.userMessage(seg, "voice"); return; }
        if (shown == seg && seg.split("\\s+").length < 2) { AgentLog.add("Voice: only heard \"" + seg + "\"; not starting"); return; }
        AgentLog.add("You said: " + shown);
        svc.startVoiceTask(seg);
    }

    /** The words are final: they go to the run that started early, to the running task, or start a new one. */
    private void handOver(String text) {
        hideBubble();
        svc.chatHandedOver(text);
        continueSticky();
        if (early == null && sideAnswer(text)) return;
        Agent e = early;
        early = null;
        if (e != null && e.working()) {
            svc.earlyFinal(e, text);
            setState(State.WORKING);
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            setState(svc.isRunning() ? State.WORKING : State.IDLE);
            flash("I didn't catch that. Tap me and speak.", 2500);
            return;
        }
        if (svc.isRunning()) {
            svc.userMessage(text, "voice");
            setState(State.WORKING);
            return;
        }
        if (text.trim().split("\\s+").length < 2) {
            AgentLog.add("Voice: only heard \"" + text + "\"; not starting");
            setState(State.IDLE);
            flash("I only caught \"" + text + "\". Tap me and say the whole thing.", 3000);
            return;
        }
        AgentLog.add("You said: " + text);
        svc.startVoiceTask(text);
        setState(svc.isRunning() ? State.WORKING : State.IDLE);
    }

    /** Early start: once the words have settled for a moment, the task starts while the person keeps talking. */
    private void spokenSoFar(String words) {
        if (words == null) return;
        Agent e = early;
        if (e != null) { if (e.working()) e.updateSpeech(words); return; }
        if (!earlyAllowed || svc.isRunning() || askingSide || !sentSoFar.isEmpty()) return;
        if (!words.equals(lastWords)) { lastWords = words; lastWordsAt = SystemClock.uptimeMillis(); }
        final String snap = words;
        final int session = listenSession;
        if (!SpeechRules.startNow(snap)) return;
        // The run starts on the first two words (his ask, Dec 31: act as soon as the intent is clear, before the
        // sentence ends). The AI looks at the words at once and again on each new word; nothing waits for a pause.
        if (session != listenSession || !holding || early != null || svc.isRunning()) return;
        early = svc.startEarly(snap);
        if (early != null) {
            AgentLog.add("Voice: started early from \"" + snap + "\"");
            Timing.mark("task start");
        }
    }

    private boolean simulatedAudio;

    /** Test hook: streams a 16 kHz mono PCM file through the live transcriber as if it were spoken, then lets go. */
    void simulateFile(final String path) { simulateFile(path, false); }

    /**
     * tapMode: as tap to talk, with no letting go: the request ends by the end-of-speech rule (the file is followed
     * by silence), and listening carries on until a second tap.
     */
    void simulateFile(final String path, final boolean tapMode) {
        if (dot == null || (svc.isRunning() && !svc.waitingOnUser()) || !useLive()) { AgentLog.add("Voice: file test needs the dot and Gemini voice"); return; }
        if (live != null) { live.cancel(); live = null; micOn = false; }   // tap to talk was listening: the file takes its place
        Timing.tap("listening starts (test file" + (tapMode ? ", tap to talk" : "") + ")");
        if (tapMode) { svc.clearChatNote(); svc.chatPlaceholder(GREETING); }   // as a real tap: the greeting first
        if (tapMode) { loudest = 0; mode = Mode.TAP; stickySince = stickyLastSpeech = SystemClock.uptimeMillis(); heardSpeech = false; endPosted = false; lastSeg = ""; wordsChangedAt = SystemClock.uptimeMillis(); }
        simulatedAudio = true;
        holding = true;
        earlyAllowed = Prefs.earlyStart(svc);   // same as a real hold, so the test covers starting early
        delivered = false;
        partial = "";
        sentSoFar = "";   // a new listening session: no request of it has gone yet
        final int session = ++listenSession;
        setState(State.LISTENING);
        showBubble("", true);
        AgentLog.add("Voice: listening to a test file (Gemini live transcription)");
        earsAnswered = false;
        svc.earsListen(svc.foregroundPackage());
        live = newLive(session);
        live.start();
        new Thread("pa-voice-file") {
            @Override public void run() {
                try {
                    java.io.InputStream in = new java.io.FileInputStream(path);
                    byte[] buf = new byte[3200];
                    int n;
                    in.skip(44);   // WAV header (harmless for raw PCM: 1.4 ms)
                    long began = SystemClock.uptimeMillis();
                    long fed = 0;   // bytes of audio sent so far (32 per ms)
                    while ((n = in.read(buf)) > 0 && session == listenSession) {
                        // Paced by the clock, as a microphone is (a piece arrives once it has been spoken): a sleep of
                        // 100 ms per piece fell behind the speech on a busy test phone, as the work for each piece
                        // came on top of the sleep.
                        fed += n;
                        long ahead = began + fed / 32 - SystemClock.uptimeMillis();
                        if (ahead > 0) Thread.sleep(ahead);
                        LiveTranscriber l = live;
                        if (l != null) l.feed(buf, n);
                        if (tapMode) heard(buf, n, session, began);
                        svc.earsFeed(buf, n, SystemClock.uptimeMillis() - lastLoudAt < 150);
                    }
                    in.close();
                    if (tapMode) {
                        // Silence after the words, as a room would give: the end-of-speech rule decides when the request goes.
                        byte[] quiet = new byte[3200];
                        for (int k = 0; k < 80 && session == listenSession && mode == Mode.TAP; k++) {
                            LiveTranscriber l = live;
                            if (l != null) l.feed(quiet, quiet.length);
                            heard(quiet, quiet.length, session, began);
                            svc.earsFeed(quiet, quiet.length, false);
                            Thread.sleep(100);
                        }
                        return;
                    }
                    Thread.sleep(1200);   // a person lets go a moment after the last word
                } catch (Exception e) {
                    AgentLog.add("Voice: test file problem: " + e);
                }
                main.post(new Runnable() { @Override public void run() { if (session == listenSession && holding) release(); } });
            }
        }.start();
    }

    /** Finger lifted: the bubble goes, the dot turns into a spinner, and the last words are awaited. */
    private void release() {
        if (live != null) {
            holding = false;
            micOn = false;
            AgentLog.add("Voice: let go, waiting for the last words");
            setState(State.THINKING);
            live.end();
            return;
        }
        holding = false;
        AgentLog.add("Voice: let go, waiting for the last words");
        setState(State.THINKING);
        final int session = listenSession;
        main.postDelayed(new Runnable() {
            @Override public void run() { if (session == listenSession) deliver(); }
        }, FINAL_WAIT_MS);
    }

    private void deliver() {
        if (delivered) return;
        delivered = true;
        if (mode != Mode.TAP) mode = Mode.NONE;
        listenSession++;
        String text = spoken();
        if (text.isEmpty() && sideAnswer("")) { AssistActivity.release(); return; }
        if (text.isEmpty()) {
            AgentLog.add("Voice: let go, heard nothing"); AssistActivity.release();
            setState(State.IDLE);
            flash("I didn't catch that. Tap me and speak.", 2500);
            return;
        }
        handOver(text);
    }

    /** Side button: listen right away without holding; a pause ends it. */
    /** Test hook: the same as a quick tap on the dot. */
    void tapForTest() { onTap(); }

    /**
     * First run: once setup is done, a short tour on the dot itself. Called when the dot appears and when setup
     * finishes (the dot usually appears first, during setup).
     */
    void maybeTutorial() {
        if (dot == null || !Prefs.setupDone(svc)) return;
        if (!Prefs.sideOffered(svc) && micAllowed()) { offerSideButton(); return; }
        if (Prefs.tutorial(svc) != 0) return;
        Prefs.setTutorial(svc, 1);
        main.postDelayed(new Runnable() { @Override public void run() {
            if (dot != null && state == State.IDLE) flash("Hey, I'm Pilot. Tap me and tell me what you need.", 60000);
        } }, 900);
        AgentLog.add("Tutorial: showing how to tap the dot");
    }

    /**
     * The last setup step, done by Pilot itself: it says hi, asks whether to set up the side button, listens for the
     * answer, and on a yes does it as a task. Asked once (also once for people who set up an older Pilot).
     */
    private boolean askingSide;
    // The spec's words (section 9): short, so the bubble stays small.
    private static final String SIDE_ASK = "Hi, I'm Pilot. Want me to set up the side button for you? Say yes, or no to skip.";
    private void offerSideButton() {
        Prefs.setSideOffered(svc, true);
        if (Prefs.tutorial(svc) == 0) Prefs.setTutorial(svc, 1);
        main.postDelayed(new Runnable() { @Override public void run() {
            if (dot == null || state != State.IDLE || svc.isRunning()) { askingSide = false; return; }
            askingSide = true;
            AgentLog.add("Tutorial: asked whether to set up the side button");
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST side button offer shown");
            svc.chatPlaceholder(SIDE_ASK);
            startListening(Mode.SIDE);
            if (state != State.LISTENING) { mode = Mode.NONE; flash(SIDE_ASK.replace("Say yes", "Tap me and say yes"), 60000); }
        } }, 900);
    }

    /** Their answer to the side button question. True if it was handled here (a yes, a no, or nothing said). */
    private boolean sideAnswer(String said) {
        if (!askingSide) return false;
        String t = said == null ? "" : said.trim();
        if (t.isEmpty()) {
            // Nothing heard: the question stays up, and the next words they say answer it.
            svc.chatPlaceholder(null);
            flash("Hi, I'm Pilot. Want me to set up the side button for you? Tap me and say yes, or no to skip.", 60000);
            setState(svc.isRunning() ? State.WORKING : State.IDLE);
            return true;
        }
        int yn = SideButton.yesNo(t);
        askingSide = false;
        svc.chatPlaceholder(null);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST side button answer " + yn + ": " + t);
        if (yn < 0) return false;   // they asked for something else: that goes as a request
        if (yn == 0) {
            AgentLog.add("Side button: you said not now");
            setState(State.IDLE);
            flash("Okay. Tap me any time and talk.", 8000);
            return true;
        }
        setState(State.WORKING);
        svc.setUpSideButton();
        return true;
    }

    /** Tap to talk: start listening, greet, and keep listening across requests until the next tap. */
    void startSticky() {
        if (dot == null) return;
        if (state == State.LISTENING) return;
        stickySince = stickyLastSpeech = SystemClock.uptimeMillis();
        svc.clearChatNote();
        int tut = Prefs.tutorial(svc);
        svc.chatPlaceholder(tut > 0 && tut < 3
                ? GREETING + "\nTry saying something. Example: \u201cSet a timer for 5 minutes\u201d"
                : GREETING);
        if (tut == 1) Prefs.setTutorial(svc, 2);
        startListening(Mode.TAP);
        if (state != State.LISTENING) { mode = Mode.NONE; svc.chatPlaceholder(null); return; }
        AgentLog.add("Voice: listening until you tap the dot again");
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST tap to talk on");
    }

    /** The second tap: words already spoken still go; then listening stops and the dot goes back to the plane. */
    void stopSticky() {
        if (mode != Mode.TAP) return;
        mode = Mode.NONE;
        svc.chatPlaceholder(null);
        AgentLog.add("Voice: you tapped the dot, so I stopped listening");
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST tap to talk off");
        if (Prefs.tutorial(svc) == 2) { Prefs.setTutorial(svc, 3); }
        if (state == State.LISTENING) {
            if (!segment(partial).isEmpty()) { release(); return; }   // words of an unfinished request still go
            cancelListening();
            hideBubble();
            setState(svc.isRunning() ? State.WORKING : State.IDLE);
        }
    }

    /** Tap to talk carries on after a request: a new listening turn starts at once (no greeting this time). */
    private void continueSticky() {
        if (mode != Mode.TAP || dot == null) return;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (mode != Mode.TAP || dot == null || state == State.LISTENING) return;
                int tut = Prefs.tutorial(svc);
                svc.chatPlaceholder(tut == 2 ? "That's it. Tap me again to stop listening." : "Listening…");
                boolean busy = svc.isRunning();
                startListening(Mode.TAP);
                if (state != State.LISTENING) { mode = Mode.NONE; svc.chatPlaceholder(null); return; }
                if (busy) hideBubble();   // the task's steps keep the bubble; your next words show when you speak
            }
        }, 150);
    }

    /** A question or an Allow step showed: listen for the spoken answer, unless tap to talk is listening already. */
    void listenForAnswer() {
        if (dot == null || state == State.LISTENING || mode == Mode.TAP) return;
        AgentLog.add("Voice: listening for your answer");
        svc.chatPlaceholder(null);
        startHandsFree();
    }

    void startHandsFree() {
        if (dot == null) return;
        if (state == State.LISTENING) return;
        startListening(Mode.SIDE);
        if (state != State.LISTENING) mode = Mode.NONE;
    }

    private void cancelListening() {
        holding = false;
        micOn = false;
        svc.earsQuiet();
        if (live != null) { live.cancel(); live = null; }
        // A tap right after a stop must not find a cold connection (Dec 31, run B): ready new ones now.
        if (useLive()) main.postDelayed(new Runnable() { @Override public void run() { warmUp("after a stop"); } }, 400);
        listenSession++;
        mode = Mode.NONE;
        if (state == State.LISTENING || state == State.THINKING) setState(svc.isRunning() ? State.WORKING : State.IDLE);
    }

    /** Test hook: plays a transcript into the bubble word by word, then "lets go". */
    void simulate(final String text, final long paceMs) {
        if (dot == null || svc.isRunning()) return;
        if (live != null) { live.cancel(); live = null; micOn = false; }
        holding = true;
        delivered = false;
        committed.setLength(0);
        partial = "";
        final int session = ++listenSession;
        setState(State.LISTENING);
        showBubble("", true);
        final String[] words = text.trim().split("\\s+");
        for (int i = 0; i <= words.length; i++) {
            final int n = i;
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (session != listenSession) return;
                    if (n < words.length) {
                        StringBuilder sb = new StringBuilder();
                        for (int k = 0; k <= n; k++) { if (k > 0) sb.append(' '); sb.append(words[k]); }
                        partial = sb.toString();
                        showBubble(spoken(), false);
                        if (n == words.length - 1) AgentLog.add("Voice: bubble shows \"" + spoken() + "\"");
                    } else {
                        release();
                        main.postDelayed(new Runnable() {
                            @Override public void run() { if (session == listenSession) deliver(); }
                        }, 600);
                    }
                }
            }, Math.max(100L, Math.min(2000L, paceMs)) * (i + 1));
        }
    }

    /**
     * Test hook: one tap-to-talk session fed with transcripts as the live transcriber sends them (each one the whole
     * session so far, revised as it goes), through the same path as real speech. "|" is a pause after speech.
     */
    void simulateFrames(final String[] frames, final long paceMs) {
        if (dot == null) return;
        if (live != null) { live.cancel(); live = null; micOn = false; }
        mode = Mode.TAP;
        holding = true;
        delivered = false;
        committed.setLength(0);
        partial = "";
        sentSoFar = "";
        final int session = ++listenSession;
        setState(State.LISTENING);
        showBubble("", true);
        for (int i = 0; i < frames.length; i++) {
            final String f = frames[i].trim();
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if (session != listenSession) return;
                    if (f.equals("|")) { segmentDone(); return; }
                    partial = f;
                    String seg = segment(f);
                    if (seg.isEmpty()) return;
                    showLook();
                    showBubble(seg, false);
                }
            }, Math.max(100L, Math.min(2000L, paceMs)) * (i + 1));
        }
    }

    // ------------------------------------------------------------------ bubble

    private void flash(String text, long ms) { svc.chatNote(text, ms); }

    /** The words being spoken show in the chat beside the dot, as your message. */
    private void showBubble(String text, boolean placeholder) {
        svc.chatLive(placeholder || text == null ? "" : text);
    }

    private void hideBubble() { svc.chatLive(null); }

    // ------------------------------------------------------------------ drawing


}
