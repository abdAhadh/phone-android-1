package app.phoneagent;

import android.Manifest;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;


import org.json.JSONArray;

import app.phoneagent.VoiceRules.Mode;
import app.phoneagent.VoiceRules.State;


/** The dot itself: dark blue glass with the Pilot plane; wave bars while listening; a spinner while busy. */
final class DotView extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.drawable.Drawable plane;
    private State state = State.IDLE;
    private float level, shownLevel, angle, phase, scale = 1f;
    private boolean pressedLook, lifted;
    private int shaderKey = 0, shineFor = -1;

    DotView(Context c) {
        super(c);
        setLayerType(LAYER_TYPE_SOFTWARE, null);   // for the soft shadow
        white.setColor(Color.WHITE);
        stroke.setColor(Color.WHITE);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        rim.setStyle(Paint.Style.STROKE);
        glow.setStyle(Paint.Style.FILL);
        android.graphics.drawable.Drawable d = null;
        try { d = c.getDrawable(R.drawable.ic_plane); } catch (Exception ignored) { }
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
        float target = lifted ? 1.08f : (pressedLook || state == State.LISTENING) ? 0.92f : 1f;
        scale += (target - scale) * 0.3f;
        boolean animating = Math.abs(target - scale) > 0.004f;
        float r = 25 * d * scale;
        shownLevel += (level - shownLevel) * 0.35f;

        if (state == State.LISTENING) {   // a soft blue halo that follows the voice
            glow.setColor(Color.argb(72, 56, 189, 248));
            c.drawCircle(cx, cy, r + (4 + 9 * shownLevel) * d, glow);
            if (early) {   // already working on it: a bright arc circles the dot
                orbit.setStyle(Paint.Style.STROKE);
                orbit.setStrokeCap(Paint.Cap.ROUND);
                orbit.setStrokeWidth(2.2f * d);
                orbit.setColor(Color.argb(235, 140, 200, 255));
                orbitAngle = (orbitAngle + 9f) % 360f;
                float orr = r + 6.5f * d;
                c.drawArc(new RectF(cx - orr, cy - orr, cx + orr, cy + orr), orbitAngle, 110, false, orbit);
            }
        }
        int top = state == State.LISTENING ? Color.rgb(36, 66, 138) : Color.rgb(28, 47, 94);
        int key = Math.round(r) * 31 + top;
        if (key != shaderKey) {   // gradients are rebuilt only when the size or colour changes
            shaderKey = key;
            fill.setShader(new LinearGradient(cx - r * 0.6f, cy - r, cx + r * 0.6f, cy + r,
                    new int[] { top, Color.rgb(10, 19, 48), Color.rgb(4, 7, 15) }, new float[] { 0f, 0.55f, 1f },
                    Shader.TileMode.CLAMP));
            rim.setShader(new LinearGradient(cx, cy - r, cx, cy + r, Color.argb(120, 170, 200, 255),
                    Color.argb(30, 140, 180, 255), Shader.TileMode.CLAMP));
            shineFor = -1;
        }
        fill.setShadowLayer((lifted ? 9 : 5) * d, 0, (lifted ? 5 : 2) * d, Color.argb(lifted ? 130 : 100, 2, 6, 20));
        c.drawCircle(cx, cy, r, fill);
        // glass: a light from the top left, and a thin cool rim
        int sk = pressedLook ? 1 : 0;
        if (sk != shineFor) {
            shineFor = sk;
            shine.setShader(new RadialGradient(cx - r * 0.38f, cy - r * 0.62f, r * 1.05f,
                    Color.argb(pressedLook ? 40 : 70, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP));
        }
        c.drawCircle(cx, cy, r, shine);
        rim.setStrokeWidth(1f * d);
        c.drawCircle(cx, cy, r - 0.5f * d, rim);

        if (yourTurn && state != State.LISTENING) {
            // Their turn (guide mode): the plane, and a soft ring that breathes out every 1.6 s.
            float ph = ((android.os.SystemClock.uptimeMillis() - yourTurnSince) % 1600) / 1600f;
            glow.setColor(Color.argb((int) (90 * (1 - ph)), 120, 190, 255));
            c.drawCircle(cx, cy, r + (2 + 10 * ph) * d, glow);
            c.drawCircle(cx, cy, r, fill);
            c.drawCircle(cx, cy, r, shine);
            c.drawCircle(cx, cy, r - 0.5f * d, rim);
            drawPlane(c, cx, cy, r);
            postInvalidateDelayed(33);
            return;
        }
        if (state == State.IDLE) {
            drawPlane(c, cx, cy, r);
        } else if (state == State.LISTENING) {
            phase += 0.22f;
            float bw = 3f * d, gap = 2.6f * d, x0 = cx - 2 * (bw + gap);
            for (int i = 0; i < 5; i++) {
                float wave = 0.5f + 0.5f * (float) Math.sin(phase + i * 1.1f);
                float bh = (5 + (6 + 12 * shownLevel) * wave * (i == 2 ? 1f : i % 2 == 1 ? 0.8f : 0.55f)) * d;
                float x = x0 + i * (bw + gap);
                c.drawRoundRect(new RectF(x - bw / 2, cy - bh / 2, x + bw / 2, cy + bh / 2), bw / 2, bw / 2, white);
            }
        } else {
            stroke.setStrokeWidth(2.4f * d);
            float sr = r * 0.52f;
            angle = (angle + 12f) % 360f;
            stroke.setAlpha(230);
            c.drawArc(new RectF(cx - sr, cy - sr, cx + sr, cy + sr), angle, 260, false, stroke);
            if (state == State.WORKING) {
                float s = r * 0.17f;
                c.drawRoundRect(new RectF(cx - s, cy - s, cx + s, cy + s), 2.5f * d, 2.5f * d, white);
            }
        }
        // 30 frames a second is plenty, and nothing while hidden (screen reads): this view draws in software.
        if ((state != State.IDLE || animating) && getVisibility() == VISIBLE && getAlpha() > 0f) postInvalidateDelayed(33);
    }

    private void drawPlane(Canvas c, float cx, float cy, float r) {
        if (plane == null) { c.drawCircle(cx, cy, r * 0.2f, white); return; }
        float pw = r * 1.08f, ph = pw * 156f / 244f;
        plane.setBounds((int) (cx - pw / 2), (int) (cy - ph / 2 + r * 0.04f), (int) (cx + pw / 2), (int) (cy + ph / 2 + r * 0.04f));
        plane.draw(c);
    }
}
