package app.phoneagent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Animatable2;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;

import app.phoneagent.VoiceRules.State;

/**
 * The dot itself (spec section 4): pilot's face ball in light glass, with a soft drop shadow, nothing drawn over the face.
 * The face plays ready-made animated WebP pieces (face3d/app/README.md): idle, listen_in > listen (loop) > listen_out,
 * working (blinks only, loops) and done. The mouth never opens. Each piece starts and ends on the resting pose.
 * Battery: when idle the dot shows a still and plays idle once every 30 s, only with the screen on; nothing plays when
 * the phone's "remove animations" is on. Listening adds a 1.5 dp accent ring that swells with the voice.
 */
final class DotView extends View {
    private static final float FRAME = 80f / 56f;      // the picture is 80 dp for a 56 dp ball
    private static final long IDLE_EVERY = 30_000;
    private static final int IDLE = 0, LISTEN_IN = 1, LISTEN = 2, LISTEN_OUT = 3, WORKING = 4, DONE = 5;

    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable still;
    private final AnimatedImageDrawable[] pieces = new AnimatedImageDrawable[6];
    private final Handler main = new Handler(Looper.getMainLooper());
    private AnimatedImageDrawable playing;
    private int playingPiece = -1;
    private State state = State.IDLE;
    private float level, shownLevel, scale = 1f, lean = 1f, orbitAngle;
    private boolean pressedLook, lifted, yourTurn, early;
    private long yourTurnSince;

    private final Runnable idleTick = new Runnable() {
        @Override public void run() {
            main.removeCallbacks(this);
            if (playing == null && state == State.IDLE && canPlay()) play(IDLE);
            main.postDelayed(this, IDLE_EVERY);
        }
    };

    DotView(Context c) {
        super(c);
        rim.setStyle(Paint.Style.STROKE);
        glow.setStyle(Paint.Style.FILL);
        orbit.setStyle(Paint.Style.STROKE);
        orbit.setStrokeCap(Paint.Cap.ROUND);
        orbit.setColor(Tokens.ACCENT);
        Drawable d = null;
        try { d = c.getDrawable(R.drawable.pilot_face); } catch (Exception ignored) { }
        still = d;
        setContentDescription("pilot. tap me to talk.");
        decodePieces(c);
    }

    /** Decodes the pieces off the main thread; until they're ready the still shows. */
    private void decodePieces(Context c) {
        final int done = c.getResources().getIdentifier("pilot_done", "raw", c.getPackageName());
        final int[] ids = { R.raw.pilot_idle, R.raw.pilot_listen_in, R.raw.pilot_listen, R.raw.pilot_listen_out, R.raw.pilot_working, done };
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
                        main.postDelayed(idleTick, 2_000);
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
        AnimatedImageDrawable d = pieces[piece];
        if (playing != null && playing != d) { playing.stop(); playing.setCallback(null); }
        if (d == null || !canPlay()) { playing = null; playingPiece = -1; invalidate(); return; }
        playing = d; playingPiece = piece;
        d.setCallback(this);
        if (d.isRunning()) d.stop();
        d.start();
        android.util.Log.i("PhoneAgent", "TEST face plays " + piece);
        invalidate();
    }

    private void showStill() {
        if (playing != null) { playing.stop(); playing.setCallback(null); }
        playing = null; playingPiece = -1;
        invalidate();
    }

    /** What the face should do for the state it's in now. */
    private void follow() {
        if (state == State.LISTENING) { if (playingPiece != LISTEN_IN && playingPiece != LISTEN) play(pieces[LISTEN_IN] != null ? LISTEN_IN : LISTEN); }
        else if (state == State.WORKING || state == State.THINKING) { if (playingPiece != WORKING) play(WORKING); }
        else if (playingPiece != IDLE && playingPiece != DONE) showStill();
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
        state = s; level = 0;
        if (s != State.LISTENING) early = false;
        setContentDescription(s == State.LISTENING ? "pilot is listening. tap again when you are done."
                : s == State.IDLE ? "pilot. tap me to talk." : "pilot is working. tap me to stop.");
        if (before == State.LISTENING && s != State.LISTENING && pieces[LISTEN_OUT] != null && canPlay()) play(LISTEN_OUT);
        else if (s == State.LISTENING && before != State.LISTENING) play(pieces[LISTEN_IN] != null ? LISTEN_IN : LISTEN);
        else follow();
        invalidate();
    }

    /** A task finished well: the done piece plays once (a small hop), then the face rests. */
    void playDone() { if (pieces[DONE] != null && state == State.IDLE) play(DONE); }

    void setLevel(float l) { level = l; invalidate(); }
    void setPressedLook(boolean p) { pressedLook = p; invalidate(); }
    void setLifted(boolean l) { lifted = l; invalidate(); }
    void setYourTurn(boolean on) { if (on && !yourTurn) yourTurnSince = SystemClock.uptimeMillis(); yourTurn = on; invalidate(); }
    /** Pilot started working while the person still talks: an arc turns around the dot, outside the face. */
    void setEarly(boolean e) { early = e; invalidate(); }

    @Override protected boolean verifyDrawable(Drawable who) { return who == playing || super.verifyDrawable(who); }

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
        float target = lifted ? 1.06f : pressedLook ? 0.94f : 1f;
        scale += (target - scale) * 0.3f;
        float leanTarget = state == State.LISTENING ? 1.04f : 1f;   // listening: leans in a little
        lean += (leanTarget - lean) * 0.2f;
        boolean animating = Math.abs(target - scale) > 0.004f || Math.abs(leanTarget - lean) > 0.004f;
        float r = 26 * d * scale * lean;
        shownLevel += (level - shownLevel) * 0.35f;

        if (yourTurn && state != State.LISTENING) {
            // Their turn (guide mode): a soft accent ring breathes out every 1.6 s.
            float ph = ((SystemClock.uptimeMillis() - yourTurnSince) % 1600) / 1600f;
            glow.setColor(Color.argb((int) (80 * (1 - ph)), 0x5e, 0x6a, 0xd2));
            c.drawCircle(cx, cy, r + (2 + 10 * ph) * d, glow);
        }
        // Drop shadow 0 3 6 rgba(40,42,90,.22) (lifted while dragged), as a soft gradient.
        float blur = (lifted ? 14 : 6) * d, down = (lifted ? 6 : 3) * d;
        int col = Color.argb(lifted ? 70 : 56, 40, 42, 90);
        float sr = r + blur;
        shadow.setShader(new RadialGradient(cx, cy + down, sr, new int[] { col, col, Color.argb(0, 40, 42, 90) },
                new float[] { 0f, Math.max(0f, (r - blur) / sr), 1f }, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy + down, sr, shadow);

        Drawable face = playing != null ? playing : still;
        if (face != null) {
            int fh = (int) (r * FRAME);
            face.setBounds((int) cx - fh, (int) cy - fh, (int) cx + fh, (int) cy + fh);
            face.draw(c);
        } else {
            rim.setStyle(Paint.Style.FILL); rim.setColor(Tokens.ACCENT); c.drawCircle(cx, cy, r, rim); rim.setStyle(Paint.Style.STROKE);
        }
        if (state == State.LISTENING) {
            rim.setColor(Tokens.ACCENT);
            rim.setStrokeWidth(1.5f * d);
            c.drawCircle(cx, cy, r + (2f + 2.5f * shownLevel) * d, rim);
            if (early) {
                orbit.setStrokeWidth(1.5f * d);
                orbitAngle = (orbitAngle + 9f) % 360f;
                float orr = r + 6f * d;
                c.drawArc(new RectF(cx - orr, cy - orr, cx + orr, cy + orr), orbitAngle, 90, false, orbit);
            }
        }
        // Redraw at 30 fps only while the ring or a size change moves; the face pieces redraw themselves.
        boolean moving = animating || state == State.LISTENING || (yourTurn && state != State.LISTENING);
        if (moving && getVisibility() == VISIBLE && getAlpha() > 0f) postInvalidateDelayed(33);
    }
}
