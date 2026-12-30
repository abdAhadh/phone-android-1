package app.phoneagent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * "What I know about you" on the home screen: Pilot's notes on the phone, summed up in a few short points (his ask:
 * concise pointers, sub-points allowed, never the names of the notes files). The AI writes the summary once each
 * time the notes change; until then, or with no connection, the notes' own lines show.
 */
final class MemorySummary {
    private MemorySummary() {}
    /** Bumped when the summary's shape changes, so the old cached one is written again. v2: groups. */
    private static final String KEY = "g2:";

    static final class Point {
        final String text; final List<String> sub;
        Point(String t, List<String> s) { text = t; sub = s; }
    }

    /** The notes as one text, without the request log (that's what was asked, not what Pilot knows). */
    private static String notes(Context c) {
        StringBuilder b = new StringBuilder();
        for (String f : Memory.list(c)) {
            if (Memory.RECENT.equals(f)) continue;
            String t = Memory.read(c, f);
            if (t == null || t.trim().isEmpty()) continue;
            String about = Memory.USER.equals(f) ? "About the person" : "Notes on the app " + f.substring(5, f.length() - 3).replace('-', ' ');
            b.append("## ").append(about).append('\n').append(t.trim()).append("\n\n");
        }
        return b.toString().trim();
    }

    /** The summary to show now (cached), or null if Pilot knows nothing yet. Fast: no network. */
    static List<Point> cached(Context c) {
        String n = notes(c);
        if (n.isEmpty()) return null;
        String key = KEY + n.hashCode();
        if (key.equals(Prefs.memSummaryKey(c))) {
            List<Point> p = parse(Prefs.memSummary(c));
            if (p != null && !p.isEmpty()) return p;
        }
        return plain(n);
    }

    /** Writes a new summary if the notes changed since the last one. Slow (one AI call): call off the main thread. */
    static void refresh(Context c) {
        String n = notes(c);
        if (n.isEmpty()) return;
        String key = KEY + n.hashCode();
        if (key.equals(Prefs.memSummaryKey(c))) return;
        try {
            String system = "You are Pilot, an assistant that uses the apps on this person's phone for them. Below are your own notes. "
                    + "Sum up what you know about the person for them to read, speaking to them as \"you\", in plain everyday words, all lowercase. "
                    + "Reply with JSON only: {\"groups\":[{\"group\":\"...\",\"points\":[\"...\"]}]}. Use only these groups, in this order, "
                    + "and leave out a group with nothing in it: \"about you\", \"your routine\", \"how you like things\", \"people\", \"your apps\". "
                    + "At most 4 points in a group, each under 10 words, said as a plain fact (\"mom is saved as ammi\"). "
                    + "Leave out file names, anything technical about screens or buttons, "
                    + "and any number that looks like a card, account, ID or code. If the notes hold nothing about them, reply {\"groups\":[]}.";
            JSONObject body = new JSONObject()
                    .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))))
                    .put("contents", new JSONArray().put(new JSONObject().put("role", "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", n)))))
                    .put("generationConfig", new JSONObject().put("maxOutputTokens", 1200));
            Route route = new Route(c);
            Http.Result r = Http.send("POST", route.geminiUrl(Prefs.modelId(c)), route.auth(), body.toString(), 30000);
            if (r.code != 200) { AgentLog.add("Memory summary: the server answered " + r.code); return; }
            JSONArray parts = new JSONObject(r.body).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts");
            StringBuilder t = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) t.append(parts.getJSONObject(i).optString("text"));
            String json = t.toString();
            int a = json.indexOf('{'), z = json.lastIndexOf('}');
            if (a < 0 || z <= a) return;
            json = json.substring(a, z + 1);
            if (parse(json) == null) return;
            Prefs.setMemSummary(c, key, json);
            AgentLog.add("Memory summary: updated");
            if (Tests.on()) AgentLog.add("TEST memory summary: " + json.replace("\n", " "));
        } catch (Exception e) {
            AgentLog.add("Memory summary: couldn't write it (" + e.getMessage() + ")");
        }
    }

    static List<Point> parse(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(json);
            List<Point> out = new ArrayList<Point>();
            JSONArray g = root.optJSONArray("groups");
            if (g != null) {
                // Each group is a Point: its name, and its points as the sub lines.
                for (int i = 0; i < g.length() && i < 6; i++) {
                    JSONObject o = g.getJSONObject(i);
                    String name = o.optString("group").trim();
                    List<String> pts = new ArrayList<String>();
                    JSONArray s = o.optJSONArray("points");
                    if (s != null) for (int k = 0; k < s.length() && k < 5; k++) { String x = s.optString(k).trim(); if (!x.isEmpty()) pts.add(x); }
                    if (!name.isEmpty() && !pts.isEmpty()) out.add(new Point(name, pts));
                }
                return out;
            }
            JSONArray a = root.getJSONArray("points");
            for (int i = 0; i < a.length() && i < 10; i++) {
                JSONObject o = a.getJSONObject(i);
                String p = o.optString("point").trim();
                if (p.isEmpty()) continue;
                List<String> sub = new ArrayList<String>();
                JSONArray s = o.optJSONArray("sub");
                if (s != null) for (int k = 0; k < s.length() && k < 5; k++) { String x = s.optString(k).trim(); if (!x.isEmpty()) sub.add(x); }
                out.add(new Point(p, sub));
            }
            return out;
        } catch (Exception e) { return null; }
    }

    /** Before the AI summary: the notes' own lines, about the person first, then one point per app. */
    static List<Point> plain(String notes) {
        List<Point> out = new ArrayList<Point>();
        Point about = new Point("about you", new ArrayList<String>());
        out.add(about);
        Point cur = about;
        for (String line : notes.split("\n")) {
            String l = line.trim();
            if (l.startsWith("## ")) {
                String h = l.substring(3);
                if (h.startsWith("Notes on the app ")) { cur = new Point("in " + h.substring(17), new ArrayList<String>()); out.add(cur); }
                else cur = about;
                continue;
            }
            l = l.replaceAll("^[-*•\\d.)\\s]+", "").replaceAll("^#+\\s*", "").trim();
            if (l.isEmpty()) continue;
            if (l.length() > 90) l = l.substring(0, 87).replaceAll("\\s+\\S*$", "") + "…";
            if (cur.sub.size() < 4) cur.sub.add(l);
        }
        for (int i = out.size() - 1; i >= 0; i--) if (out.get(i).sub.isEmpty()) out.remove(i);
        while (out.size() > 10) out.remove(out.size() - 1);
        return out;
    }
}
