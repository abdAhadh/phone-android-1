package app.phoneagent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.drawable.Animatable2;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

import app.phoneagent.VoiceRules.State;

/**
 * The dot itself: pilot's face ball in light glass and nothing else. No ring, border, glow or shadow in any state (his
 * ask after v0.9: "it should just be the floating ball itself"); listening, working and "your turn" show in the face.
 * The face plays ready-made animated WebP pieces (face3d/app/README.md): listen_in > listen (loop) > listen_out,
 * working (flying, loops; left only at its rest points), done, and in idle a blink at a random gap of 15 to 20 s, about one in four a glance
 * instead, only toward the screen (Gaze). The mouth never opens. Each piece starts and ends on the resting pose; a piece
 * cut short (a tap or a drag mid-glance) fades into the next, so the face never jumps.
 * Battery: in idle the dot shows a still between blinks, only with the screen on; nothing plays when the phone's
 * "remove animations" is on.
 */
final class DotView extends View {
    private static final float FRAME = 80f / 56f;      // the picture is 80 dp for a 56 dp ball
    private static final int LISTEN_IN = 1, LISTEN = 2, LISTEN_OUT = 3, WORKING = 4, DONE = 5, BLINK = 6,
            LOOK_LEFT = 7, LOOK_RIGHT = 8, LOOK_UP = 9, LOOK_DOWN = 10;
    private static final String[] NAMES = { "", "pilot_listen_in", "pilot_listen", "pilot_listen_out", "pilot_working",
            "pilot_done", "pilot_blink", "pilot_look_left", "pilot_look_right", "pilot_look_up", "pilot_look_down" };
    private static final long FADE_MS = 160;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable still;
    private final AnimatedImageDrawable[] pieces = new AnimatedImageDrawable[NAMES.length];
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private AnimatedImageDrawable playing, fadeFrom;
    private long fadeAt;
    private int playingPiece = -1;
    private State state = State.IDLE;
    private float scale = 1f, lean = 1f;
    private boolean pressedLook, lifted, yourTurn;
    private int looks;                 // where pilot may glance from where it sits (Gaze); 0 = straight ahead
    private long workingSince;         // when the flying loop started (uptime ms)
    private boolean doneAfterWorking;  // a task ended well while flying: done plays at the next rest point
    /** Leaves the flying loop at its next rest point: to done, or to the still. */
    private final Runnable leaveWorking = new Runnable() {
        @Override public void run() {
            if (playingPiece != WORKING || state == State.WORKING || state == State.THINKING) return;
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST face leaves working at " + ((SystemClock.uptimeMillis() - workingSince) % Motion.WORKING_LOOP_MS) + " ms of its loop");
            // Exactly on the resting pose: a plain switch, no fade.
            playing.stop(); playing.setCallback(null); playing = null; playingPiece = -1;
            boolean done = doneAfterWorking; doneAfterWorking = false;
            if (done && pieces[DONE] != null && state == State.IDLE) play(DONE); else follow();
            invalidate();
        }
    };
    private void leaveWorkingSoon() {
        main.removeCallbacks(leaveWorking);
        main.postDelayed(leaveWorking, Motion.untilRest(SystemClock.uptimeMillis() - workingSince));
    }
    private boolean looksKnown;

    /** In idle: a blink every 15 to 20 s, or now and then a glance toward the screen. */
    private final Runnable idleTick = new Runnable() {
        @Override public void run() {
            main.removeCallbacks(this);
            if (playing == null && quiet() && canPlay()) idleMove(random.nextFloat() < Gaze.GLANCE_SHARE);
            main.postDelayed(this, Gaze.nextGap(random.nextFloat()));
        }
    };

    /** Nothing else is going on: idle, not held or dragged, not waiting on them. */
    private boolean quiet() { return state == State.IDLE && !lifted && !pressedLook && !yourTurn; }

    /** A blink, or a glance in one of the allowed directions (a blink if there is none or its piece is missing). */
    private void idleMove(boolean glance) {
        int dir = glance && looksKnown ? Gaze.pick(looks, random.nextFloat()) : 0;
        int piece = dir == Gaze.LEFT ? LOOK_LEFT : dir == Gaze.RIGHT ? LOOK_RIGHT : dir == Gaze.UP ? LOOK_UP : dir == Gaze.DOWN ? LOOK_DOWN : BLINK;
        if (pieces[piece] == null) { piece = BLINK; dir = 0; }
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST face " + (dir == 0 ? "blinks" : "glances " + Gaze.name(dir)) + " (may look " + Gaze.names(looks) + ")");
        play(piece);
    }

    /** Where pilot may glance from where it sits now (worked out once it has settled, and when the screen changes). */
    void setLooks(int m) { looks = m; looksKnown = true; }

    /** Test hook: one blink or glance now, as the idle timer would pick it. */
    void testIdleMove(boolean glance) { if (quiet() && canPlay()) idleMove(glance); }

    DotView(Context c) {
        super(c);
        fill.setColor(Tokens.ACCENT);
        Drawable d = null;
        try { d = c.getDrawable(R.drawable.pilot_face); } catch (Exception ignored) { }
        still = d;
        setContentDescription("pilot. tap me to talk.");
        decodePieces(c);
    }

    /** Decodes the pieces off the main thread; until they're ready the still shows. */
    private void decodePieces(Context c) {
        // By name, so a piece that isn't in the app yet (the glances) is simply skipped.
        final int[] ids = new int[NAMES.length];
        for (int i = 1; i < NAMES.length; i++) ids[i] = c.getResources().getIdentifier(NAMES[i], "raw", c.getPackageName());
        final HandlerThread t = new HandlerThread("pilot-face");
        t.start();
        new Handler(t.getLooper()).post(new Runnable() {
            @Override public void run() {
                final AnimatedImageDrawable[] out = new AnimatedImageDrawable[ids.length];
                for (int i = 0; i < ids.length; i++) {
                    if (ids[i] == 0) continue;
                    try {
                        Drawable dr = ImageDecoder.decodeDrawable(ImageDecoder.createSource(getResources(), ids[i]));
                        if (dr instanceof AnimatedImageDrawable) out[i] = (AnimatedImageDrawable) dr;
                    } catch (Exception e) { AgentLog.add("Could not load pilot's face: " + e.getMessage()); }
                }
                main.post(new Runnable() {
                    @Override public void run() {
                        for (int i = 0; i < out.length; i++) {
                            pieces[i] = out[i];
                            if (out[i] == null) continue;
                            final int piece = i;
                            out[i].setRepeatCount(i == LISTEN || i == WORKING ? AnimatedImageDrawable.REPEAT_INFINITE : 0);
                            out[i].registerAnimationCallback(new Animatable2.AnimationCallback() {
                                @Override public void onAnimationEnd(Drawable x) { pieceEnded(piece); }
                            });
                        }
                        android.util.Log.i("PhoneAgent", "TEST face pieces ready");
                        follow();
                        main.postDelayed(idleTick, Gaze.nextGap(random.nextFloat()));
                    }
                });
                t.quitSafely();
            }
        });
    }

    private boolean canPlay() {
        if (!ValueAnimator.areAnimatorsEnabled()) return false;
        if (getWindowVisibility() != VISIBLE || getVisibility() != VISIBLE) return false;
        PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    private void play(int piece) {
        main.removeCallbacks(leaveWorking);
        if (piece != DONE) doneAfterWorking = false;
        AnimatedImageDrawable d = pieces[piece];
        if (playing != null && playing != d) cutShort();
        if (d == null || !canPlay()) { playing = null; playingPiece = -1; invalidate(); return; }
        if (fadeFrom == d) { d.setAlpha(255); fadeFrom = null; }
        playing = d; playingPiece = piece;
        d.setCallback(this);
        if (d.isRunning()) d.stop();
        d.start();
        if (piece == WORKING) workingSince = SystemClock.uptimeMillis();
        android.util.Log.i("PhoneAgent", "TEST face plays " + piece);
        invalidate();
    }

    /** The piece showing now stops where it is and fades out over what comes next, so nothing jumps. */
    private void cutShort() {
        if (playing == null) return;
        playing.stop();
        if (fadeFrom != null && fadeFrom != playing) fadeFrom.setCallback(null);
        fadeFrom = playing; fadeAt = SystemClock.uptimeMillis();
        if (!canPlay()) { fadeFrom.setCallback(null); fadeFrom = null; }
        playing = null; playingPiece = -1;
    }

    private void showStill() {
        cutShort();
        invalidate();
    }

    /** What the face should do for the state it's in now. */
    private void follow() {
        if (state == State.LISTENING) { if (playingPiece != LISTEN_IN && playingPiece != LISTEN) play(pieces[LISTEN_IN] != null ? LISTEN_IN : LISTEN); }
        else if (state == State.WORKING || state == State.THINKING) { main.removeCallbacks(leaveWorking); if (playingPiece != WORKING) play(WORKING); }
        // The task ended or was stopped while flying: the face finishes its move to the next rest point (1.6 s at
        // most), then rests or plays done. Only the face waits; the task and the words have already stopped.
        else if (playingPiece == WORKING && !yourTurn) leaveWorkingSoon();
        else if (yourTurn) { if (playingPiece != LISTEN) play(LISTEN); }   // their turn to answer: pilot looks attentive
        else if (lifted || pressedLook) { if (playing != null) showStill(); }
        else if (playingPiece != BLINK && playingPiece < LOOK_LEFT && playingPiece != DONE) showStill();
    }

    private void pieceEnded(int piece) {
        if (piece != playingPiece) return;
        if (piece == LISTEN_IN && state == State.LISTENING) { play(LISTEN); return; }
        if (playing != null) playing.setCallback(null);
        playingPiece = -1; playing = null;
        follow();
        invalidate();
    }

    void setState(State s) {
        State before = state;
        state = s;
        setContentDescription(s == State.LISTENING ? "pilot is listening. tap again when you are done."
                : s == State.IDLE ? "pilot. tap me to talk." : "pilot is working. tap me to stop.");
        if (before == State.LISTENING && s != State.LISTENING && pieces[LISTEN_OUT] != null && canPlay()) play(LISTEN_OUT);
        else if (s == State.LISTENING && before != State.LISTENING) play(pieces[LISTEN_IN] != null ? LISTEN_IN : LISTEN);
        else follow();
        invalidate();
    }

    /**
     * Pilot has just appeared: it pops in with a little squash and a wiggle, then does its happy hop (the done piece),
     * so it reads as glad to be here and ready (his ask, Jan 1: it just sat there, static). About 1.6 s in all; the
     * mouth never opens (the hop is the approved done piece). Skipped when the phone's animations are off.
     */
    void playLaunch() {
        if (!canPlay() || android.animation.ValueAnimator.getDurationScale() == 0f) return;
        setPivotX(getWidth() > 0 ? getWidth() / 2f : 0); setPivotY(getHeight() > 0 ? getHeight() * 0.9f : 0);
        setScaleX(0.2f); setScaleY(0.2f); setAlpha(0f); setRotation(-14f);
        animate().alpha(1f).scaleX(1.0f).scaleY(0.86f).rotation(9f).setDuration(260)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(new Runnable() { @Override public void run() {
                    animate().scaleX(0.92f).scaleY(1.0f).rotation(-5f).setDuration(160)
                            .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                            .withEndAction(new Runnable() { @Override public void run() {
                                animate().scaleX(1f).scaleY(1f).rotation(0f).setDuration(220)
                                        .setInterpolator(new android.view.animation.OvershootInterpolator(1.6f))
                                        .withEndAction(new Runnable() { @Override public void run() {
                                            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST face launch pop done");
                                            if (state == State.IDLE && pieces[DONE] != null) play(DONE);
                                        } }).start();
                            } }).start();
                } }).start();
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST face launch starts");
    }

    /** A task finished well: the done piece plays once (a small hop), then the face rests. */
    void playDone() {
        if (pieces[DONE] == null || state != State.IDLE) return;
        if (playingPiece == WORKING) { doneAfterWorking = true; leaveWorkingSoon(); return; }
        play(DONE);
    }

    void setPressedLook(boolean p) { pressedLook = p; if (p) follow(); invalidate(); }
    void setLifted(boolean l) { lifted = l; if (l) follow(); invalidate(); }
    void setYourTurn(boolean on) { if (on == yourTurn) return; yourTurn = on; follow(); invalidate(); }

    @Override protected boolean verifyDrawable(Drawable who) { return who == playing || who == fadeFrom || super.verifyDrawable(who); }

    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        if (v != VISIBLE) showStill(); else follow();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        main.removeCallbacks(idleTick);
        showStill();
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
        float d = getResources().getDisplayMetrics().density;
        float target = lifted ? Motion.LIFT_SCALE : pressedLook ? 0.94f : 1f;
        scale += (target - scale) * 0.3f;
        float leanTarget = state == State.LISTENING ? 1.04f : 1f;   // listening: leans in a little
        lean += (leanTarget - lean) * 0.2f;
        boolean animating = Math.abs(target - scale) > 0.004f || Math.abs(leanTarget - lean) > 0.004f;
        float r = 26 * d * scale * lean;
        int fh = (int) (r * FRAME);

        Drawable face = playing != null ? playing : still;
        if (face != null) {
            face.setBounds((int) cx - fh, (int) cy - fh, (int) cx + fh, (int) cy + fh);
            face.setAlpha(255);
            face.draw(c);
        } else {
            c.drawCircle(cx, cy, r, fill);
        }
        // A piece that was cut short fades out on top, so the face never jumps.
        boolean fading = false;
        if (fadeFrom != null) {
            float f = (SystemClock.uptimeMillis() - fadeAt) / (float) FADE_MS;
            if (f >= 1f) { fadeFrom.setAlpha(255); fadeFrom.setCallback(null); fadeFrom = null; }
            else {
                fadeFrom.setBounds((int) cx - fh, (int) cy - fh, (int) cx + fh, (int) cy + fh);
                fadeFrom.setAlpha((int) (255 * (1f - f) * (1f - f)));
                fadeFrom.draw(c);
                fadeFrom.setAlpha(255);
                fading = true;
            }
        }
        // Redraw only while the size changes or a cut piece fades; the face pieces redraw themselves.
        if (fading) postInvalidateOnAnimation();
        else if (animating && getVisibility() == VISIBLE && getAlpha() > 0f) postInvalidateDelayed(16);
    }
}
