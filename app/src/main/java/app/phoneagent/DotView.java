package app.phoneagent;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;



import app.phoneagent.VoiceRules.State;


/** The dot itself: raised white with the Pilot plane in ink; accent bars while listening; an accent arc while busy. */
final class DotView extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.drawable.Drawable plane;
    private State state = State.IDLE;
    private float level, shownLevel, angle, phase, scale = 1f;
    private boolean pressedLook, lifted;

    DotView(Context c) {
        super(c);
        setLayerType(LAYER_TYPE_SOFTWARE, null);   // for the soft shadow
        white.setColor(Tokens.ACCENT);   // the listening bars
        ink.setColor(Tokens.TEXT);
        stroke.setColor(Tokens.ACCENT);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        rim.setStyle(Paint.Style.STROKE);
        glow.setStyle(Paint.Style.FILL);
        android.graphics.drawable.Drawable d = null;
        try { d = c.getDrawable(R.drawable.ic_plane); } catch (Exception ignored) { }
        if (d != null) { d = d.mutate(); d.setTint(Tokens.TEXT); }   // the plane in ink on white
        plane = d;
        setContentDescription("pilot. tap me to talk.");
    }

    void setState(State s) {
        state = s; level = 0;
        if (s != State.LISTENING) early = false;
        setContentDescription(s == State.LISTENING ? "pilot is listening. tap again when you are done."
                : s == State.IDLE ? "pilot. tap me to talk." : "pilot is working. tap me to stop.");
        invalidate();
    }
    void setLevel(float l) { level = l; invalidate(); }
    void setPressedLook(boolean p) { pressedLook = p; invalidate(); }
    void setLifted(boolean l) { lifted = l; invalidate(); }
    private boolean yourTurn;
    private long yourTurnSince;
    void setYourTurn(boolean on) { if (on && !yourTurn) yourTurnSince = android.os.SystemClock.uptimeMillis(); yourTurn = on; invalidate(); }
    /** Pilot started working while the person still talks: a ring turns around the dot. */
    void setEarly(boolean e) { early = e; invalidate(); }
    private boolean early;
    private final Paint orbit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float orbitAngle;

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
        float d = getResources().getDisplayMetrics().density;
        float target = lifted ? 1.06f : pressedLook ? 0.94f : 1f;
        scale += (target - scale) * 0.3f;
        boolean animating = Math.abs(target - scale) > 0.004f;
        float r = 26 * d * scale;
        shownLevel += (level - shownLevel) * 0.35f;

        // Raised white with a 1 dp line and one soft shadow (lifted only while dragged). No glass, no gloss.
        fill.setColor(Tokens.RAISED);
        fill.setShadowLayer((lifted ? 14 : 7) * d, 0, (lifted ? 6 : 2.5f) * d, lifted ? Color.argb(52, 20, 19, 24) : Tokens.SHADOW);
        c.drawCircle(cx, cy, r, fill);
        rim.setStrokeWidth(1f * d);
        rim.setColor(Tokens.LINE);
        c.drawCircle(cx, cy, r - 0.5f * d, rim);

        if (state == State.LISTENING) {
            // A 1.5 dp accent ring that swells a little with the voice; while already working on it, an arc turns.
            rim.setColor(Tokens.ACCENT);
            rim.setStrokeWidth(1.5f * d);
            c.drawCircle(cx, cy, r + (0.75f + 2.5f * shownLevel) * d, rim);
            if (early) {
                orbit.setStyle(Paint.Style.STROKE);
                orbit.setStrokeCap(Paint.Cap.ROUND);
                orbit.setStrokeWidth(1.5f * d);
                orbit.setColor(Tokens.ACCENT);
                orbitAngle = (orbitAngle + 9f) % 360f;
                float orr = r + 5f * d;
                c.drawArc(new RectF(cx - orr, cy - orr, cx + orr, cy + orr), orbitAngle, 90, false, orbit);
            }
        }

        if (yourTurn && state != State.LISTENING) {
            // Their turn (guide mode): the plane, and a soft accent ring that breathes out every 1.6 s.
            float ph = ((android.os.SystemClock.uptimeMillis() - yourTurnSince) % 1600) / 1600f;
            glow.setColor(Color.argb((int) (80 * (1 - ph)), 0x5e, 0x6a, 0xd2));
            c.drawCircle(cx, cy, r + (2 + 10 * ph) * d, glow);
            c.drawCircle(cx, cy, r, fill);
            rim.setColor(Tokens.LINE); rim.setStrokeWidth(1f * d);
            c.drawCircle(cx, cy, r - 0.5f * d, rim);
            drawPlane(c, cx, cy, r);
            postInvalidateDelayed(33);
            return;
        }
        if (state == State.IDLE) {
            drawPlane(c, cx, cy, r);
        } else if (state == State.LISTENING) {
            phase += 0.22f;
            float bw = 3f * d, gap = 3f * d, x0 = cx - 1.5f * (bw + gap);
            for (int i = 0; i < 4; i++) {
                float wave = 0.5f + 0.5f * (float) Math.sin(phase + i * 1.1f);
                float bh = (6 + (4 + 10 * shownLevel) * wave) * d;
                float x = x0 + i * (bw + gap);
                c.drawRoundRect(new RectF(x - bw / 2, cy - bh / 2, x + bw / 2, cy + bh / 2), bw / 2, bw / 2, white);
            }
        } else {
            // Working: a short accent arc runs round the edge; the stop square sits in the middle.
            stroke.setStrokeWidth(1.5f * d);
            stroke.setColor(Tokens.ACCENT);
            angle = (angle + 8f) % 360f;
            float sr = r - 0.75f * d;
            c.drawArc(new RectF(cx - sr, cy - sr, cx + sr, cy + sr), angle, 72, false, stroke);
            if (state == State.WORKING) {
                float s = 4.5f * d;
                c.drawRoundRect(new RectF(cx - s, cy - s, cx + s, cy + s), 2f * d, 2f * d, ink);
            }
        }
        // 30 frames a second is plenty, and nothing while hidden (screen reads): this view draws in software.
        if ((state != State.IDLE || animating) && getVisibility() == VISIBLE && getAlpha() > 0f) postInvalidateDelayed(33);
    }

    private void drawPlane(Canvas c, float cx, float cy, float r) {
        if (plane == null) { c.drawCircle(cx, cy, r * 0.2f, ink); return; }
        float pw = r * 0.85f, ph = pw * 156f / 244f;
        plane.setBounds((int) (cx - pw / 2), (int) (cy - ph / 2 + r * 0.04f), (int) (cx + pw / 2), (int) (cy + ph / 2 + r * 0.04f));
        plane.draw(c);
    }
}
