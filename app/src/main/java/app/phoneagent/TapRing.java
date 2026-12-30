package app.phoneagent;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/** A short ring where Pilot just tapped, so the person can follow what it does. Draws for 520 ms, then goes. */
final class TapRing extends View {
    private static final long MS = 520;
    private final WindowManager wm;
    private final float x, y, d;
    private final long start = SystemClock.uptimeMillis();
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);

    private TapRing(Context c, WindowManager wm, float x, float y) {
        super(c);
        this.wm = wm; this.x = x; this.y = y;
        d = c.getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2.5f * d);
    }

    static void show(Context c, WindowManager wm, int x, int y) {
        if (wm == null) return;
        TapRing v = new TapRing(c, wm, x, y);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        try { wm.addView(v, lp); } catch (Exception ignored) { return; }
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST tap ring at " + x + "," + y);
    }

    @Override protected void onDraw(Canvas c) {
        float t = Math.min(1f, (SystemClock.uptimeMillis() - start) / (float) MS);
        float e = 1f - (1f - t) * (1f - t);   // ease out
        int a = (int) (230 * (1f - t));
        ring.setColor(Color.argb(a, 0x5e, 0x6a, 0xd2));
        fill.setColor(Color.argb((int) (40 * (1f - t)), 0x5e, 0x6a, 0xd2));
        c.drawCircle(x, y, (10 + 22 * e) * d, fill);
        c.drawCircle(x, y, (10 + 22 * e) * d, ring);
        if (t < 1f) postInvalidateOnAnimation();
        else post(new Runnable() { @Override public void run() { try { wm.removeView(TapRing.this); } catch (Exception ignored) { } } });
    }
}
