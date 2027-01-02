package app.phoneagent;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Pattern;

/**
 * Runs the one action the model picked: taps, typing, scrolling, the shortcut tools, questions and memory. Asks
 * Allow before a risky step and keeps the double-send guard. One per run.
 */
final class Actions {
    static final Pattern RISKY = Pattern.compile(
            "\\b(send|pay|payment|buy|purchase|order|checkout|check out|place order|delete|remove|"
            + "confirm|book|transfer|post|publish|submit|subscribe|uninstall|call|reply|share|"
            + "accept|sign|donate|unfollow|block|report|"
            + "cancel (?:my |the |your )?(?:subscription|order|booking|membership|plan|ride|trip|reservation|account|payment))\\b",
            Pattern.CASE_INSENSITIVE);
    /** Actions that work on a locked phone (called up from the lock screen). Everything else waits for an unlock. */
    private static final java.util.Set<String> NO_PHONE_NEEDED = new java.util.HashSet<String>(java.util.Arrays.asList(
            "say", "ask_user", "read_memory", "write_memory", "finish"));

    private final Agent agent;
    private final AgentService svc;
    private final Session session;

    Actions(Agent agent, AgentService svc, Session session) { this.agent = agent; this.svc = svc; this.session = session; }

    // ------------------------------------------------------------------ actions

    /** Set by a shortcut tool called with then_finish: the run ends with this message if the action works. */
    String finishAfter;

    private static final java.util.Set<String> STEP_TOOLS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "tap", "type_text", "press_key", "scroll", "long_press"));

    /**
     * Several actions from one AI answer, on the screen the AI saw (fill a field and tap Send, fill two fields). Each
     * later step's element is found again on the screen as it is now, by its label and place; if it is gone (the
     * screen changed), the rest is left for the AI to decide. Every step goes through the same checks as on its own,
     * Allow included.
     */
    private String doSteps(JSONObject in, ScreenState screen) throws Exception {
        JSONArray st = in.optJSONArray("steps");
        if (st == null || st.length() == 0) return "No steps given.";
        StringBuilder out = new StringBuilder();
        ScreenState cur = screen;
        int n = Math.min(4, st.length());
        for (int i = 0; i < n; i++) {
            JSONObject s = st.optJSONObject(i);
            String tool = s == null ? "" : s.optString("tool", "");
            if (!STEP_TOOLS.contains(tool)) { out.append("Step ").append(i + 1).append(": ").append(tool).append(" can't be part of do_steps; stopped. "); break; }
            JSONObject a = new JSONObject(s.toString());
            a.remove("tool");
            if (!a.has("status")) a.put("status", in.optString("status", ""));
            int id = a.optInt("element_id", -1);
            if (i > 0 && id > 0) {
                svc.waitForIdle(900);
                ScreenState now = svc.capture(false);
                ScreenState.Element was = screen.byId(id), match = sameElement(now, was);
                if (match == null) { out.append("Stopped before step ").append(i + 1).append(": its element isn't on the screen any more. "); break; }
                a.put("element_id", match.id);
                cur = now;
            }
            String r = execute(tool, a, cur);
            AgentLog.add("  step " + (i + 1) + " of " + n + ": " + tool + " -> " + r);
            out.append("Step ").append(i + 1).append(" (").append(tool).append("): ").append(r).append(" ");
            String low = r.toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("not run") || low.contains("did not go through") || low.contains("there is no element")
                    || low.contains("declined") || low.contains("said no")) break;
        }
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST several actions from one AI answer: " + n);
        return out.toString().trim();
    }

    /** "Screen timeout Not set" and "Screen timeout After 10 minutes": the same row with a different summary. */
    static boolean sameLead(String a, String b) {
        String[] x = a.toLowerCase(java.util.Locale.ROOT).trim().split("\\s+"), y = b.toLowerCase(java.util.Locale.ROOT).trim().split("\\s+");
        int n = 0;
        while (n < x.length && n < y.length && x[n].equals(y[n])) n++;
        return n >= 2 || (n == 1 && x[0].length() >= 5 && (x.length == 1 || y.length == 1));
    }

    /** The element on the new screen that is the same as one on the old screen: same label, about the same place. */
    static ScreenState.Element sameElement(ScreenState now, ScreenState.Element was) {
        if (now == null || was == null) return null;
        ScreenState.Element best = null;
        long bestD = Long.MAX_VALUE;
        for (ScreenState.Element e : now.elements) {
            boolean sameLabel = was.label != null && !was.label.isEmpty() && e.label != null && !e.label.isEmpty()
                    && (was.label.equalsIgnoreCase(e.label) || (Math.min(was.label.length(), e.label.length()) >= 4
                        && (e.label.toLowerCase(java.util.Locale.ROOT).startsWith(was.label.toLowerCase(java.util.Locale.ROOT))
                            || was.label.toLowerCase(java.util.Locale.ROOT).startsWith(e.label.toLowerCase(java.util.Locale.ROOT))))
                        || (sameLead(was.label, e.label) && Math.abs(e.screenBounds.centerY() - was.screenBounds.centerY()) < 150));
            long dx = e.screenBounds.centerX() - was.screenBounds.centerX(), dy = e.screenBounds.centerY() - was.screenBounds.centerY();
            long d = dx * dx + dy * dy;
            boolean near = d < 60L * 60L;
            if ((sameLabel && d < 400L * 400L) || (near && (was.label == null || was.label.isEmpty()) && e.editable == was.editable)) {
                if (d < bestD) { bestD = d; best = e; }
            }
        }
        return best;
    }

    String execute(String name, JSONObject in, ScreenState screen) throws Exception {
        if (!NO_PHONE_NEEDED.contains(name) && !svc.awaitUnlock(agent)) {
            return "The phone is still locked: the user didn't unlock it. Finish and say the task waits for an unlock.";
        }
        if ("say".equals(name)) {
            String m = in.optString("message", "").trim();
            if (m.isEmpty()) return "Nothing to show.";
            svc.agentSays(m);
            return "Shown to the user.";
        }
        if ("ask_user".equals(name)) {
            String q = in.optString("question", "").trim();
            if (q.isEmpty()) return "Ask a question.";
            java.util.List<String> opts = new java.util.ArrayList<String>();
            JSONArray oa = in.optJSONArray("options");
            if (oa != null) for (int i = 0; i < oa.length() && opts.size() < 4; i++) {
                String o = oa.optString(i, "").trim();
                if (!o.isEmpty() && o.length() <= 40) opts.add(o);
            }
            AgentLog.add("Question: " + q + (opts.isEmpty() ? "" : " " + opts));
            svc.askUser(q, opts);
            svc.setStatus("Waiting for your answer…");
            String a;
            try { a = agent.awaitMessage(180000); } finally { svc.clearQuestion(); }
            if (a == null) return "The user didn't answer within 3 minutes. Continue without it if you can, or call finish and say what you need.";
            AgentLog.add("You answered: " + a);
            return "The user answered: \"" + a + "\".";
        }
        if ("point_at".equals(name)) return Guide.pointAt(agent, svc, session, in, screen);
        if ("read_memory".equals(name)) {
            String f = in.optString("file", Memory.USER);
            String c = Memory.read(svc, f);
            return c == null ? "There is no memory file " + f + "." : f + ":\n" + c;
        }
        if ("write_memory".equals(name)) {
            boolean append = !"replace".equals(in.optString("mode", "append"));
            return Memory.write(svc, in.optString("file", Memory.USER), in.optString("text", ""), append);
        }
        if ("set_alarm".equals(name) || "set_timer".equals(name) || "open_url".equals(name)) {
            String r;
            if ("set_alarm".equals(name)) r = svc.setAlarm(in.getInt("hour"), in.optInt("minute", 0), in.optString("label", ""));
            else if ("set_timer".equals(name)) r = svc.setTimer(in.getInt("seconds"), in.optString("label", ""));
            else r = svc.openUrl(in.getString("url"));
            if (!"open_url".equals(name) && in.optBoolean("then_finish", false) && r.startsWith("OK")) {
                String m = in.optString("final_message", "").trim();
                finishAfter = m.isEmpty() ? "Done." : m;
            }
            return r;
        }
        if ("do_steps".equals(name)) return doSteps(in, screen);
        if ("tap".equals(name)) {
            ScreenState.Element e = screen.byId(in.getInt("element_id"));
            if (e == null) return "There is no element " + in.optInt("element_id") + " on this screen.";
            int x = e.screenBounds.centerX(), y = e.screenBounds.centerY();
            String again = sentSpotGuard(screen, x, y, e.label);
            if (again != null) return again;
            if (!confirmIfRisky(in, e.label, "Tap \"" + e.label + "\"")) return declined();
            boolean ok = false;
            if (e.node != null && e.node.isClickable()) ok = e.node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            if (!ok) ok = svc.tapScreen(x, y);
            if (ok) { svc.tapRing(x, y); noteSend(screen, in, e.label, x, y); }
            return ok ? "Tapped element " + e.id + "." : "The tap on element " + e.id + " did not go through.";
        }
        if ("tap_point".equals(name)) {
            int x = in.getInt("x"), y = in.getInt("y");
            ScreenState.Element e = screen.atShotPoint(x, y);
            // A big container (a whole web page, a list) isn't what's tapped: its title ("... Book Your Ticket") says
            // nothing about the button under the finger, so it doesn't count for the Allow check.
            boolean container = e != null && (long) e.screenBounds.width() * e.screenBounds.height()
                    > 0.35 * screen.screenW * screen.screenH;
            String label = e == null || container ? "" : e.label;
            int sx = screen.toScreenX(x), sy = screen.toScreenY(y);
            String again = sentSpotGuard(screen, sx, sy, label);
            if (again != null) return again;
            if (!confirmIfRisky(in, label, "Tap " + (label.isEmpty() ? "at " + x + "," + y : "\"" + label + "\""))) return declined();
            boolean ok = svc.tapScreen(sx, sy);
            if (ok) { svc.tapRing(sx, sy); noteSend(screen, in, label, sx, sy); }
            return ok ? "Tapped at " + x + "," + y + "." : "The tap did not go through.";
        }
        if ("long_press".equals(name)) {
            int x = in.getInt("x"), y = in.getInt("y");
            String again = sentSpotGuard(screen, screen.toScreenX(x), screen.toScreenY(y), "");
            if (again != null) return again;
            boolean ok = svc.longPressScreen(screen.toScreenX(x), screen.toScreenY(y));
            return ok ? "Long-pressed at " + x + "," + y + "." : "The long press did not go through.";
        }
        if ("type_text".equals(name)) {
            String t = in.getString("text");
            int id = in.optInt("element_id", -1);
            boolean enter = in.optBoolean("press_enter", false);
            AccessibilityNodeInfo node = null;
            String fieldText = "";
            if (id > 0) {
                ScreenState.Element e = screen.byId(id);
                if (e == null) return "There is no element " + id + " on this screen.";
                fieldText = e.label == null ? "" : e.label;
                if (!e.editable && e.node != null) {
                    e.node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    AgentService.sleep(400);
                    node = svc.focusedInput();
                } else {
                    node = e.node;
                }
            } else {
                node = svc.focusedInput();
            }
            if (node == null) return "No text field is selected. Tap a text field first.";
            if (node.isPassword()) return "That is a password field. Passwords must be typed by the user.";
            fieldText += " " + fieldInfo(node);
            String chat = chatOf(screen);
            if (guard.alreadySent(chat, t) || guard.shownAfterSend(t, screen.shownTexts()))
                return "Not typed: you already sent this exact text to this chat in this task. An empty message box after Send "
                        + "means it went. Look for it in the chat in the screenshot; don't send it twice.";
            // This screen doesn't show which chat it is, and the same text already went in this app: the app may still be
            // redrawing after Send, or this is a new chat (a new conversation shows no name at the top). It's typed, and
            // the AI is told, so it can check before Send (blocking it held up sending one text to two people).
            String maybe = guard.unclearChatMatch(chat, t);
            boolean ok = svc.setText(node, t);
            if (!ok) return "Could not type into that field.";
            guard.clearSpot();   // new text typed: a fresh send is fine
            // Typed into a recipient box (To, a name or number): that's who the next chat is with, in any app.
            if (RECIPIENT.matcher(fieldText).find() && !t.trim().isEmpty()) { lastRecipient = t.trim(); recipientApp = screen.packageName; }
            if (!t.trim().isEmpty()) { lastTyped = t.trim(); lastTypedChat = chat; unsent = lastTyped; }
            String out = "Typed \"" + t + "\".";
            if (maybe != null) {
                out += " Note: you already sent this exact text" + (maybe.isEmpty() ? "" : " to " + maybe) + " in this task, and this "
                        + "screen doesn't show which chat this is. Before Send, check that this is a different chat; an app can take "
                        + "a few seconds to show a message that was sent.";
                AgentLog.add("  (this text already went in this app, and this chat has no name on screen)");
            }
            if (enter) {
                // Enter in a message box sends, like the Send button: it goes through Allow and the double-send guard.
                boolean sends = SendGuard.enterSends(fieldText, svc.imeAction());
                if (sends && !confirmIfRisky(in, "", "Send \"" + t + "\"", true)) return "Typed \"" + t + "\" but did not press Enter. " + declined();
                AgentService.sleep(250);
                boolean pressed = svc.pressEnter(node);
                if (pressed && sends) { unsent = null; guard.noteSent(chat, t); AgentLog.add("  (Send recorded in " + chat + ", by Enter)"); }
                out += pressed ? " Pressed Enter." : " Enter could not be pressed; tap the send or search button instead.";
            }
            return out;
        }
        if ("scroll".equals(name)) {
            String dir = in.getString("direction");
            int id = in.optInt("element_id", -1);
            Rect area;
            ScreenState.Element e = id > 0 ? screen.byId(id) : null;
            if (e != null) area = e.screenBounds;
            else area = new Rect(0, (int) (screen.screenH * 0.15), screen.screenW, (int) (screen.screenH * 0.85));
            int cx = area.centerX(), cy = area.centerY();
            int dy = (int) (area.height() * 0.35), dx = (int) (area.width() * 0.35);
            boolean ok;
            if ("down".equals(dir)) ok = svc.swipeScreen(cx, cy + dy, cx, cy - dy, 400);
            else if ("up".equals(dir)) ok = svc.swipeScreen(cx, cy - dy, cx, cy + dy, 400);
            else if ("right".equals(dir)) ok = svc.swipeScreen(cx + dx, cy, cx - dx, cy, 350);
            else if ("left".equals(dir)) ok = svc.swipeScreen(cx - dx, cy, cx + dx, cy, 350);
            else return "Direction must be up, down, left or right.";
            return ok ? "Scrolled " + dir + "." : "The scroll did not go through.";
        }
        if ("swipe".equals(name)) {
            int ms = Math.max(50, Math.min(3000, in.optInt("duration_ms", 350)));
            boolean ok = svc.swipeScreen(screen.toScreenX(in.getInt("x1")), screen.toScreenY(in.getInt("y1")),
                    screen.toScreenX(in.getInt("x2")), screen.toScreenY(in.getInt("y2")), ms);
            return ok ? "Swiped." : "The swipe did not go through.";
        }
        if ("press_key".equals(name)) {
            String k = in.getString("key");
            return svc.globalKey(k) ? "Pressed " + k + "." : "Could not press " + k + ".";
        }
        if ("media".equals(name)) {
            String act = in.optString("action", "pause");
            int code = "play".equals(act) ? android.view.KeyEvent.KEYCODE_MEDIA_PLAY
                    : "next".equals(act) ? android.view.KeyEvent.KEYCODE_MEDIA_NEXT
                    : "previous".equals(act) ? android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    : android.view.KeyEvent.KEYCODE_MEDIA_PAUSE;
            android.media.AudioManager am = (android.media.AudioManager) svc.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) return "Could not reach the media controls.";
            boolean wasPlaying = am.isMusicActive();
            am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code));
            AgentService.sleep(600);
            boolean playing = am.isMusicActive();
            return "Sent " + act + " to the media player. Sound is " + (playing ? "playing" : "not playing") + " now"
                    + (wasPlaying == playing && ("pause".equals(act) || "play".equals(act)) ? " (no change)." : ".");
        }
        if ("open_settings".equals(name)) {
            return svc.openSettings(in.optString("page", "main"));   // the loop then waits for the page to come up
        }
        if ("open_app".equals(name)) {
            return svc.openApp(in.getString("app_name"));
        }
        // While they talk, wait returns at once: the agent itself waits for their next words and looks again then
        // (Dec 31 speed test: waiting here for the screen cost 4 s while the app's name had already been said).
        if ("wait".equals(name) && agent.speaking()) return "Waiting for more of the user's words.";
        if ("wait".equals(name)) {
            // Waits only as long as it takes for the screen to change, up to the asked time (at most 6 s).
            double sec = Math.max(0.5, Math.min(6, in.optDouble("seconds", 2)));
            long t0 = System.currentTimeMillis();
            boolean changed = svc.waitForChange((long) (sec * 1000), agent);
            // A loading page changes many times: once it starts changing, wait for it to go quiet (within the asked time).
            long left = (long) (sec * 1000) - (System.currentTimeMillis() - t0);
            if (changed && left > 300) svc.waitForIdle(left, 500);
            long took = System.currentTimeMillis() - t0;
            return changed ? "The screen changed after " + (took / 100) / 10.0 + " s." : "Waited " + sec + " s; the screen didn't change.";
        }
        return "Unknown action " + name + ".";
    }

    private boolean confirmIfRisky(JSONObject in, String label, String what) throws Agent.StopException {
        return confirmIfRisky(in, label, what, false);
    }

    /** always: ask even if the model didn't flag it (Enter in a message box sends it). */
    private boolean confirmIfRisky(JSONObject in, String label, String what, boolean always) throws Agent.StopException {
        boolean flagged = always || in.optBoolean("irreversible", false);
        boolean wordHit = label != null && RISKY.matcher(label).find();
        if (!flagged && !wordHit) return true;
        String why = in.optString("status", "");
        AgentLog.add("Asking you: " + what);
        svc.setStatus("Waiting for your OK…");
        boolean ok = svc.askConfirm(what + (why.isEmpty() ? "" : "\n(" + why + ")"));
        agent.checkStop();
        AgentLog.add(ok ? "You allowed it." : "You didn't allow it.");
        svc.setStatus(why.isEmpty() ? (ok ? "Allowed" : "Not allowed") : why);   // not "Waiting for your OK" any more
        return ok;
    }

    private static String declined() {
        return "The user did not allow this step. Do not try it another way. "
                + "Either continue without it or call finish and explain.";
    }


    /** Something was sent in this run. */
    boolean sentAny() { return guard.sentAny(); }

    /** Double-send guard, per chat (the same words may go to two people). */
    private final SendGuard guard = new SendGuard();
    private String lastTyped, lastTypedChat;
    /** The last recipient typed in a To box, and in which app: a new chat shows no name at the top yet. */
    private String lastRecipient, recipientApp;
    private static final java.util.regex.Pattern RECIPIENT = java.util.regex.Pattern.compile(
            "(?i)(\\bto\\b|recipient|phone number|type a name|contact)");

    /** The chat's key; a chat with no name on screen, in the app where a recipient was just typed, goes by that recipient. */
    private String chatOf(ScreenState screen) {
        String c = screen.chatKey();
        if (c.endsWith("|") && lastRecipient != null && c.startsWith(String.valueOf(recipientApp) + "|")) c += lastRecipient;
        return c;
    }
    /** Words typed into a field with no Send (button or Enter) after them yet. */
    private String unsent;
    /** Text typed after the last Send, or null. From a v0.7.3 test: Pilot typed the text after tapping Send and still said "Sent". */
    String unsentText() { return unsent; }

    /** A field's hint and view id, for telling a search box from a message box. */
    private static String fieldInfo(AccessibilityNodeInfo n) {
        if (n == null) return "";
        CharSequence h = n.getHintText();
        String v = n.getViewIdResourceName();
        return (h == null ? "" : h.toString()) + " " + (v == null ? "" : v);
    }

    private void noteSend(ScreenState screen, JSONObject in, String label, int x, int y) {
        boolean send = in.optBoolean("irreversible", false)
                || (label != null && label.toLowerCase(java.util.Locale.ROOT).matches(".*\\bsend\\b.*"));
        if (!send) return;
        String chat = chatOf(screen);
        guard.noteSendSpot(chat, x, y);
        unsent = null;
        AgentLog.add("  (Send recorded in " + chat + ")");
        // The typed text went with this Send (in the chat it was typed in).
        // Kept under both names: the chat's title can read differently when typing and when sending.
        if (lastTyped != null) {
            guard.noteSent(chat, lastTyped);
            if (lastTypedChat != null && !lastTypedChat.equals(chat)) guard.noteSent(lastTypedChat, lastTyped);
        }
    }

    private String sentSpotGuard(ScreenState screen, int x, int y, String label) {
        int near = Math.max(svc.getResources().getDisplayMetrics().widthPixels / 9, 1);
        if (!guard.tapsSentSpot(chatOf(screen), x, y, near, label)) return null;
        return "Not tapped: the message was already sent, and this spot is now the voice-note button. "
                + "Check that the message shows in the chat, then finish.";
    }


    /**
     * While the person is still agent.speaking(), also let ordinary navigation run: taps and typing that send, buy or
     * change nothing (a search box, a menu, a tab). Anything that commits waits until they let go.
     */
    static boolean earlyOk(String name, JSONObject in, ScreenState screen) {
        if (in.optBoolean("irreversible", false)) return false;
        if ("tap".equals(name)) {
            ScreenState.Element e = screen.byId(in.optInt("element_id", -1));
            return e != null && (e.label == null || !RISKY.matcher(e.label).find());
        }
        if ("tap_point".equals(name)) {
            // A spot with no label (an icon, a play button) is fine too: only a spot that reads as Send, Buy or the
            // like waits. (v0.6 held every unlabeled tap until the person stopped talking, which in tap to talk
            // meant until they tapped the dot again.)
            ScreenState.Element e = screen.atShotPoint(in.optInt("x"), in.optInt("y"));
            return e == null || e.label == null || !RISKY.matcher(e.label).find();
        }
        if ("long_press".equals(name) || "swipe".equals(name) || "media".equals(name) || "point_at".equals(name)) return true;
        if ("type_text".equals(name)) {
            if (!in.optBoolean("press_enter", false)) return true;   // typing alone sends nothing
            ScreenState.Element e = screen.byId(in.optInt("element_id", -1));
            String l = (e == null || e.label == null ? "" : e.label) + (e == null ? "" : " " + fieldInfo(e.node));
            return !SendGuard.enterSends(l, -1);   // Enter in a search box searches; in a chat box it would send
        }
        return false;
    }

}
