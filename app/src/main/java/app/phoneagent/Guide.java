package app.phoneagent;

import android.graphics.Rect;

import org.json.JSONObject;

import java.util.regex.Pattern;

/**
 * Guide mode: Pilot circles what to tap and the person does it. Waits for the person to act, keeps the circle on
 * its target when they only scroll (no new AI call), and lets Pilot tap past setup screens itself.
 */
final class Guide {
    private Guide() {}

    /** point_at: circles the next thing to tap and waits until the person acts (a scroll alone is not an answer). */
    static String pointAt(Agent agent, AgentService svc, Session session, JSONObject in, ScreenState screen) throws Exception {
        if (!session.guideOnly && !agent.guideAsked()) {
            android.util.Log.i("PhoneAgent", "TEST point_at refused: not a how-to request");
            return "Not run: the user asked you to do this, not to be shown how. Do it yourself with tap and the other actions, "
                    + "all the way to the result.";
        }
        if (in.optInt("element_id", -1) <= 0 && screen.toScreenY(in.optInt("y")) < screen.screenH * 0.05) {
            return "Not run: that is the status bar. Point only at something in an app; use open_settings to get to a setting.";
        }
        {
            Rect r;
            String label = in.optString("label", "").trim();
            String explain = in.optString("explanation", "").trim();
            String target = "";
            if (in.has("element_id") && in.optInt("element_id", -1) > 0) {
                ScreenState.Element e = screen.byId(in.optInt("element_id"));
                if (e == null) return "There is no element " + in.optInt("element_id") + " on this screen.";
                r = new Rect(e.screenBounds);
                target = e.label == null ? "" : e.label;
            } else if (in.has("x") && in.has("y")) {
                int x = screen.toScreenX(in.getInt("x")), y = screen.toScreenY(in.getInt("y"));
                if (y < (int) (40 * svc.getResources().getDisplayMetrics().density))
                    return "Not shown: point only at something the user can tap on the screen, not the status bar or a swipe. "
                            + "If the next step needs a swipe, take the user to that page with open_settings or open_app instead.";
                int h = (int) (28 * svc.getResources().getDisplayMetrics().density);
                r = new Rect(x - h, y - h, x + h, y + h);
            } else {
                return "Give element_id, or x and y.";
            }
            android.util.Log.i("PhoneAgent", "GUIDE_AT " + r.centerX() + " " + r.centerY());
            long since = System.currentTimeMillis();
            // The bubble says what to do, in plain words, and the dot stops spinning: it's their turn, not Pilot's.
            String say = label.isEmpty() ? explain : (explain.isEmpty() || explain.equalsIgnoreCase(label) ? label : label + ". " + explain);
            svc.showGuide(r, label, say.isEmpty() ? "Tap the circled spot." : say);
            svc.yourTurn(true);
            String what = null;
            long end = since + 90000, lastLook = since;
            ScreenState base = svc.capture(false);   // the screen as Pilot pointed (read the same way as below; moves with scrolls)
            try {
                while (System.currentTimeMillis() < end) {
                    agent.checkStop();
                    what = svc.userActionSince(since);
                    if ("scrolled".equals(what) || "opened a new screen".equals(what)) {
                        // A scroll isn't an answer: keep the circle on its target without asking the AI again. Some
                        // apps report a scroll as a new screen, so a "new screen" that is mostly the same screen counts too.
                        svc.waitForIdle(500);
                        ScreenState now = svc.capture(false);
                        // A "new screen" counts as a scroll only if nothing on it changed but positions (a switch that
                        // turned on changes it); real scrolls are reported as such.
                        if (!"scrolled".equals(what) && !sameText(base, now)) break;
                        base = now;
                        ScreenState.Element moved = target.isEmpty() ? null : now.byLabel(target);
                        if (moved == null && !target.isEmpty()) { what = "scrolled, and the circled item left the screen"; break; }
                        if (moved != null) {
                            svc.moveGuide(new Rect(moved.screenBounds), label);
                            android.util.Log.i("PhoneAgent", "GUIDE_MOVED " + moved.screenBounds.centerX() + " " + moved.screenBounds.centerY());
                        }
                        android.util.Log.i("PhoneAgent", "Guide: you scrolled, so I kept the circle on " + (target.isEmpty() ? "the spot" : target) + " without asking the AI again");
                        since = System.currentTimeMillis();
                        what = null;
                        continue;
                    }
                    if (what != null || !agent.noMessages()) break;
                    // Every few seconds, look for a change that sent no event (some switches and pages don't).
                    if (System.currentTimeMillis() - lastLook > 6000) {
                        lastLook = System.currentTimeMillis();
                        ScreenState now = svc.capture(false);
                        if (!sameText(base, now)) {
                            // The circled item is still there (the page only moved, e.g. a scroll that sent no scroll
                            // event): keep the circle on it, no new AI call. Otherwise the screen really changed.
                            ScreenState.Element still = target.isEmpty() ? null : now.byLabel(target);
                            ScreenState.Element was = target.isEmpty() ? null : base.byLabel(target);
                            boolean sameState = still != null && was != null && (still.node == null || was.node == null || still.node.isChecked() == was.node.isChecked());
                            if (sameState && sameSwitches(base, now) && sameLabels(base, now)) {
                                svc.moveGuide(new Rect(still.screenBounds), label);
                                android.util.Log.i("PhoneAgent", "GUIDE_MOVED " + still.screenBounds.centerX() + " " + still.screenBounds.centerY());
                                android.util.Log.i("PhoneAgent", "Guide: the page moved, so I kept the circle on " + target + " without asking the AI again");
                                base = now;
                                continue;
                            }
                            what = "changed the screen"; break;
                        }
                    }
                    AgentService.sleep(150);
                }
            } finally {
                svc.yourTurn(false);
            }
            if (what != null) svc.waitForIdle(1500);
            svc.clearGuide();
            if (what != null) { AgentLog.add("Guide: you " + what); return "The user " + what + "."; }
            if (!agent.noMessages()) return "The user spoke instead of tapping (see below).";
            return "The user did nothing for 90 seconds. Ask whether they want help, or call finish.";
        }
    }

    /** Labels that many pages share (setup and navigation buttons): they say nothing about which page this is. */
    private static final Pattern COMMON = Pattern.compile(
            "(?i)^(let'?s go|get started|start|next|skip|continue|got it|ok|okay|not now|no thanks|maybe later|later|close|"
            + "dismiss|done|back|navigate up|more options|cancel|search|menu|home)$");

    /** Mostly the same labels (a scrolled page keeps most of them; a new page doesn't). */
    static boolean sameLabels(ScreenState a, ScreenState b) { return sameLabels(labels(a), labels(b)); }

    private static java.util.Set<String> labels(ScreenState s) {
        java.util.Set<String> l = new java.util.HashSet<String>();
        for (ScreenState.Element e : s.elements) if (e.label != null && !e.label.isEmpty()) l.add(e.label);
        return l;
    }

    /** Plain version for unit tests: shared setup and navigation labels don't count; most of the rest must match. */
    static boolean sameLabels(java.util.Set<String> a, java.util.Set<String> b) {
        java.util.Set<String> la = new java.util.HashSet<String>(), lb = new java.util.HashSet<String>();
        for (String l : a) if (!COMMON.matcher(l.trim()).matches()) la.add(l);
        for (String l : b) if (!COMMON.matcher(l.trim()).matches()) lb.add(l);
        if (la.isEmpty() || lb.isEmpty()) return false;
        int common = 0;
        for (String l : lb) if (la.contains(l)) common++;
        return common >= 0.7 * Math.min(la.size(), lb.size());
    }

    /** Every switch and checkbox is in the same state (a toggle whose switch is its own element counts too). */
    static boolean sameSwitches(ScreenState a, ScreenState b) { return switches(a).equals(switches(b)); }

    private static java.util.List<Boolean> switches(ScreenState s) {
        java.util.List<Boolean> l = new java.util.ArrayList<Boolean>();
        for (ScreenState.Element e : s.elements) if (e.node != null && e.node.isCheckable()) l.add(e.node.isChecked());
        return l;
    }

    /** The same elements with the same labels and states, ignoring where they are. */
    static boolean sameText(ScreenState a, ScreenState b) {
        return a.treeText != null && b.treeText != null
                && a.treeText.replaceAll("[0-9]+", "").equals(b.treeText.replaceAll("[0-9]+", ""));
    }

    private static final Pattern SETUP = Pattern.compile(
            "^(let'?s go|get started|start|next|skip|continue|got it|ok|okay|not now|no thanks|maybe later|later|close|dismiss|done)$",
            Pattern.CASE_INSENSITIVE);
    /** In guide mode Pilot still taps past welcome and setup screens itself; it points only at the steps that teach. */
    static boolean isSetupTap(String name, JSONObject in, ScreenState screen) {
        if (!"tap".equals(name)) return false;
        ScreenState.Element e = screen.byId(in.optInt("element_id", -1));
        return e != null && e.label != null && SETUP.matcher(e.label.trim().replaceAll("[.!’]", "'")).matches();
    }

}
