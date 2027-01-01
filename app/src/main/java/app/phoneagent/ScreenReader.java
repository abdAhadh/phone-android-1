package app.phoneagent;

import android.graphics.Bitmap;
import android.os.Build;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads the screen for the AI: the numbered element list (Pilot's own windows left out) and the screenshot, read at
 * the same time. Only the screenshot hides the dot and bubble, through {@link Overlays}.
 */
final class ScreenReader {
    private static final int MAX_ELEMENTS = 220;
    private static final long TREE_BUDGET_MS = 1500;
    private static final int MAX_LABEL = 100;
    // Screenshots are sized to keep requests under the server's size limit.
    private static final int shotLongEdge = 768;   // 960 cost about 1,400 picture tokens a step; 768 about 400

    private final AgentService svc;
    ScreenReader(AgentService svc) { this.svc = svc; }


    /** Waits until the screen stops changing (or up to maxMs). */
    void waitForIdle(long maxMs) { waitForIdle(maxMs, 300); }

    /** Waits until nothing on screen has changed for quietMs (or up to maxMs). */
    void waitForIdle(long maxMs, long quietMs) {
        long start = System.currentTimeMillis();
        AgentService.sleep(200);
        while (System.currentTimeMillis() - start < maxMs) {
            if (System.currentTimeMillis() - svc.lastEventAt > quietMs) return;
            AgentService.sleep(80);
        }
    }

    /**
     * After an action, instead of a fixed wait: returns as soon as the screen has changed and then been quiet for
     * quietMs ("changed"). If nothing changed within noChangeMs it says so ("no change"); at capMs it goes on anyway
     * ("still changing": an animation, a video, a page still loading). eventBefore: the event time before the action.
     */
    String settle(long eventBefore, long noChangeMs, long quietMs, long capMs) {
        long start = System.currentTimeMillis();
        while (true) {
            long now = System.currentTimeMillis();
            boolean changed = svc.lastEventAt > eventBefore;
            if (changed && now - svc.lastEventAt >= quietMs) return "changed";
            if (!changed && now - start >= noChangeMs) return "no change";
            if (now - start >= capMs) return changed ? "still changing" : "no change";
            AgentService.sleep(30);
        }
    }

    ScreenState capture(boolean withScreenshot) {
        ScreenState s = new ScreenState();
        DisplayMetrics dm = new DisplayMetrics();
        DisplayManager dmgr = (DisplayManager) svc.getSystemService(android.content.Context.DISPLAY_SERVICE);
        Display d = dmgr.getDisplay(Display.DEFAULT_DISPLAY);
        d.getRealMetrics(dm);
        s.screenW = dm.widthPixels;
        s.screenH = dm.heightPixels;
        double f = Math.min(1.0, (double) shotLongEdge / Math.max(s.screenW, s.screenH));
        s.shotW = (int) Math.round(s.screenW * f);
        s.shotH = (int) Math.round(s.screenH * f);

        long t0 = System.currentTimeMillis();
        // Pilot's dot, bubble and pill never hide for a screenshot (hiding them flashed them off and on at every step).
        // Android 14 and later: the screenshot is put together from the apps' own windows, without Pilot's. Otherwise
        // (or if that fails) the whole screen is taken with Pilot on it, and Pilot's own parts are covered over.
        boolean hid = false;   // the element list skips Pilot's own windows, so only a screenshot needs them hidden
        long tHide = System.currentTimeMillis();
        try {
            if (withScreenshot) {
                // The screenshot and the element list are read at the same time, which saves most of a step's wait.
                final int w0 = s.screenW, h0 = s.screenH, sw0 = s.shotW, sh0 = s.shotH;
                final long[] treeMs = {0};
                Thread tree = new Thread("pa-tree") { @Override public void run() { long a = System.currentTimeMillis(); readTree(s); treeMs[0] = System.currentTimeMillis() - a; } };
                tree.start();
                long ts = System.currentTimeMillis();
                takeShot(s);
                long shotMs = System.currentTimeMillis() - ts;
                // The element list doesn't include Pilot's own windows, so the dot and bubble come back now,
                // not after the list is read (on a slow phone that kept them hidden for seconds).
                svc.overlays.showAfterScreenshot();
                hid = false;
                try { tree.join(TREE_BUDGET_MS + 1500); } catch (InterruptedException ignored) { }
                if (tree.isAlive()) { try { tree.join(1500); } catch (InterruptedException ignored) { } }
                if (tree.isAlive() && (s.treeText == null || s.treeText.isEmpty())) {
                    s.treeText = "Foreground app: " + (s.packageName.isEmpty() ? "unknown" : s.packageName)
                            + "\n(the element list could not be read in time; use the screenshot and tap_point)\n";
                }
                boolean covered = s.screenshotNote != null && s.screenshotNote.startsWith("plain grey");
                if (!tree.isAlive() && (s.screenW != w0 || s.screenH != h0 || s.shotW != sw0 || s.shotH != sh0
                        || (s.screenshotNote != null && !covered))) {
                    s.elements.clear();
                    readTree(s);
                } else if (covered && s.treeText != null && !s.treeText.contains(s.screenshotNote)) {
                    s.treeText += "Note: " + s.screenshotNote + "\n";
                }
                AgentLog.add("Timing: hide " + (tHide - t0) + " ms, screenshot " + shotMs + " ms, element list "
                        + (treeMs[0] > 0 ? treeMs[0] + " ms" : "not done") + ", " + s.elements.size() + " elements");
            } else {
                readTree(s);
            }
        } finally {
            if (hid) svc.overlays.showAfterScreenshot();
        }
        return s;
    }

    private static volatile int windowShotFails;
    private static boolean windowShots() { return Build.VERSION.SDK_INT >= 34 && windowShotFails < 3; }

    /**
     * The screen without Pilot's own windows: each other window's own screenshot, drawn where it sits, bottom layer
     * first. Null if any window couldn't be taken (then Pilot falls back to hiding its windows for one screenshot).
     */
    private Bitmap windowsShot(int screenW, int screenH) {
        if (Build.VERSION.SDK_INT < 34) return null;
        List<AccessibilityWindowInfo> ws = new ArrayList<AccessibilityWindowInfo>();
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            Rect r = new Rect();
            w.getBoundsInScreen(r);
            if (w.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && !r.isEmpty()) ws.add(w);
        }
        if (ws.isEmpty()) return null;
        Collections.sort(ws, new Comparator<AccessibilityWindowInfo>() {
            @Override public int compare(AccessibilityWindowInfo a, AccessibilityWindowInfo b) { return a.getLayer() - b.getLayer(); }
        });
        final int n = ws.size();
        final Bitmap[] shots = new Bitmap[n];
        final int[] errs = new int[n];
        final CountDownLatch done = new CountDownLatch(n);
        for (int i = 0; i < n; i++) {
            final int k = i;
            try {
                svc.takeScreenshotOfWindow(ws.get(i).getId(), SHOTS, new android.accessibilityservice.AccessibilityService.TakeScreenshotCallback() {
                    @Override public void onSuccess(android.accessibilityservice.AccessibilityService.ScreenshotResult r) {
                        try {
                            HardwareBuffer hb = r.getHardwareBuffer();
                            Bitmap hw = Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                            if (hw != null) shots[k] = hw.copy(Bitmap.Config.ARGB_8888, false);
                            hb.close();
                        } catch (Exception e) { errs[k] = -1; }
                        done.countDown();
                    }
                    @Override public void onFailure(int code) { errs[k] = code; done.countDown(); }
                });
            } catch (Exception e) { errs[k] = -1; done.countDown(); }
        }
        AgentService.await(done, 1500);
        Bitmap out = Bitmap.createBitmap(screenW, screenH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.BLACK);
        boolean ok = true;
        for (int i = 0; i < n && ok; i++) {
            if (shots[i] != null) {
                Rect r = new Rect();
                ws.get(i).getBoundsInScreen(r);
                c.drawBitmap(shots[i], null, r, null);
            } else if (errs[i] != android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                    && ws.get(i).getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                // A system window (status bar, a phone maker's side panel) that can't be taken is left out;
                // the app's own window can't be.
                AgentLog.add("Window screenshot failed (code " + errs[i] + "); taking the whole screen instead");
                ok = false;
            }
        }
        for (Bitmap b : shots) if (b != null) b.recycle();
        if (!ok) { out.recycle(); return null; }
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST screenshot from " + n + " app windows, Pilot stays on screen");
        return out;
    }

    /** Screenshot results are copied off the main thread, so copying one window's picture never holds up the
     *  element list, the bubble, or the other windows' copies. */
    private static final java.util.concurrent.ExecutorService SHOTS = java.util.concurrent.Executors.newFixedThreadPool(3);

    private void takeShot(final ScreenState s) {
        if (windowShots()) {
            Bitmap w = windowsShot(s.screenW, s.screenH);
            if (w != null) { windowShotFails = 0; useShot(s, w); return; }
            windowShotFails++;
        }
        coverOwn = true;
        for (int attempt = 0; attempt < 2; attempt++) {
            final CountDownLatch done = new CountDownLatch(1);
            final AtomicReference<Bitmap> bmp = new AtomicReference<Bitmap>();
            final int[] err = {0};
            try {
                svc.takeScreenshot(Display.DEFAULT_DISPLAY, SHOTS, new android.accessibilityservice.AccessibilityService.TakeScreenshotCallback() {
                    @Override public void onSuccess(android.accessibilityservice.AccessibilityService.ScreenshotResult r) {
                        try {
                            HardwareBuffer hb = r.getHardwareBuffer();
                            Bitmap hw = Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                            if (hw != null) bmp.set(hw.copy(Bitmap.Config.ARGB_8888, false));
                            hb.close();
                        } catch (Exception e) { err[0] = -1; }
                        done.countDown();
                    }
                    @Override public void onFailure(int code) { err[0] = code; done.countDown(); }
                });
            } catch (Exception e) {
                s.screenshotNote = "screenshot unavailable (" + e.getMessage() + ")";
                return;
            }
            // A phone answers in well under a second; a busy phone (or the test emulator) can take 3 s or more,
            // and a step with no screenshot leaves the AI blind, so wait up to 5 s.
            AgentService.await(done, 5000);
            Bitmap b = bmp.get();
            if (b != null) {
                if (coverOwn) b = coverPilot(b, s);
                coverOwn = false;
                useShot(s, b);
                return;
            }
            if (err[0] == android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) { AgentService.sleep(400); continue; }
            if (err[0] == android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                s.screenshotNote = "this app blocks screenshots (secure screen); only the element list is available";
            } else {
                s.screenshotNote = "screenshot failed (code " + err[0] + ")";
            }
            return;
        }
        s.screenshotNote = "screenshot failed";
    }

    private boolean coverOwn;
    /** A whole-screen shot shows Pilot's dot and bubble: they are covered with plain grey, and the AI is told what that is. */
    private Bitmap coverPilot(Bitmap b, ScreenState s) {
        java.util.List<Rect> own = svc.overlays.ownRects();
        if (own.isEmpty()) return b;
        Bitmap m = b.isMutable() ? b : b.copy(Bitmap.Config.ARGB_8888, true);
        if (m != b) b.recycle();
        Canvas c = new Canvas(m);
        android.graphics.Paint p = new android.graphics.Paint();
        p.setColor(Color.rgb(128, 128, 128));
        for (Rect r : own) c.drawRect(r, p);
        s.screenshotNote = "plain grey boxes in the screenshot are Pilot's own dot and bubble; what is under them is in the element list";
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST screenshot of the whole screen, Pilot stays on screen and is covered in it");
        return m;
    }

    private void useShot(ScreenState s, Bitmap b) {
        // Use the bitmap's real size, in case the display reported differently.
        s.screenW = b.getWidth();
        s.screenH = b.getHeight();
        double f = Math.min(1.0, (double) shotLongEdge / Math.max(s.screenW, s.screenH));
        s.shotW = Math.max(1, (int) Math.round(s.screenW * f));
        s.shotH = Math.max(1, (int) Math.round(s.screenH * f));
        Bitmap small = Bitmap.createScaledBitmap(b, s.shotW, s.shotH, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        small.compress(Bitmap.CompressFormat.JPEG, 62, out);
        s.screenshotB64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        if (small != b) small.recycle();
        b.recycle();
    }

    private void readTree(ScreenState s) {
        List<AccessibilityNodeInfo> roots = new ArrayList<AccessibilityNodeInfo>();
        List<String> windowNames = new ArrayList<String>();
        try {
            List<AccessibilityWindowInfo> ws = new ArrayList<AccessibilityWindowInfo>(svc.getWindows());
            Collections.sort(ws, new Comparator<AccessibilityWindowInfo>() {
                @Override public int compare(AccessibilityWindowInfo a, AccessibilityWindowInfo b) {
                    return a.getLayer() - b.getLayer();
                }
            });
            for (AccessibilityWindowInfo w : ws) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                roots.add(r);
                String kind;
                switch (w.getType()) {
                    case AccessibilityWindowInfo.TYPE_INPUT_METHOD: kind = "keyboard"; break;
                    case AccessibilityWindowInfo.TYPE_SYSTEM: kind = "system"; break;
                    default: kind = "app";
                }
                windowNames.add(kind);
                if (w.isActive() && r.getPackageName() != null) s.packageName = r.getPackageName().toString();
            }
        } catch (Exception ignored) { }
        if (roots.isEmpty()) {
            AccessibilityNodeInfo r = svc.getRootInActiveWindow();
            if (r != null) {
                roots.add(r);
                windowNames.add("app");
                if (r.getPackageName() != null) s.packageName = r.getPackageName().toString();
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Foreground app: ").append(s.packageName.isEmpty() ? "unknown" : s.packageName).append('\n');
        sb.append("Coordinates are pixels in the screenshot (").append(s.shotW).append('x').append(s.shotH).append(").\n");
        if (s.screenshotNote != null) sb.append("Note: ").append(s.screenshotNote).append('\n');
        sb.append("Elements ([id] type \"label\" {flags} @ left,top-right,bottom):\n");
        int[] counter = {0};
        // Web pages can hold thousands of nodes, mostly off screen. Skip what is off screen and stop after a
        // time budget: the screenshot covers the rest, and a slow read was the biggest wait in each step.
        long[] budget = {System.currentTimeMillis() + TREE_BUDGET_MS, 0};
        for (int i = 0; i < roots.size(); i++) {
            if (counter[0] >= MAX_ELEMENTS) break;
            if (roots.size() > 1) sb.append("-- ").append(windowNames.get(i)).append(" window --\n");
            walk(roots.get(i), s, sb, counter, false, 0, budget);
        }
        if (budget[1] < 0) sb.append("(the page is large, so only part of it is listed; use the screenshot and tap_point for the rest)\n");
        else if (counter[0] >= MAX_ELEMENTS) sb.append("(list cut at ").append(MAX_ELEMENTS).append(" elements; scroll or use the screenshot)\n");
        if (counter[0] == 0) sb.append("(no elements could be read on this screen; use the screenshot and tap_point)\n");
        s.treeText = sb.toString();
    }

    private void walk(AccessibilityNodeInfo n, ScreenState s, StringBuilder sb, int[] counter,
                      boolean underLabelledClickable, int depth, long[] budget) {
        if (n == null || depth > 60 || counter[0] >= MAX_ELEMENTS || budget[1] < 0) return;
        budget[1]++;
        if (System.currentTimeMillis() > budget[0]) { budget[1] = -1; return; }
        if (!n.isVisibleToUser()) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        boolean onScreen = r.width() > 1 && r.height() > 1 && r.right > 0 && r.bottom > 0
                && r.left < s.screenW && r.top < s.screenH;
        // A real box that lies wholly off screen: its children are off screen too.
        if (!onScreen && r.width() > 1 && r.height() > 1 && depth > 1) return;

        String text = clean(n.getText());
        String desc = clean(n.getContentDescription());
        String hint = clean(n.getHintText());
        boolean clickable = n.isClickable() || n.isLongClickable();
        boolean editable = n.isEditable();
        boolean scrollable = n.isScrollable();
        boolean checkable = n.isCheckable();

        String label = !text.isEmpty() ? text : desc;
        if (!text.isEmpty() && !desc.isEmpty() && !desc.equals(text)) label = text + " | " + desc;
        if (label.isEmpty() && clickable) label = childText(n, 0, new StringBuilder()).trim();
        if (n.isPassword()) label = "(password field)";
        if (label.length() > MAX_LABEL) label = label.substring(0, MAX_LABEL) + "…";

        boolean actionable = clickable || editable || scrollable || checkable;
        boolean hasText = !text.isEmpty() || !desc.isEmpty();
        boolean include = onScreen && (actionable || (hasText && !underLabelledClickable));

        if (include) {
            ScreenState.Element e = new ScreenState.Element();
            e.id = ++counter[0];
            e.node = n;
            e.screenBounds = new Rect(r);
            e.label = label;
            e.clickable = clickable;
            e.editable = editable;
            e.scrollable = scrollable;
            s.elements.add(e);

            sb.append('[').append(e.id).append("] ").append(shortClass(n));
            if (!label.isEmpty()) sb.append(" \"").append(label).append('"');
            if (editable && !hint.isEmpty() && text.isEmpty()) sb.append(" hint=\"").append(hint).append('"');
            String vid = n.getViewIdResourceName();
            if (vid != null && vid.contains("/") && label.isEmpty()) sb.append(" id=").append(vid.substring(vid.indexOf('/') + 1));
            List<String> flags = new ArrayList<String>();
            if (n.isClickable()) flags.add("tap");
            if (n.isLongClickable()) flags.add("long-press");
            if (editable) flags.add("editable");
            if (scrollable) flags.add("scrollable");
            if (checkable) flags.add(n.isChecked() ? "checked" : "unchecked");
            if (n.isSelected()) flags.add("selected");
            if (n.isFocused()) flags.add("focused");
            if (!n.isEnabled()) flags.add("disabled");
            if (!flags.isEmpty()) sb.append(" {").append(join(flags)).append('}');
            sb.append(" @ ").append(s.toShot(r.left)).append(',').append(s.toShot(r.top))
              .append('-').append(s.toShot(r.right)).append(',').append(s.toShot(r.bottom)).append('\n');
        }
        boolean childFlag = underLabelledClickable || (include && clickable && !label.isEmpty());
        int count = n.getChildCount();
        for (int i = 0; i < count; i++) {
            walk(n.getChild(i), s, sb, counter, childFlag, depth + 1, budget);
        }
    }

    private static String childText(AccessibilityNodeInfo n, int depth, StringBuilder acc) {
        if (n == null || depth > 6 || acc.length() > MAX_LABEL) return acc.toString();
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            String t = clean(c.getText());
            if (t.isEmpty()) t = clean(c.getContentDescription());
            if (!t.isEmpty()) acc.append(t).append(' ');
            childText(c, depth + 1, acc);
        }
        return acc.toString();
    }

    private static String shortClass(AccessibilityNodeInfo n) {
        CharSequence c = n.getClassName();
        if (c == null) return "View";
        String s = c.toString();
        int dot = s.lastIndexOf('.');
        return dot >= 0 ? s.substring(dot + 1) : s;
    }

    private static String clean(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString().replace('\n', ' ').replace('"', '\'').trim();
    }

    private static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(','); b.append(l.get(i)); }
        return b.toString();
    }

}
