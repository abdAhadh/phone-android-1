package app.phoneagent;

import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** What Pilot does on the phone: gestures, typing, keys, and opening apps, settings pages, links, alarms and timers. */
final class PhoneActions {
    private final AgentService svc;
    private final Handler main = new Handler(Looper.getMainLooper());
    PhoneActions(AgentService svc) { this.svc = svc; }


    boolean gesture(Path path, long durationMs) { return gesture(path, durationMs, -1, -1); }

    /**
     * x, y: where the gesture starts. Normally the dot and bubble stay on screen and the touch passes through them.
     * If the touch starts on the dot or the bubble, they are hidden for it instead, so the touch surely reaches the app.
     */
    boolean gesture(Path path, long durationMs, int x, int y) {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, Math.max(1, durationMs)))
                .build();
        // The bubble and the island never take touches, so a gesture only needs the dot out of the way, and only when
        // the gesture goes near it. Anywhere else Pilot's windows are not touched at all (no blink).
        android.graphics.RectF area = new android.graphics.RectF();
        path.computeBounds(area, true);
        final boolean onDot = x >= 0 && svc.overlays.coversDot(x, y);
        final boolean pass = !onDot && svc.overlays.nearDot(area);
        if (onDot) { AgentLog.add("  (the tap is under Pilot's dot: hiding it for the tap)"); svc.overlays.hideForScreenshot(); }
        else if (pass) svc.overlays.passThroughOn();
        svc.overlays.selfGestureStarts();
        final int updatesBefore = Overlays.windowUpdates;
        try {
            boolean sent = svc.dispatchGesture(g, new android.accessibilityservice.AccessibilityService.GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { ok.set(true); done.countDown(); }
                @Override public void onCancelled(GestureDescription d) { done.countDown(); }
            }, main);
            if (!sent) return false;
            AgentService.await(done, durationMs + 3000);
        } finally {
            svc.overlays.selfGestureEnds();
            if (onDot) svc.overlays.showAfterScreenshot(); else if (pass) svc.overlays.passThroughOff();
            if (Tests.on()) {
                final boolean touched = onDot || pass;
                main.postDelayed(new Runnable() { @Override public void run() {
                    int n = Overlays.windowUpdates - updatesBefore;
                    android.util.Log.i("PhoneAgent", n == 0 ? "TEST gesture left Pilot's windows alone"
                            : "TEST gesture changed Pilot's windows " + n + " times" + (touched ? " (it went near the dot)" : ""));
                } }, 120);
            }
        }
        return ok.get();
    }

    boolean tapScreen(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(p, 60, x, y);
    }

    /** A short ring where Pilot tapped (drawn after the tap, so it never gets in the way of the touch). */
    void tapRing(final int x, final int y) {
        main.post(new Runnable() { @Override public void run() { TapRing.show(svc, svc.wm, x, y); } });
    }

    boolean longPressScreen(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(p, 900, x, y);
    }

    boolean swipeScreen(int x1, int y1, int x2, int y2, long ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return gesture(p, ms, x1, y1);
    }

    boolean setText(AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    boolean pressEnter(AccessibilityNodeInfo node) {
        if (node == null) return false;
        // Some apps (Chrome's address bar, for one) ignore the accessibility Enter action. On Android 13+
        // the service can act as the keyboard and run the field's own action (Go, Search, Send, Done).
        if (android.os.Build.VERSION.SDK_INT >= 33 && editorAction()) return true;
        return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
    }

    /** The keyboard action of the focused field (EditorInfo.IME_ACTION_*), or -1 if it can't be read. */
    int imeAction() {
        if (android.os.Build.VERSION.SDK_INT < 33) return -1;
        try {
            android.accessibilityservice.InputMethod im = svc.getInputMethod();
            android.view.inputmethod.EditorInfo ei = im == null ? null : im.getCurrentInputEditorInfo();
            if (ei == null) return -1;
            if ((ei.imeOptions & android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return -1;
            return ei.imeOptions & android.view.inputmethod.EditorInfo.IME_MASK_ACTION;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Runs the focused field's keyboard action, if it has a real one. False if not, so callers fall back. */
    private boolean editorAction() {
        try {
            android.accessibilityservice.InputMethod im = svc.getInputMethod();
            if (im == null) return false;
            android.view.inputmethod.EditorInfo ei = im.getCurrentInputEditorInfo();
            android.accessibilityservice.InputMethod.AccessibilityInputConnection ic = im.getCurrentInputConnection();
            if (ei == null || ic == null) return false;
            int action = ei.imeOptions & android.view.inputmethod.EditorInfo.IME_MASK_ACTION;
            boolean noEnterAction = (ei.imeOptions & android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
            // Only real actions: a plain Enter in a message box would add a new line instead of sending.
            if (noEnterAction || action == android.view.inputmethod.EditorInfo.IME_ACTION_NONE
                    || action == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED) return false;
            ic.performEditorAction(action);
            AgentLog.add("  (keyboard action " + action + ")");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    AccessibilityNodeInfo focusedInput() {
        try {
            for (AccessibilityWindowInfo w : svc.getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                AccessibilityNodeInfo f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (f != null && f.isEditable()) return f;
            }
        } catch (Exception ignored) { }
        AccessibilityNodeInfo r = svc.getRootInActiveWindow();
        return r == null ? null : r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
    }

    boolean globalKey(String key) {
        int a;
        if ("back".equals(key)) a = android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK;
        else if ("home".equals(key)) a = android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME;
        else if ("recents".equals(key)) a = android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS;
        else if ("notifications".equals(key)) a = android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS;
        else return false;
        return svc.performGlobalAction(a);
    }

    private volatile List<String[]> appsCache;
    /** An app was installed or removed: the list is read again the next time it's needed. */
    void appsChanged() { appsCache = null; }
    private volatile long appsAt;

    /** Launcher apps as label to package, cached for a few minutes (reading every app's name can take seconds). */
    List<String[]> launcherApps() {
        List<String[]> c = appsCache;
        if (c != null && System.currentTimeMillis() - appsAt < 5 * 60 * 1000L) return c;
        c = readLauncherApps();
        appsCache = c;
        appsAt = System.currentTimeMillis();
        return c;
    }

    private List<String[]> readLauncherApps() {
        List<String[]> out = new ArrayList<String[]>();
        try {
            PackageManager pm = svc.getPackageManager();
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(i, 0);
            for (ResolveInfo ri : ris) {
                String label = String.valueOf(ri.loadLabel(pm));
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(svc.getPackageName())) continue;
                out.add(new String[]{label, pkg});
            }
        } catch (Exception ignored) { }
        Collections.sort(out, new Comparator<String[]>() {
            @Override public int compare(String[] a, String[] b) { return a[0].compareToIgnoreCase(b[0]); }
        });
        return out;
    }

    /** Opens an app by its name. Returns a message describing what happened. */
    String openApp(String name) {
        String want = name.trim().toLowerCase(Locale.ROOT);
        List<String[]> apps = launcherApps();
        String[] best = null;
        for (String[] a : apps) if (a[0].toLowerCase(Locale.ROOT).equals(want) || a[1].equalsIgnoreCase(want)) { best = a; break; }
        if (best == null) for (String[] a : apps) if (a[0].toLowerCase(Locale.ROOT).startsWith(want)) { best = a; break; }
        if (best == null) for (String[] a : apps) if (a[0].toLowerCase(Locale.ROOT).contains(want)) { best = a; break; }
        if (best == null) {
            // "Google Photos" is labelled "Photos" on most phones: drop the maker's name and match the rest, also
            // against the package name (com.google.android.apps.photos).
            String bare = want.replaceFirst("^(google|samsung|microsoft|android|the)\\s+", "").trim();
            String maker = want.equals(bare) ? "" : want.substring(0, want.indexOf(' '));
            if (!bare.isEmpty() && !bare.equals(want)) {
                for (String[] a : apps) {
                    String l = a[0].toLowerCase(Locale.ROOT), pk = a[1].toLowerCase(Locale.ROOT);
                    if (l.equals(bare) && (maker.isEmpty() || pk.contains(maker) || pk.startsWith("com.android") || pk.startsWith("com.sec"))) { best = a; break; }
                }
                if (best == null) for (String[] a : apps) {
                    String pk = a[1].toLowerCase(Locale.ROOT);
                    if (pk.contains(maker) && (pk.endsWith("." + bare.replace(" ", "")) || pk.contains("." + bare.replace(" ", "") + "."))) { best = a; break; }
                }
                if (best == null) for (String[] a : apps) if (a[0].toLowerCase(Locale.ROOT).equals(bare)) { best = a; break; }
            }
        }
        if (best == null) {
            // Speech often mishears app names ("Swiggy" for "Swish"): offer the closest installed names.
            List<String[]> ranked = new ArrayList<String[]>(apps);
            final String w = want;
            Collections.sort(ranked, new Comparator<String[]>() {
                @Override public int compare(String[] a, String[] b) {
                    return Integer.compare(distance(w, a[0].toLowerCase(Locale.ROOT)), distance(w, b[0].toLowerCase(Locale.ROOT)));
                }
            });
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(3, ranked.size()); i++) { if (i > 0) sb.append(", "); sb.append(ranked.get(i)[0]); }
            return "No installed app is called \"" + name + "\". Closest installed names: " + sb
                    + ". If one of them is clearly what the user meant (a mishearing), open it; if not sure, ask the user; "
                    + "if the app isn't installed, say so or offer to install it from the Play Store.";
        }
        Intent launch = svc.getPackageManager().getLaunchIntentForPackage(best[1]);
        if (launch == null) return "Could not open " + best[0] + ".";
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            svc.startActivity(launch);
            return "Opened " + best[0] + ".";
        } catch (Exception e) {
            return "Could not open " + best[0] + ": " + e.getMessage();
        }
    }

    /** Edit distance between two names, for matching misheard app names. */
    static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int c = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    /** Waits until the screen changes and settles, or up to maxMs. Returns true if something changed. */
    /** The app in front, or "" (cheap: reads only the active window's package). */
    String foregroundPackage() {
        try {
            android.view.accessibility.AccessibilityNodeInfo r = svc.getRootInActiveWindow();
            return r == null || r.getPackageName() == null ? "" : r.getPackageName().toString();
        } catch (Exception e) { return ""; }
    }

    /** After opening something: waits until another app is in front (at most maxMs), then for it to go quiet. */
    void waitForOpen(String fromPkg, long maxMs) {
        long start = System.currentTimeMillis();
        boolean moved = false;
        while (System.currentTimeMillis() - start < maxMs) {
            String now = foregroundPackage();
            if (!now.isEmpty() && !now.equals(fromPkg) && !now.equals(svc.getPackageName())) { moved = true; break; }
            AgentService.sleep(100);
        }
        long left = Math.max(800, maxMs - (System.currentTimeMillis() - start));
        svc.waitForIdle(Math.min(left, 2000), 400);
        AgentLog.add("Timing: " + (moved ? "new app in front after " : "same app, waited ") + (System.currentTimeMillis() - start) + " ms");
    }

    boolean waitForChange(long maxMs, Agent a) throws Agent.StopException {
        long start = System.currentTimeMillis();
        long seen = svc.lastEventAt;
        while (System.currentTimeMillis() - start < maxMs) {
            if (a != null) a.checkStop();
            if (svc.lastEventAt != seen && System.currentTimeMillis() - svc.lastEventAt > 400) return true;
            AgentService.sleep(100);
        }
        return svc.lastEventAt != seen;
    }

    /** Sets an alarm straight in the Clock app. */
    String setAlarm(int hour, int minute, String label) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return "The time must be hour 0-23 and minute 0-59.";
        Intent i = new Intent(android.provider.AlarmClock.ACTION_SET_ALARM)
                .putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                .putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (label != null && !label.trim().isEmpty()) i.putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label.trim());
        try { svc.startActivity(i); } catch (Exception e) { return "This phone's clock app didn't take the alarm (" + e.getMessage() + "). Set it in the Clock app instead."; }
        AgentService.sleep(700);
        return String.format(Locale.US, "OK, the alarm for %02d:%02d was handed to the Clock app.", hour, minute);
    }

    /** Starts a timer straight in the Clock app. */
    String setTimer(int seconds, String label) {
        if (seconds < 1 || seconds > 86399) return "The timer must be 1 to 86399 seconds.";
        Intent i = new Intent(android.provider.AlarmClock.ACTION_SET_TIMER)
                .putExtra(android.provider.AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (label != null && !label.trim().isEmpty()) i.putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label.trim());
        try { svc.startActivity(i); } catch (Exception e) { return "This phone's clock app didn't take the timer (" + e.getMessage() + "). Set it in the Clock app instead."; }
        AgentService.sleep(700);
        return "OK, a timer for " + seconds + " seconds was started in the Clock app.";
    }

    static final String[] SETTINGS_PAGES = {"main", "display", "dark_theme", "night_light", "wifi", "bluetooth", "internet",
            "airplane", "data_usage", "sound", "notifications", "battery", "apps", "storage", "location", "security", "privacy",
            "accessibility", "language", "date_time", "about_phone", "developer", "default_apps"};

    /** Opens one Settings page straight away (falls back to the Settings home page). */
    String openSettings(String page) {
        String a;
        switch (page == null ? "main" : page) {
            case "display": a = android.provider.Settings.ACTION_DISPLAY_SETTINGS; break;
            case "dark_theme": a = "android.settings.DARK_THEME_SETTINGS"; break;
            case "night_light": a = "android.settings.NIGHT_DISPLAY_SETTINGS"; break;
            case "wifi": a = android.provider.Settings.ACTION_WIFI_SETTINGS; break;
            case "bluetooth": a = android.provider.Settings.ACTION_BLUETOOTH_SETTINGS; break;
            case "internet": a = android.provider.Settings.ACTION_WIRELESS_SETTINGS; break;
            case "airplane": a = android.provider.Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
            case "data_usage": a = android.provider.Settings.ACTION_DATA_USAGE_SETTINGS; break;
            case "sound": a = android.provider.Settings.ACTION_SOUND_SETTINGS; break;
            case "notifications": a = "android.settings.NOTIFICATION_SETTINGS"; break;
            case "battery": a = Intent.ACTION_POWER_USAGE_SUMMARY; break;
            case "apps": a = android.provider.Settings.ACTION_APPLICATION_SETTINGS; break;
            case "storage": a = android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS; break;
            case "location": a = android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
            case "security": a = android.provider.Settings.ACTION_SECURITY_SETTINGS; break;
            case "privacy": a = android.provider.Settings.ACTION_PRIVACY_SETTINGS; break;
            case "accessibility": a = android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS; break;
            case "language": a = android.provider.Settings.ACTION_LOCALE_SETTINGS; break;
            case "date_time": a = android.provider.Settings.ACTION_DATE_SETTINGS; break;
            case "about_phone": a = android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS; break;
            case "developer": a = android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS; break;
            case "default_apps": a = android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS; break;
            default: a = android.provider.Settings.ACTION_SETTINGS;
        }
        Intent i = new Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try { svc.startActivity(i); }
        catch (Exception e) {
            if ("dark_theme".equals(page)) return openSettings("display");
            try { svc.startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception ignored) { }
            return "That page isn't on this phone; opened Settings instead.";
        }
        AgentService.sleep(500);
        return "OK, opened the " + page.replace('_', ' ') + " settings page.";
    }

    /** Opens an https address in the browser. */
    String openUrl(String url) {
        String u = url == null ? "" : url.trim();
        if (u.startsWith("sms:") || u.startsWith("smsto:")) {   // a text message chat, with the words filled in
            // sms:NUMBER?body=WORDS is an opaque URI, so Android's query parser refuses it: split it by hand.
            String rest = u.substring(u.indexOf(':') + 1), body = null;
            int q = rest.indexOf('?');
            if (q >= 0) {
                for (String kv : rest.substring(q + 1).split("&"))
                    if (kv.startsWith("body=")) body = android.net.Uri.decode(kv.substring(5).replace("+", " "));
                rest = rest.substring(0, q);
            }
            Intent i = new Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:" + rest)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (body != null) i.putExtra("sms_body", body);
            try { svc.startActivity(i); } catch (Exception e) { return "Could not open Messages: " + e.getMessage(); }
            AgentService.sleep(700);
            return "OK, opened the text message chat. Check the words and the number, then tap Send.";
        }
        if (!u.startsWith("https://") && !u.startsWith("http://")) u = "https://www.google.com/search?q=" + android.net.Uri.encode(u);
        Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { svc.startActivity(i); } catch (Exception e) { return "Could not open the address: " + e.getMessage(); }
        AgentService.sleep(500);
        return "OK, opened " + u + " (in its app if installed, otherwise the browser).";
    }

}
