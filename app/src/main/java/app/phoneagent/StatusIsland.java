package app.phoneagent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * The small status pill at the top of the screen, around the camera cutout (a "Dynamic Island"): it shows what Pilot
 * is doing while the bubble keeps the person's words. Slim (24 dp, 11 sp text), never takes touches, and grows out of
 * just below the camera cutout and shrinks back. The loader is a small circle; when the task is done it turns into a green dot.
 */
final class StatusIsland {
    // The light look: raised white with a 1 dp line, ink words, the accent for the loader, green when done.
    static final int BG = Tokens.RAISED, TEXT = Tokens.TEXT;
    static final int TRACK = Tokens.LINE, ARC = Tokens.ACCENT, GREEN = Tokens.GREEN;
    private static final float H = 32, ICON = 14, PAD = 10, GAP = 7, END_PAD = 14;   // dp, as on the design canvas
    private static final long DONE_MS = 1100;

    private final Context ctx;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root, pill;
    private Loader loader;
    private View greenDot;
    private TextView text;
    private WindowManager.LayoutParams lp;
    private ValueAnimator widthAnim;
    private int curW;
    private String shown;
    private boolean hidden, done;

    StatusIsland(Context ctx, WindowManager wm) { this.ctx = ctx; this.wm = wm; }

    private int dp(float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics())); }

    private static final PathInterpolator APPLE = new PathInterpolator(.32f, .72f, 0f, 1f);       // quick start, long soft settle
    private static final PathInterpolator SPRINGY = new PathInterpolator(.34f, 1.56f, .64f, 1f);  // a small overshoot

    /** Shows a step ("Opening Messages") with the loader. */
    void step(String s) {
        if (s == null || s.isEmpty()) return;
        main.removeCallbacks(close);
        if (root == null) build();
        if (root == null) return;
        if (done) toWorking();
        if (BubbleRule.sameWords(s, shown)) return;
        // At most one change every 700 ms: quick steps don't make the words churn; the newest words win.
        pendingText = s;
        main.removeCallbacks(showPending);
        long wait = 700 - (android.os.SystemClock.uptimeMillis() - changedAt);
        if (shown == null || wait <= 0) showPending.run(); else main.postDelayed(showPending, wait);
    }

    private String pendingText;
    private long changedAt;
    private final Runnable showPending = new Runnable() {
        @Override public void run() {
            String s = pendingText;
            pendingText = null;
            if (s == null || root == null || BubbleRule.sameWords(s, shown)) return;
            changedAt = android.os.SystemClock.uptimeMillis();
            setText(s);
        }
    };


    /** The task finished: the loader turns into a green dot, "Done" shows briefly, then the pill goes back in. */
    void finished() {
        if (root == null) return;
        main.removeCallbacks(showPending); pendingText = null;
        setText("Done");
        toDone();
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST island done with a green dot");
        main.removeCallbacks(close);
        main.postDelayed(close, DONE_MS);
    }

    /** Gone at once (stopped, or the dot was put away). */
    void clear() { main.removeCallbacks(close); main.removeCallbacks(showPending); pendingText = null; close.run(); }

    void setHidden(boolean h) {
        hidden = h;
        if (root == null) return;
        float a = h ? 0f : 1f;
        if (lp.alpha == a) return;   // unchanged: leave the window (and its spinner) alone
        if (loader != null) { loader.paused = h; if (!h) { loader.last = 0; loader.invalidate(); } }
        lp.alpha = a;   // same as the dot and bubble: the window's alpha, so all hide in one frame
        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
    }

    boolean onScreen() { return root != null && lp.alpha > 0f; }

    void destroy() {
        main.removeCallbacksAndMessages(null);
        if (widthAnim != null) widthAnim.cancel();
        if (root != null) { try { wm.removeView(root); } catch (Exception ignored) { } }
        root = null; pill = null; text = null; shown = null;
    }

    // ------------------------------------------------------------------ building

    private void build() {
        root = new FrameLayout(ctx);
        pill = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(BG);
        bg.setStroke(Math.max(1, dp(1)), Tokens.LINE);
        bg.setCornerRadius(dp(H / 2));
        pill.setBackground(bg);
        pill.setElevation(dp(4));
        pill.setOutlineAmbientShadowColor(Tokens.SHADOW);
        pill.setOutlineSpotShadowColor(Tokens.SHADOW);
        pill.setClipToOutline(true);
        curW = dp(H);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(curW, dp(H), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        pp.topMargin = dp(2);   // room for the shadow
        root.addView(pill, pp);

        loader = new Loader(ctx);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(ICON), dp(ICON), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        ip.leftMargin = dp(PAD);
        pill.addView(loader, ip);
        greenDot = new View(ctx);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(GREEN);
        greenDot.setBackground(g);
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(dp(7), dp(7), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        gp.leftMargin = dp(PAD + (ICON - 7) / 2f);
        pill.addView(greenDot, gp);
        greenDot.setAlpha(0f); greenDot.setScaleX(.3f); greenDot.setScaleY(.3f);
        done = false;

        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        lp = new WindowManager.LayoutParams(Math.min(w, dp(320)), dp(H + 10),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        if (Build.VERSION.SDK_INT >= 30) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        else if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        lp.y = top();
        lp.alpha = hidden ? 0f : 1f;
        pill.setAlpha(0f);
        pill.setScaleY(.6f);
        try { wm.addView(root, lp); } catch (Exception e) { AgentLog.add("Could not show the status pill: " + e.getMessage()); root = null; pill = null; return; }
        pill.animate().alpha(1f).scaleY(1f).setDuration(320).setInterpolator(APPLE).start();
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST island shown at the top, below the camera at y=" + lp.y);
    }

    /**
     * Just below the camera cutout, so the camera never hides it: the bottom of the top cutout (punch hole, notch or
     * pill) from the phone's own display info, or the status bar's height on a phone without one.
     */
    private int top() {
        int below = 0;
        try {
            android.view.WindowInsets in = wm.getCurrentWindowMetrics().getWindowInsets();
            android.view.DisplayCutout cut = in.getDisplayCutout();
            if (cut != null) for (android.graphics.Rect r : cut.getBoundingRects()) if (r.top <= dp(8)) below = Math.max(below, r.bottom);
            if (below == 0) below = in.getInsets(android.view.WindowInsets.Type.statusBars()).top;
        } catch (Throwable ignored) { }
        if (below == 0) {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            below = id > 0 ? ctx.getResources().getDimensionPixelSize(id) : dp(24);
        }
        return below + dp(4);
    }

    // ------------------------------------------------------------------ changes

    /** The new words slide up into place as the old ones slide out, while the pill's width eases to fit. */
    private void setText(String s) {
        shown = s;
        s = Style.low(s);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST island says: " + s);
        final TextView next = new TextView(ctx);
        next.setText(s);
        next.setTextColor(TEXT);
        next.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        next.setLetterSpacing(-0.004f);
        next.setFontFeatureSettings(Tokens.FEATURES);
        next.setSingleLine(true);
        next.setEllipsize(android.text.TextUtils.TruncateAt.END);
        next.setGravity(Gravity.CENTER_VERTICAL);
        if (ctx instanceof AgentService) next.setTypeface(((AgentService) ctx).brandFont(520));
        int max = lp.width - dp(PAD + ICON + GAP + END_PAD) - dp(8);
        next.setMaxWidth(max);
        next.measure(View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED);
        int textW = next.getMeasuredWidth();
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(textW, dp(H), Gravity.LEFT | Gravity.TOP);
        tp.leftMargin = dp(PAD + ICON + GAP);
        pill.addView(next, tp);
        boolean first = text == null;
        if (!first) {
            final TextView gone = text;
            gone.animate().alpha(0f).translationY(-dp(3)).setDuration(200).setInterpolator(APPLE)
                    .withEndAction(new Runnable() { @Override public void run() { if (gone.getParent() != null) ((android.view.ViewGroup) gone.getParent()).removeView(gone); } }).start();
            next.setAlpha(0f); next.setTranslationY(dp(3));
            next.animate().alpha(1f).translationY(0).setDuration(260).setStartDelay(40).setInterpolator(APPLE).start();
        } else {
            next.setAlpha(0f);
            next.animate().alpha(1f).setDuration(220).setStartDelay(120).setInterpolator(APPLE).start();
        }
        text = next;
        widthTo(dp(PAD + ICON + GAP + END_PAD) + textW);
    }

    private void widthTo(int target) {
        if (widthAnim != null) widthAnim.cancel();
        final FrameLayout pl = pill;
        final int from = pl.getLayoutParams().width;
        widthAnim = ValueAnimator.ofInt(from, target);
        widthAnim.setDuration(380);
        widthAnim.setInterpolator(APPLE);
        widthAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) pl.getLayoutParams();
                p.width = (Integer) a.getAnimatedValue();
                if (pl == pill) curW = p.width;
                pl.setLayoutParams(p);
            }
        });
        widthAnim.start();
    }

    /** Loader out (shrinks and fades), green dot in (a small spring), centred on the same spot. */
    private void toDone() {
        done = true;
        loader.animate().alpha(0f).scaleX(.5f).scaleY(.5f).setDuration(220).setInterpolator(APPLE).start();
        greenDot.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(420).setStartDelay(80).setInterpolator(SPRINGY).start();
    }

    private void toWorking() {
        done = false;
        greenDot.animate().alpha(0f).scaleX(.3f).scaleY(.3f).setDuration(160).setStartDelay(0).setInterpolator(APPLE).start();
        loader.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(APPLE).start();
    }

    /** Back into the cutout: the text fades, the pill narrows to a circle and fades. */
    private final Runnable close = new Runnable() {
        @Override public void run() {
            if (root == null) return;
            final FrameLayout r = root;
            if (text != null) text.animate().alpha(0f).setDuration(140).start();
            widthTo(dp(H));
            widthAnim = null;   // the next pill starts its own
            pill.animate().alpha(0f).scaleY(.6f).setDuration(300).setStartDelay(120).setInterpolator(APPLE)
                    .withEndAction(new Runnable() { @Override public void run() { try { wm.removeView(r); } catch (Exception ignored) { } } }).start();
            root = null; pill = null; text = null; shown = null;
        }
    };

    // ------------------------------------------------------------------ the loader

    /** A small ring loader (track plus a quarter arc), 9 dp across inside a 14 dp box, so its spacing is even. */
    static final class Loader extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float a;
        long last;
        volatile boolean paused;   // while the island is hidden for a screenshot
        Loader(Context c) {
            super(c);
            for (Paint p : new Paint[]{track, arc}) { p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); }
            track.setColor(TRACK);
            arc.setColor(ARC);
        }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density, s = Math.min(getWidth(), getHeight());
            track.setStrokeWidth(1.6f * d); arc.setStrokeWidth(1.6f * d);
            float r = 4.5f * d, cx = s / 2f;
            RectF o = new RectF(cx - r, cx - r, cx + r, cx + r);
            c.drawOval(o, track);
            long now = android.os.SystemClock.uptimeMillis();
            if (last > 0) a = (a + (now - last) * 0.4f) % 360f;   // one turn in 0.9 s
            last = now;
            c.drawArc(o, a - 90, 90, false, arc);
            if (isShown() && getAlpha() > 0f && !paused) postInvalidateDelayed(33);   // 30 a second, like the dot's spinner
        }
        @Override public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            if (visible) { last = 0; invalidate(); }
        }
    }
}
