package app.phoneagent;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;





/** Drag-to-close target: a ✕ in a circle that grows when the dot is over it. */
final class CloseTarget {
    private final WindowManager wm;
    private final View v;
    private boolean hot, shown;
    CloseTarget(Context c, WindowManager wm) {
        this.wm = wm;
        v = new View(c) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas cv) {
                float d = getResources().getDisplayMetrics().density, cx = getWidth() / 2f, cy = getHeight() / 2f;
                float r = (hot ? 34 : 28) * d;
                p.setStyle(Paint.Style.FILL);
                p.setColor(hot ? Color.rgb(239, 68, 68) : Color.argb(220, 10, 26, 58));
                cv.drawCircle(cx, cy, r, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3 * d);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(Color.WHITE);
                float s = r * 0.36f;
                cv.drawLine(cx - s, cy - s, cx + s, cy + s, p);
                cv.drawLine(cx + s, cy - s, cx - s, cy + s, p);
            }
        };
        v.setContentDescription("drop me here to hide me");
    }
    void show() {
        if (shown) return;
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        int size = (int) (88 * dm.density);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = dm.widthPixels / 2 - size / 2;
        lp.y = (int) (dm.heightPixels * 0.75f) - size / 2;
        try { wm.addView(v, lp); shown = true; } catch (Exception ignored) { }
        hot = false;
    }
    void setHot(boolean h) { if (h != hot) { hot = h; v.invalidate(); if (h) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); } }
    void hide() { if (shown) { try { wm.removeView(v); } catch (Exception ignored) { } shown = false; } }
}
