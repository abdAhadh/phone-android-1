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


/**
 * The dot itself (spec section 4): pilot's face ball with its soft drop shadow, nothing drawn over the face.
 * Listening: the face leans in a little and a 1.5 dp accent ring swells with the voice. Working: the face alone
 * (a tap still stops the task; the island shows the step). Dragged: 1.06 and a lifted shadow.
 * The face is a still of the light glass ball until its animated frames arrive.
 */
final class DotView extends View {
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable face;
    private State state = State.IDLE;
    private float level, shownLevel, scale = 1f, lean = 1f, orbitAngle;
    private boolean pressedLook, lifted, yourTurn, early;
    private long yourTurnSince;

    DotView(Context c) {
        super(c);
        setLayerType(LAYER_TYPE_SOFTWARE, null);   // for the soft shadow
        rim.setStyle(Paint.Style.STROKE);
        glow.setStyle(Paint.Style.FILL);
        orbit.setStyle(Paint.Style.STROKE);
        orbit.setStrokeCap(Paint.Cap.ROUND);
        orbit.setColor(Tokens.ACCENT);
        shadow.setColor(Color.argb(1, 255, 255, 255));
        Drawable d = null;
        try { d = c.getDrawable(R.drawable.pilot_face); } catch (Exception ignored) { }
        face = d;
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
    void setYourTurn(boolean on) { if (on && !yourTurn) yourTurnSince = SystemClock.uptimeMillis(); yourTurn = on; invalidate(); }
    /** Pilot started working while the person still talks: an arc turns around the dot, outside the face. */
    void setEarly(boolean e) { early = e; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
        float d = getResources().getDisplayMetrics().density;
        float target = lifted ? 1.06f : pressedLook ? 0.94f : 1f;
        scale += (target - scale) * 0.3f;
        float leanTarget = state == State.LISTENING ? 1.06f : 1f;   // listening: leans in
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
        // Drop shadow 0 3 6 rgba(40,42,90,.22) (lifted while dragged).
        shadow.setShadowLayer((lifted ? 14 : 6) * d, 0, (lifted ? 6 : 3) * d, Color.argb(lifted ? 70 : 56, 40, 42, 90));
        c.drawCircle(cx, cy, r - 1f * d, shadow);
        if (face != null) {
            face.setBounds((int) (cx - r), (int) (cy - r), (int) (cx + r), (int) (cy + r));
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
        // 30 frames a second only while something moves, and nothing while hidden: this view draws in software.
        boolean moving = animating || state == State.LISTENING || (yourTurn && state != State.LISTENING);
        if (moving && getVisibility() == VISIBLE && getAlpha() > 0f) postInvalidateDelayed(33);
    }
}
