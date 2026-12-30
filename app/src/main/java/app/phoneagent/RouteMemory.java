package app.phoneagent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Locale;

/**
 * Routes that worked: the steps of a finished task, kept on this phone and keyed by the request's words. The next
 * time the same request comes, Pilot replays the steps without asking the AI for each one, checking that every
 * element it taps is still there (by its label and place). If the screen looks different, it stops and the AI
 * carries on from there. Only taps, typing, keys, scrolls and opening apps, links and Settings pages are kept;
 * a step that needs a yes still asks for it when replayed.
 */
final class RouteMemory {
    private static final int MAX_ROUTES = 40, MAX_STEPS = 15;
    static final java.util.Set<String> KEPT = new java.util.HashSet<String>(java.util.Arrays.asList(
            "open_app", "open_settings", "open_url", "tap", "type_text", "press_key", "scroll", "long_press"));

    static String key(String request) {
        if (request == null) return "";
        return request.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ")
                .replaceAll("\\b(please|hey|pilot|okay|ok|can you|could you|um|uh)\\b", " ").replaceAll("\\s+", " ").trim();
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "routes.json"); }

    private static synchronized JSONObject all(Context c) {
        try {
            File f = file(c);
            if (!f.exists()) return new JSONObject();
            byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
            return new JSONObject(new String(b, "UTF-8"));
        } catch (Exception e) { return new JSONObject(); }
    }

    private static synchronized void write(Context c, JSONObject o) {
        try { java.nio.file.Files.write(file(c).toPath(), o.toString().getBytes("UTF-8")); } catch (Exception ignored) { }
    }

    /** The saved steps for this request, or null. */
    static JSONArray get(Context c, String request) {
        String k = key(request);
        if (k.split(" ").length < 3) return null;   // "open settings" and the like: too short to be sure it's the same task
        JSONObject r = all(c).optJSONObject(k);
        return r == null ? null : r.optJSONArray("steps");
    }

    static synchronized void save(Context c, String request, JSONArray steps) {
        String k = key(request);
        if (k.isEmpty() || steps == null) return;
        // The same step twice in a row (tapped again because the page opened slowly) is kept once.
        JSONArray clean = new JSONArray();
        String last = "";
        for (int i = 0; i < steps.length(); i++) { String t = String.valueOf(steps.opt(i)); if (!t.equals(last)) clean.put(steps.opt(i)); last = t; }
        steps = clean;
        if (steps.length() < 2 || steps.length() > MAX_STEPS) return;
        JSONObject o = all(c);
        try {
            o.put(k, new JSONObject().put("steps", steps).put("at", System.currentTimeMillis()));
            // Keep the newest few.
            while (o.length() > MAX_ROUTES) {
                String oldest = null; long t = Long.MAX_VALUE;
                for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                    String n = it.next(); long a = o.optJSONObject(n) == null ? 0 : o.optJSONObject(n).optLong("at");
                    if (a < t) { t = a; oldest = n; }
                }
                if (oldest == null) break;
                o.remove(oldest);
            }
        } catch (Exception ignored) { }
        write(c, o);
    }

    static synchronized void forget(Context c, String request) {
        JSONObject o = all(c);
        if (o.remove(key(request)) != null) write(c, o);
    }

    static synchronized void forgetAll(Context c) { file(c).delete(); }

    /** One step to keep: the action, and for an element, its label, place and kind instead of its id. */
    static JSONObject step(String name, JSONObject input, ScreenState screen) {
        if (!KEPT.contains(name)) return null;
        try {
            JSONObject a = new JSONObject(input.toString());
            int id = a.optInt("element_id", -1);
            if (id > 0) {
                ScreenState.Element e = screen == null ? null : screen.byId(id);
                if (e == null) return null;
                a.remove("element_id");
                a.put("_label", e.label == null ? "" : e.label).put("_x", e.screenBounds.centerX()).put("_y", e.screenBounds.centerY())
                        .put("_edit", e.editable);
            }
            return new JSONObject().put("name", name).put("args", a);
        } catch (Exception e) { return null; }
    }

    /** Finds a kept step's element on this screen; null if it isn't there. */
    static ScreenState.Element find(ScreenState now, JSONObject args) {
        if (now == null || !args.has("_x")) return null;
        ScreenState.Element was = new ScreenState.Element();
        was.label = args.optString("_label", "");
        was.editable = args.optBoolean("_edit", false);
        int x = args.optInt("_x"), y = args.optInt("_y");
        was.screenBounds = new android.graphics.Rect(x - 1, y - 1, x + 1, y + 1);
        return Actions.sameElement(now, was);
    }
}
