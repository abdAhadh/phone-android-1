package app.phoneagent;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * Guide mode's drawing on the screen: a pulsing ring around the thing to tap and a short label next to it.
 * The whole layer lets touches through, so the person taps the real button underneath. Main thread only.
 */
final class GuideOverlay {
    private final Context ctx;
    private final WindowManager wm;
    private final Typeface font;
    private Layer layer;
    private boolean hidden;

    GuideOverlay(Context ctx, WindowManager wm, Typeface font) {
        this.ctx = ctx;
        this.wm = wm;
        this.font = font;
    }

    void point(Rect target, String label) {
        if (layer == null) {
            layer = new Layer(ctx, font);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            try { wm.addView(layer, lp); } catch (Exception e) { AgentLog.add("Could not draw the guide: " + e.getMessage()); layer = null; return; }
        }
        layer.set(target, label);
        layer.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
    }

    void clear() {
        if (layer != null) { try { wm.removeView(layer); } catch (Exception ignored) { } }
        layer = null;
    }

    boolean showing() { return layer != null; }

    void setHidden(boolean h) {
        hidden = h;
        if (layer != null) layer.setVisibility(h ? View.INVISIBLE : View.VISIBLE);
    }

    private static final class Layer extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG), txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Rect target = new Rect();
        private String label = "";
        private final long born = SystemClock.uptimeMillis();
        private int[] screenOffset = new int[2];

        Layer(Context c, Typeface font) {
            super(c);
            float d = getResources().getDisplayMetrics().density;
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2f * d);
            ring.setColor(Tokens.ACCENT);
            glow.setStyle(Paint.Style.STROKE);
            pill.setColor(Tokens.RAISED);
            pill.setShadowLayer(6 * d, 0, 2 * d, Tokens.SHADOW);
            txt.setColor(Tokens.TEXT);
            txt.setTextSize(15 * d);
            txt.setFontFeatureSettings(Tokens.FEATURES);
            txt.setTypeface(Typeface.create(font, 520, false));
        }

        void set(Rect r, String l) { target.set(r); label = l == null ? "" : Style.low(l); invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            getLocationOnScreen(screenOffset);
            RectF r = new RectF(target);
            r.offset(-screenOffset[0], -screenOffset[1]);
            float pad = 8 * d;
            r.inset(-pad, -pad);
            if (r.width() < 56 * d) r.inset(-(56 * d - r.width()) / 2, 0);
            if (r.height() < 56 * d) r.inset(0, -(56 * d - r.height()) / 2);
            float t = ((SystemClock.uptimeMillis() - born) % 1400) / 1400f;
            float rad = Math.min(r.height(), r.width()) / 2f;
            // Pulse: a fading ring that grows outward, then the solid ring.
            float grow = 14 * d * t;
            glow.setStrokeWidth(6 * d * (1 - t) + 1);
            glow.setColor(Color.argb((int) (60 * (1 - t)), 0x5e, 0x6a, 0xd2));
            c.drawRoundRect(new RectF(r.left - grow, r.top - grow, r.right + grow, r.bottom + grow), rad + grow, rad + grow, glow);
            c.drawRoundRect(r, rad, rad, ring);

            if (!label.isEmpty()) {
                float tw = Math.min(txt.measureText(label), getWidth() - 48 * d);
                String shown = label;
                while (txt.measureText(shown) > tw && shown.length() > 4) shown = shown.substring(0, shown.length() - 2);
                if (!shown.equals(label)) shown = shown + "…";
                float pw = txt.measureText(shown) + 28 * d, ph = 36 * d;
                boolean below = r.top < 140 * d || r.bottom + ph + 20 * d < getHeight() * 0.8f;
                float px = Math.max(12 * d, Math.min(getWidth() - pw - 12 * d, r.centerX() - pw / 2));
                float py = below ? r.bottom + 12 * d : r.top - ph - 12 * d;
                c.drawRoundRect(new RectF(px, py, px + pw, py + ph), ph / 2, ph / 2, pill);
                android.graphics.Path a = new android.graphics.Path();
                float ax = Math.max(px + ph / 2, Math.min(px + pw - ph / 2, r.centerX()));
                if (below) { a.moveTo(ax - 7 * d, py + 1); a.lineTo(ax, py - 7 * d); a.lineTo(ax + 7 * d, py + 1); }
                else { a.moveTo(ax - 7 * d, py + ph - 1); a.lineTo(ax, py + ph + 7 * d); a.lineTo(ax + 7 * d, py + ph - 1); }
                a.close();
                c.drawPath(a, pill);
                c.drawText(shown, px + 14 * d, py + ph / 2 - (txt.descent() + txt.ascent()) / 2, txt);
            }
            postInvalidateDelayed(33);
        }
    }
}
