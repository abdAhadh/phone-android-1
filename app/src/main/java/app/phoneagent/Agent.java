package app.phoneagent;


import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The AI loop: show the model the goal and the screen, run the one action it picks, show it the
 * new screen, and repeat until it calls finish, the step limit is reached, or the person presses
 * Stop. The model's side of the conversation lives in a {@link Brain} (Gemini's API format, through Pilot's server).
 */
public class Agent extends Thread {

    private static final int CHECK_IN_STEPS = 40;
    private static final int MAX_STEPS = 120;   // a cost cap, not a judgment: the AI decides at 40 whether to go on


    /** While the person is still talking, only these run; anything else waits until they let go. */
    private static final java.util.Set<String> SAFE_WHILE_SPEAKING = new java.util.HashSet<String>(java.util.Arrays.asList(
            "open_app", "open_settings", "open_url", "press_key", "scroll", "wait", "read_memory"));
    /** Actions that change things on the screen; guide mode leaves these to the person. */
    private static final java.util.Set<String> HANDS_ON = new java.util.HashSet<String>(java.util.Arrays.asList(
            "tap", "tap_point", "long_press", "type_text", "scroll", "swipe", "set_alarm", "set_timer"));
    /** Tools that don't touch the screen: their answer goes back without a new screen reading. */
    private static final java.util.Set<String> NO_SCREEN = new java.util.HashSet<String>(java.util.Arrays.asList(
            "say", "read_memory", "write_memory"));

    private final AgentService svc;
    private final Session session;
    private volatile String goal;
    private final String model;
    private final boolean fast;
    private volatile boolean stop = false;
    private Brain brain;
    private Route route;
    private final String source;     // "typed" or "voice"
    final String runId = Server.newRunId();
    private long startedAt;
    private int logMark;
    private volatile int stepsDone = 0;
    private String outcome = "done";
    /** The model's last call that hasn't been answered yet. */
    private Brain.Turn open;
    /** Runs the actions the model picks, with the Allow step and the double-send guard. */
    private final Actions actions;

    // Messages from the person while the task runs (spoken or typed), and early start's words so far.
    private final java.util.concurrent.LinkedBlockingQueue<String> inbox = new java.util.concurrent.LinkedBlockingQueue<String>();
    private final Object wake = new Object();
    private volatile boolean speaking;
    private volatile String speech = "";
    private String speechSeen = "";
    private volatile long speechChangedAt;
    private boolean wantMoreSpeech;
    private boolean finalTold = true;

    Agent(AgentService svc, Session session, String goal, String model, boolean fast, String source, boolean stillSpeaking) {
        super("phone-agent");
        this.source = source == null ? "typed" : source;
        this.svc = svc;
        this.session = session;
        this.goal = goal;
        this.model = model;
        this.fast = fast;
        this.speaking = stillSpeaking;
        this.speech = stillSpeaking ? goal : "";
        this.finalTold = !stillSpeaking;
        this.actions = new Actions(this, svc, session);
    }

    /** Stops the run as fast as possible: the request in flight is broken off, not waited for. */
    void requestStop() { stop = true; interrupt(); Http.cancel(this); }
    boolean stopRequested() { return stop; }
    void status(String s) { show(s); }
    private Brain.Turn heldWait;
    private String heldWaitOutcome;
    private final Object capLock = new Object();
    private ScreenState prefetched;
    private int prefetchedStep;
    private long prefetchedAt, prefetchedEventAt;
    /** What the pill last said, so the end of speech can replace a "listening" line. */
    private volatile String shown = "";
    void show(String s) { shown = s == null ? "" : s; svc.setStatus(s); }
    boolean speaking() { return speaking; }

    /** A message from the person while the task runs: an answer, a correction or more detail. */
    void post(String text) {
        synchronized (heard) { heard.append(' ').append(text); }
        inbox.add(text);
        synchronized (wake) { wake.notifyAll(); }
    }

    void wake() { synchronized (wake) { wake.notifyAll(); } }

    /** While Allow is showing: what the person said, as their answer to it (null if nothing yet). */
    String takeAllowAnswer() {
        String m = inbox.poll();
        if (m != null) AgentLog.add("You answered the Allow step by voice: " + m);
        return m;
    }

    /** Early start: the words so far while the person still holds the dot. */
    void updateSpeech(String s) {
        if (!speaking || s == null) return;
        if (!s.equals(speech)) speechChangedAt = System.currentTimeMillis();
        speech = s;
        synchronized (wake) { wake.notifyAll(); }
    }

    /** Early start: the person let go. An empty text means they said nothing after all. */
    void speechFinal(String s) {
        speech = s == null ? "" : s.trim();
        if (!speech.isEmpty()) goal = speech;
        speaking = false;
        // Read the screen now, while the AI may still be answering their partial words (Jan 1 trace: the screenshot
        // after the last words cost 1.2 s on the test phone, after a 1.4 s wait for that answer).
        if (!finished && stepsDone > 0 && !speech.isEmpty()) {
            final int at = stepsDone;
            new Thread(new Runnable() { @Override public void run() {
                synchronized (capLock) {
                    if (finished || stop) return;
                    long t0 = System.currentTimeMillis();
                    long ev = svc.lastEventAt;
                    ScreenState st = svc.capture(true);
                    prefetched = st; prefetchedStep = at; prefetchedAt = System.currentTimeMillis(); prefetchedEventAt = ev;
                    AgentLog.add("Timing: screen read as you finished, in " + (prefetchedAt - t0) + " ms");
                }
            } }, "pilot-read-at-end").start();
        }
        // The pill stops saying "listening" the moment they finish.
        if (shown.toLowerCase(java.util.Locale.ROOT).startsWith("listen")) show("Working on it…");
        synchronized (wake) { wake.notifyAll(); }
    }

    // ------------------------------------------------------------------ main loop

    @Override
    public void run() {
        startedAt = System.currentTimeMillis();
        logMark = AgentLog.mark();
        session.setBusy(true);
        String result;
        boolean keepBrain = false;
        try {
            result = loop();
            keepBrain = open != null;
        } catch (StopException e) {
            result = "Stopped.";
            outcome = "stopped";
            if (open != null) { session.pendingPrefix = "Not run: the user stopped the task."; keepBrain = true; }
        } catch (Exception e) {
            result = e.getMessage() == null ? "Something went wrong." : e.getMessage();
            AgentLog.add("Error: " + e);
            outcome = "error";
        }
        synchronized (session) {
            if (keepBrain && brain != null) {
                session.brain = brain;
                session.brainModel = model;
                session.pendingFinish = open;
            } else {
                // The history doesn't end cleanly; the next request starts a fresh one with a written summary.
                session.brain = null;
                session.pendingFinish = null;
            }
            session.tasks++;
            session.action("Request \"" + goal + "\" ended: " + result);
        }
        session.setBusy(false);
        if (!"stopped".equals(outcome) || stepsDone > 0) Memory.logRecent(svc, goal, result);
        svc.clearGuide();
        finished = true;   // from here on, new messages start a new request instead of waiting in this inbox
        Timing.once("task done");
        AgentLog.add("Done: " + result);
        if (brain != null) AgentLog.add(brain.usage());
        svc.onAgentFinished(result, "done".equals(outcome), "stopped".equals(outcome));
        // Anything said just as the run ended would be lost here: hand it on as a new request.
        final java.util.List<String> late = new java.util.ArrayList<String>();
        inbox.drainTo(late);
        if (!late.isEmpty()) svc.lateMessages(late);
        report(result);
    }

    private volatile boolean finished;
    /** Still working on its request (the thread may live a little longer to send its trace). */
    boolean working() { return isAlive() && !finished; }

    /** Tells the server how the run ended, with this run's log, for the Langfuse trace. Best effort. */
    private void report(String result) {
        if (route == null) return;
        try {
            // The last screenshot the run took: a new one here would hide the dot again after every run.
            String lastShotB64 = lastShot;
            JSONObject b = new JSONObject()
                    .put("run_id", runId).put("task", goal).put("source", source).put("result", result)
                    .put("outcome", outcome).put("failed", !"done".equals(outcome))
                    .put("steps", stepsDone).put("started_at", startedAt).put("ended_at", System.currentTimeMillis())
                    .put("model", model).put("app_version", BuildInfo.VERSION).put("session_id", session.id)
                    .put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
                    .put("android", android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
                    .put("log", AgentLog.since(logMark));
            if (lastShotB64 != null) b.put("final_screenshot", lastShotB64);
            Http.Result r = Http.send("POST", Server.base(svc) + "/api/v1/trace", route.auth(), b.toString(), 20000, true);
            if (r.code != 200) android.util.Log.i("PhoneAgent", "trace report: " + r.code);
        } catch (Exception e) {
            android.util.Log.i("PhoneAgent", "trace report failed: " + e);
        }
    }

    // ------------------------------------------------------------------ what the person said meanwhile

    private static int words(String s) { s = s == null ? "" : s.trim(); return s.isEmpty() ? 0 : s.split("\\s+").length; }

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ").replaceAll("\\s+", " ").trim();
    }

    private String news() {
        StringBuilder sb = new StringBuilder(svc.takeHeadStarts());
        if (speaking) {
            String s = speech;
            if (!s.equals(speechSeen)) {
                speechSeen = s;
                sb.append("\n\nThe user is still speaking. Their words so far: \"").append(s).append("\"");
            }
        } else if (!finalTold) {
            finalTold = true;
            speechSeen = speech;
            if (speech.isEmpty()) sb.append("\n\nThe user let go without saying more.");
            else sb.append("\n\nThe user has finished speaking. Their full request: \"").append(speech).append("\"");
        }
        String m;
        while ((m = inbox.poll()) != null) {
            sb.append("\n\nThe user says (while you work): \"").append(m).append("\"");
            AgentLog.add("You said meanwhile: " + m);
        }
        return sb.toString();
    }

    /**
     * While the person still talks and the AI asked for more words: waits for the next new words (SpeechRules), then
     * the AI looks again. No fixed count: one more word can be the one that makes the request clear.
     */
    private void awaitSpeech() throws StopException {
        if (!speaking) return;
        long t0 = System.currentTimeMillis(), end = t0 + 20000, firstNew = 0;
        String from = speechSeen;
        // Words that came in while the AI was choosing: it looks again at once.
        if (!SpeechRules.same(from, speech) && t0 - speechChangedAt >= SpeechRules.SETTLE_MS / 2) {
            AgentLog.add("Timing: new words came while the AI chose, it looks again at once");
            return;
        }
        while (speaking && System.currentTimeMillis() < end && inbox.isEmpty()) {
            checkStop();
            long now = System.currentTimeMillis();
            boolean changed = !SpeechRules.same(from, speech);
            if (changed && firstNew == 0) firstNew = now;
            if (changed && SpeechRules.lookAgain(from, speech, now - speechChangedAt, now - firstNew)) {
                AgentLog.add("Timing: new words after " + (now - t0) + " ms, the AI looks again");
                return;
            }
            synchronized (wake) { try { wake.wait(50); } catch (InterruptedException e) { checkStop(); } }
        }
    }

    /** Waits until the person lets go of the dot (at most a minute). */
    private void awaitSpeechEnd() throws StopException {
        long end = System.currentTimeMillis() + 60000;
        while (speaking && System.currentTimeMillis() < end) {
            checkStop();
            synchronized (wake) { try { wake.wait(250); } catch (InterruptedException e) { checkStop(); } }
        }
        speaking = false;
    }

    /** No message from the person is waiting. */
    boolean noMessages() { return inbox.isEmpty(); }

    /** Waits for a message from the person. Null if none came in time. */
    String awaitMessage(long ms) throws StopException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            checkStop();
            String m = inbox.poll();
            if (m != null) return m;
            synchronized (wake) { try { wake.wait(300); } catch (InterruptedException e) { checkStop(); } }
        }
        return null;
    }

    private String loop() throws Exception {
        AgentLog.add("Task: " + goal + "  (" + model + (fast ? ", faster mode" : "") + (speaking ? ", started while you speak" : "")
                + (session.tasks > 0 ? ", follow-up " + (session.tasks + 1) + " in this chat" : "") + ")");
        route = new Route(svc);
        route.runId = runId;
        route.task = goal;
        route.sessionId = session.id;
        AgentLog.add("Using Pilot's server.");
        // A typed task leaves Pilot for the home screen first; let that settle. A spoken one starts right away.
        if (!"voice".equals(source)) svc.waitForIdle(1000, 120);
        checkStop();

        long tc = System.currentTimeMillis();
        ScreenState screen = read(false);
        AgentLog.add("Timing: first screen read in " + (System.currentTimeMillis() - tc) + " ms");
        String ask;
        if (speaking) {
            speechSeen = speech;
            ask = "The user is still speaking. Their words so far: \"" + speech + "\". "
                    + "Act on whatever is already clear: open the app or link, search, move toward the goal. Only a step that "
                    + "sends, buys, books, sets or finishes waits until they finish. If nothing is clear yet, call wait.";
        } else {
            ask = "Request from the user: " + goal;
        }
        String first = Prompt.nowLine() + "\n" + ask + svc.takeHeadStarts() + (session.guideOnly ? "\n\n(Guide mode is on: show the user where to tap with point_at; don't tap for them.)" : "")
                + "\n\nThe current screen:\n" + screen.treeText;

        Brain old;
        synchronized (session) {
            old = session.brain;
            if (old != null && (!model.equals(session.brainModel)
                    || old.turns() > Session.MAX_TURNS)) old = null;
        }
        if (old != null) {
            brain = old;
            brain.attach(this, route);
            Brain.Turn pending = session.pendingFinish;
            String prefix = session.pendingPrefix == null ? "Shown to the user." : session.pendingPrefix;
            session.pendingFinish = null;
            session.pendingPrefix = null;
            if (pending != null) brain.answer(pending, prefix + "\n\nNext message in this conversation. " + first, speaking ? null : screen.screenshotB64, false);
            else brain.nudge("Next message in this conversation. " + first, speaking ? null : screen.screenshotB64);
            AgentLog.add("Continuing the conversation (" + brain.turns() + " turns so far).");
        } else {
            brain = new GeminiBrain(this, route, model, fast, Prompt.system(svc.launcherApps()), Prompt.tools());
            String pre = Memory.brief(svc);
            if (session.tasks > 0) pre += "\n\n" + session.summary();
            brain.start(pre + "\n\n" + first, speaking ? null : screen.screenshotB64);
        }

        int nudges = 0;
        for (int step = 1; step <= MAX_STEPS; step++) {
            checkStop();
            if (step == CHECK_IN_STEPS + 1) {
                AgentLog.add("Check-in: " + CHECK_IN_STEPS + " steps so far");
                brain.nudge("You have taken " + CHECK_IN_STEPS + " steps on this request. Decide: if you are still getting closer, "
                        + "carry on; if not, call finish and tell the user what is in the way." + news(), null);
            }
            session.touch();   // a long task is activity: the chat must not go quiet in the middle of it
            // While they talk, keep going step by step; wait for more of their words only when the AI asked to wait
            // (it needs more of the request), not after every action.
            if (step > 1 && wantMoreSpeech) { wantMoreSpeech = false; awaitSpeech(); }
            if (heldWait != null) {
                Brain.Turn hw = heldWait;
                heldWait = null;
                if (!speaking) screen = read(false);   // they finished: the AI gets the screen as it is now, with its picture
                brain.answer(hw, heldWaitOutcome + news() + "\n\nThe screen now:\n" + screen.treeText,
                        speaking ? null : screen.screenshotB64, false);
                open = null;
            }
            if (step == 1) show("I'm looking at your screen…");   // later steps keep the last step's words until the next step names itself
            route.step = step;
            long ta = System.currentTimeMillis();
            // What the AI knew of their words when it chose: partial words (they were still talking) or the final request.
            final String knew = speechSeen;
            final boolean fromPartial = !finalTold && !knew.isEmpty();
            Brain.Turn t = brain.next();
            AgentLog.add("Timing: AI answered in " + (System.currentTimeMillis() - ta) + " ms");
            checkStop();
            if (t.refused) { outcome = "refused"; return "The AI declined to do this task."; }
            if (!t.text.trim().isEmpty()) AgentLog.add("AI: " + t.text.trim());

            if (t.name == null) {
                if (++nudges > 3) { outcome = "no_action"; return "The AI stopped without finishing."; }
                brain.nudge("Please continue the task by calling a tool. "
                        + "Call finish if the task is done or cannot be done." + news(), null);
                continue;
            }
            open = t;
            if (t.truncated) {
                brain.answer(t, "Your reply was cut off before the action was complete. Try the action again.", null, true);
                open = null;
                continue;
            }

            String name = t.name;
            JSONObject input = t.args == null ? new JSONObject() : t.args;

            // Early start: anything beyond opening an app or looking around waits until the person lets go.
            String heldNote = "";
            if (speaking && !SAFE_WHILE_SPEAKING.contains(name) && !Actions.earlyOk(name, input, screen)) {
                String snap = speech;
                AgentLog.add("Holding " + name + " until you finish speaking");
                show("Listening…");
                awaitSpeechEnd();
                String fin = speech;
                finalTold = true;
                speechSeen = fin;
                if (fin.isEmpty() || !norm(fin).equals(norm(snap))) {
                    AgentLog.add("You said more; asking the AI again");
                    screen = read(false);
                    brain.answer(t, "Not run: you chose this while the user was still speaking, and their request changed. "
                            + (fin.isEmpty() ? "They let go without saying more." : "Their full request: \"" + fin + "\".")
                            + " If this action still fits, call it again now, with any details the full request adds; otherwise do what it needs."
                            + news() + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, true);
                    open = null;
                    continue;
                }
                heldNote = "(The user finished speaking; their full request: \"" + fin + "\". This action ran right after.) ";
                AgentLog.add("You finished speaking; same request, running " + name);
            }
            // They let go while the AI was thinking: an answer chosen from partial words is checked against the final words.
            else if (fromPartial && !speaking && !SAFE_WHILE_SPEAKING.contains(name) && !norm(speech).equals(norm(knew))) {
                finalTold = true;
                speechSeen = speech;
                AgentLog.add("Your full words came in while the AI chose " + name + "; asking again with them");
                android.util.Log.i("PhoneAgent", "TEST rechecked early choice " + name + " against the final words");
                screen = read(false);
                brain.answer(t, "Not run yet: you chose this from the user's partial words. They have now finished speaking. Their "
                        + "full request: \"" + speech + "\". If this action still fits, call it again now, with any details the full "
                        + "request adds; otherwise do what the full request needs." + news() + "\n\nThe screen now:\n" + screen.treeText,
                        screen.screenshotB64, true);
                open = null;
                continue;
            }

            // They let go while the AI chose to wait for more of their words: there is nothing left to wait for (Jan 1
            // trace: a 3 s wait ran after the sentence ended, with the pill still saying "listening").
            if (fromPartial && !speaking && "wait".equals(name)) {
                finalTold = true;
                speechSeen = speech;
                AgentLog.add("You finished speaking while the AI chose to wait; going on with your full words");
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST skipped a wait for words: they had finished");
                show("Working on it…");
                screen = read(false);
                brain.answer(t, "Not run: the user finished speaking while you chose to wait, so there are no more words to "
                        + "wait for. Their full request: \"" + speech + "\". Do what it needs now." + news()
                        + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, true);
                open = null;
                continue;
            }

            if (speaking && ("wait".equals(name) || "say".equals(name))) wantMoreSpeech = true;
            if (speaking && !"wait".equals(name) && Tests.on()) android.util.Log.i("PhoneAgent", "TEST step " + step + " ran while speaking: " + name);
            if (!"wait".equals(name) && !"say".equals(name) && !"finish".equals(name) && !"read_memory".equals(name))
                Timing.once("first action (" + name + (speaking ? ", while you were still talking" : "") + ")");

            if ("finish".equals(name)) {
                String msg = input.optString("message", "Done.");
                boolean ok = input.optBoolean("success", true);
                // The AI says done from the last screen it saw. If the screen has changed since (a result that shows late, a
                // send that failed), it gets the newer screen first and decides again, once. The phone doesn't judge the words.
                if (!finishChecked && svc.lastEventAt > screenEventAt + 50) {
                    svc.waitForIdle(1000, 120);
                    ScreenState newer = read(false);
                    if (!newer.treeText.equals(screen.treeText)) {
                        finishChecked = true;
                        screen = newer;
                        AgentLog.add("Finish check: the screen changed after the AI last saw it");
                        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST finish check: newer screen sent");
                        brain.answer(t, "Not finished yet: the screen changed after the one you decided from. Here it is. If it "
                                + "still shows the request done, call finish again; otherwise carry on." + news()
                                + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, false);
                        open = null;
                        continue;
                    }
                }
                remember(input.optJSONArray("remember"));
                if (!ok) outcome = "not_done";
                return (ok ? "" : "Couldn't finish: ") + msg;
            }

            // The same action on the same screen again and again: say so, so the model tries something else.
            JSONObject sig = new JSONObject(input.toString());
            sig.remove("status");
            sig.remove("irreversible");
            // Taps a few pixels apart are the same tap (the Spotify loop tapped 390,809 then 391,810 ...).
            for (String k : new String[]{"x", "y", "x1", "y1", "x2", "y2"}) if (sig.has(k)) sig.put(k, sig.optInt(k) / 24);
            // A tap within 30 px of the last tap is the same tap, even across a 24 px cell's edge (Jan 2: six taps at
            // 102 to 112, 142 to 145 on a screen that didn't change fell in two cells, so none counted as a repeat).
            if ("tap_point".equals(name) && input.has("x") && input.has("y")) {
                int x = input.optInt("x"), y = input.optInt("y");
                if (lastPointSig != null && Math.abs(x - lastPointX) <= 30 && Math.abs(y - lastPointY) <= 30) {
                    sig.put("x", lastPointSig[0]); sig.put("y", lastPointSig[1]);
                } else {
                    lastPointSig = new int[]{x / 24, y / 24};
                }
                lastPointX = x; lastPointY = y;
            }
            // The same action over and over, even when the screen differs a little each time (a field that
            // keeps its text, a list that reloads): after the fourth try, ask for another way.
            if (LOOPY.contains(name)) {
                String any = name + sig;
                Integer n = tries.get(any);
                n = n == null ? 1 : n + 1;
                tries.put(any, n);
                if (n >= 12) {
                    // From the traces: after the fifth-time note the same tap went on 15 more times. Stop and say why.
                    String what = input.optString("status", "").trim();
                    if (what.isEmpty()) what = "that step";
                    outcome = "stuck";
                    AgentLog.add("Stopped: the same action kept not working (" + name + ")");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST stopped a loop of the same action");
                    return "I got stuck: \"" + what + "\" kept not working, so I stopped. Tell me another way to do it.";
                }
                if (n == 5) {
                    brain.answer(t, "Not run: this is the fifth time you chose this same action in this task, and the task "
                            + "hasn't moved on. If it is an on/off button (play/pause, a switch), each tap undoes the last: read its state "
                            + "instead of tapping again. Otherwise try a different way (a direct link with open_url, a different element, a "
                            + "different app), or call finish and say what is blocking the task." + news(), null, true);
                    open = null;
                    continue;
                }
            }
            String key = name + sig + "|" + screen.treeText.hashCode();
            repeats = key.equals(lastKey) ? repeats + 1 : 0;
            lastKey = key;
            // A second identical try runs (a field can need a tap to focus and another to open the keyboard, which the
            // element list doesn't show); a third on a screen that still hasn't changed is refused.
            if (repeats >= 2 && !NOT_REPEATS.contains(name)) {
                AgentLog.add("Not run: the same action on the same unchanged screen a third time");
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST same action on the same screen refused: " + name);
                brain.answer(t, "Not run: this is the third time you chose exactly this on this same screen, and the screen "
                        + "didn't change. Try a different way, ask the user, or call finish and say what is blocking the task." + news(), null, true);
                open = null;
                continue;
            }
            // A how-to request ("show me how") is guided: the person does the taps, Pilot points (setup screens aside).
            if ((session.guideOnly || guiding) && HANDS_ON.contains(name) && !"scroll".equals(name) && !Guide.isSetupTap(name, input, screen)) {
                brain.answer(t, "Not run: guide mode is on, so the user does the taps. Use point_at to show them where, "
                        + "and say what to do." + news(), null, true);
                open = null;
                continue;
            }
            String status = input.optString("status", "");
            if (!status.isEmpty()) show(!speaking && status.toLowerCase(java.util.Locale.ROOT).startsWith("listen") ? "Working on it…" : status);
            if (!status.isEmpty() && !status.equals(lastNoted)) { lastNoted = status; svc.earsNote("The hands: " + status + " (" + name + ")"); }
            AgentLog.add("Step " + step + ": " + name + " " + input.toString());
            if (!speaking && !"wait".equals(name)) Timing.once("first step after you finished (" + name + ")");
            stepsDone = step;

            String outcome;
            boolean isError = false;
            // Screen numbers: the AI chose this on the screen it last saw. If the screen has moved on since (a pop-up, a
            // page that finished loading), the action runs only if its element is still the same thing in the same place.
            if (ON_ELEMENT.contains(name) && input.has("element_id") && svc.lastEventAt > screenEventAt + 50) {
                ScreenState.Element was = screen.byId(input.optInt("element_id", -1));
                long ev = svc.lastEventAt;
                long tq = System.currentTimeMillis();
                // Cheap check first (about 20 ms): the element itself, asked again, is still there in the same place.
                if (stillInPlace(was)) {
                    AgentLog.add("Timing: element checked in place before " + name + " in " + (System.currentTimeMillis() - tq) + " ms");
                    screenEventAt = ev;
                } else {
                ScreenState now = svc.capture(false);
                ScreenState.Element same = now.sameOrMoved(was, screen.packageName, screen);
                boolean moved = same != null && !now.sameAsPlace(was, same);
                AgentLog.add("Timing: screen checked before " + name + " in " + (System.currentTimeMillis() - tq) + " ms");
                if (was != null && same == null) {
                    AgentLog.add("Not run: the screen changed after the AI chose " + name + ", and its element moved or went away");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST stale action refused: " + name);
                    screen = read(false);
                    brain.answer(t, "Not run: the screen changed after you chose this, and that element isn't the same thing in the "
                            + "same place any more. Here is the screen now; choose again." + news() + "\n\nThe screen now:\n"
                            + screen.treeText, screen.screenshotB64, true);
                    open = null;
                    continue;
                }
                if (same != null && same.id != was.id) input.put("element_id", same.id);
                if (same != null) { now.screenshotB64 = screen.screenshotB64; screen = now; screenEventAt = ev; }
                if (moved) { heldNote = heldNote + "(The screen moved before this ran; \"" + same.label + "\" was in a new place, so I used it there.) ";
                    AgentLog.add("Moved: " + name + " on \"" + same.label + "\" in its new place"); }
                }
            }
            final long evBefore = svc.lastEventAt;
            final boolean callBefore = inCall();
            try {
                outcome = heldNote + actions.execute(name, input, screen);
            } catch (StopException e) {
                throw e;
            } catch (Exception e) {
                outcome = "That action failed: " + e.getMessage();
                isError = true;
            }
            AgentLog.add("  -> " + outcome);
            session.action(name + " " + shortArgs(input) + " -> " + outcome);
            checkStop();

            if (NO_SCREEN.contains(name)) {
                brain.answer(t, outcome + news() + "\n\n(The screen hasn't changed since the last listing.)", null, isError);
                open = null;
                continue;
            }
            if (actions.finishAfter != null) {
                String msg = actions.finishAfter;
                actions.finishAfter = null;
                if (!isError && outcome.contains("OK")) {
                    session.pendingPrefix = outcome + " (That finished the request; your message \"" + msg + "\" was shown to the user.)";
                    return msg;
                }
            }
            long tw = System.currentTimeMillis();
            // Waiting for more words while they talk: nothing on the screen moved, so the AI goes on with the same screen.
            boolean wordsOnly = "wait".equals(name) && speaking;
            String settled = "";
            if (wordsOnly) { /* nothing to wait for or read */ }
            else if ("open_url".equals(name) || "open_app".equals(name) || "open_settings".equals(name)) {
                // A new app or page: wait for it to come to the front (an event, not a set time), then for it to settle.
                String from = screen.packageName == null ? "" : screen.packageName;
                boolean sameApp = ("open_url".equals(name) && from.matches(".*(chrome|browser|firefox|opera|brave|edge).*"))
                        || ("open_settings".equals(name) && from.equals("com.android.settings"));
                if (!sameApp) svc.waitForOpen(from, 3000);
                // A web page keeps loading after it first shows: wait for a quiet moment (up to 4.5 s) here, which is
                // cheaper than the AI seeing a half-loaded page and spending a turn to wait.
                // An app or settings page: its content is drawn after it comes to the front, so the quiet moment counts
                // from then (Jan 2: pages read 0 ms after coming to the front showed 5 elements, and the AI spent a
                // turn on a wait after 6 of 7 opens).
                long evOpen = svc.lastEventAt;
                settled = "open_url".equals(name) ? svc.reader.settle(evBefore, 2000, 350, 4500) : svc.reader.settle(evOpen, 700, 250, 2500);
            } else if ("type_text".equals(name) && input.optBoolean("press_enter", false)) {
                settled = svc.reader.settle(evBefore, 1500, 300, 3500);   // a search or a form: a page usually loads
            } else if (input.optBoolean("irreversible", false) && !isError) {
                // A send, pay or delete: apps take a moment to show the result (the sent message, a receipt), and the AI
                // otherwise spends a turn on a wait to check it (Jan 2: after 2 of 3 sends).
                settled = svc.reader.settle(evBefore, 1200, 400, 2500);
            } else if (!"point_at".equals(name) && !"ask_user".equals(name) && !"wait".equals(name)) {
                settled = svc.reader.settle(evBefore, 600, 120, 1000);
            }
            long tcap = System.currentTimeMillis();
            String treeBefore = screen == null ? null : screen.treeText;
            if (!wordsOnly) screen = read(isError);
            // A page just opened can still be filling in after the quiet moment (a list, search results): if more
            // drawing follows within 300 ms, it's read again once that settles, up to about 3 s in all, so the AI sees the
            // page instead of spending a turn on a wait.
            if (!wordsOnly && !isError && ("open_url".equals(name) || "open_app".equals(name) || "open_settings".equals(name))) {
                for (int i = 0; i < 3; i++) {
                    long mark = svc.lastEventAt;
                    if (!"changed".equals(svc.reader.settle(mark, 300, 250, 1000))) break;
                    screen = read(isError);
                    AgentLog.add("  (the new page was still filling in; read it again)");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST page read again after it filled in");
                }
            }
            // A phone call reaches another person: if one started with this action, the AI is told at once (a call
            // icon sits next to many send and title bars).
            if (!callBefore && inCall()) {
                outcome += " A PHONE CALL STARTED after this action. If the user didn't ask you to call, end it now.";
                AgentLog.add("  (a phone call started)");
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST a call started after " + name);
            }
            if (!isError && "still changing".equals(settled)) {
                outcome += " The screen was still changing when it was read (loading or moving); call wait if you need it to finish.";
                AgentLog.add("  (the screen was still changing)");
            } else if (!isError && SCREEN_ACTIONS.contains(name) && ("no change".equals(settled)
                    || (!wordsOnly && treeBefore != null && treeBefore.equals(screen.treeText)))) {
                // Also when only something the element list doesn't show moved (a blinking cursor, a text handle): the
                // list is the same as before, so the action did nothing the AI can see.
                outcome += " The screen didn't change after this.";
                AgentLog.add("  (the screen didn't change)");
            }
            AgentLog.add("Timing: settled in " + (tcap - tw) + " ms, screen read in " + (System.currentTimeMillis() - tcap) + " ms");
            // A wait for more of their words is answered once those words have come (next turn of the loop), so the AI
            // sees them. It used to be answered now, with the words as they were, so each look again went out one
            // step behind (Jan 1 trace: the request after the last words still held "...tomorrow morning at").
            if (wordsOnly && !isError) { heldWait = t; heldWaitOutcome = outcome; continue; }
            brain.answer(t, outcome + news() + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, isError);
            open = null;
        }
        outcome = "step_limit";
        return "Stopped after " + MAX_STEPS + " steps without finishing.";
    }

    private static String shortArgs(JSONObject in) {
        JSONObject c;
        try { c = new JSONObject(in.toString()); } catch (JSONException e) { return ""; }
        c.remove("status");
        c.remove("irreversible");
        String s = c.toString();
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }

    /** Notes the model leaves when it finishes, for later sessions. */
    private void remember(JSONArray notes) {
        if (notes == null) return;
        for (int i = 0; i < notes.length() && i < 5; i++) {
            JSONObject n = notes.optJSONObject(i);
            if (n == null) continue;
            String r = Memory.write(svc, n.optString("file", Memory.USER), n.optString("note", ""), true);
            AgentLog.add("Memory note: " + r);
        }
    }


    // ------------------------------------------------------------------ screens and extra calls

    private boolean finishChecked;
    private String lastNoted = "";
    /** The accessibility event time when the AI's current screen was read: later events mean the screen moved on. */
    private long screenEventAt;
    private String lastKey = "";
    /** Actions on an element the AI picked by its number: checked against the newer screen before they run. */
    private static final java.util.Set<String> ON_ELEMENT = new java.util.HashSet<String>(java.util.Arrays.asList(
            "tap", "long_press", "type_text"));
    /** Tools that may run twice on the same screen (they don't change it, or ask the person). */
    private static final java.util.Set<String> NOT_REPEATS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "point_at", "ask_user", "wait", "say", "read_memory", "write_memory"));
    private int repeats = 0;
    private int[] lastPointSig;
    private int lastPointX, lastPointY;
    private final java.util.Map<String, Integer> tries = new java.util.HashMap<String, Integer>();
    private static final java.util.Set<String> SCREEN_ACTIONS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "tap", "tap_point", "long_press", "press_key", "swipe", "scroll", "do_steps"));
    private static final java.util.Set<String> LOOPY = new java.util.HashSet<String>(java.util.Arrays.asList(
            "tap", "tap_point", "type_text", "long_press", "open_app", "open_url", "media", "do_steps"));

    private volatile String lastShot;

    /** Reads the screen (element list and screenshot); keeps the screenshot for the run's trace. */
    private ScreenState read(boolean afterError) {
        // While they talk the AI gets no screenshot (only the element list), so none is taken: it saves 0.4 to 0.6 s.
        ScreenState r;
        synchronized (capLock) {
            // The screen as read the moment they finished (while the AI was still answering their partial words), if
            // no step has run since: the first step on their full words doesn't wait for a new screenshot.
            if (!speaking && prefetched != null && prefetchedStep == stepsDone
                    && System.currentTimeMillis() - prefetchedAt < 4000) {
                r = prefetched;
                screenEventAt = prefetchedEventAt;
                AgentLog.add("Timing: used the screen read when you finished (" + (System.currentTimeMillis() - prefetchedAt) + " ms old)");
            } else { screenEventAt = svc.lastEventAt; r = svc.capture(!speaking); }
            prefetched = null;
        }
        if (r.screenshotB64 != null) lastShot = r.screenshotB64;
        return r;
    }

    /** The AI chose to show the user how (point_at): they do the taps for the rest of this task. */
    volatile boolean guiding;

    /** Words the user said in this task (request, later messages and answers). */
    private final StringBuilder heard = new StringBuilder();

    // ------------------------------------------------------------------ small helpers

    /** Waits, checking for Stop, and shows a status while waiting. */
    void pause(long ms, String why) throws StopException {
        if (why != null) show(why);
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) { checkStop(); AgentService.sleep(200); }
    }

    boolean stopAsked() { return stop; }

    /** The element the AI chose, refreshed from the app: still on screen, visible, with the same text, in the same place. */
    private static boolean stillInPlace(ScreenState.Element e) {
        if (e == null || e.node == null || e.screenBounds == null) return false;
        try {
            CharSequence t0 = e.node.getText(), d0 = e.node.getContentDescription();
            String before = String.valueOf(t0) + "|" + String.valueOf(d0);
            if (!e.node.refresh() || !e.node.isVisibleToUser()) return false;
            String after = String.valueOf(e.node.getText()) + "|" + String.valueOf(e.node.getContentDescription());
            if (!before.equals(after)) return false;
            android.graphics.Rect r = new android.graphics.Rect();
            e.node.getBoundsInScreen(r);
            return Math.abs(r.left - e.screenBounds.left) <= 12 && Math.abs(r.top - e.screenBounds.top) <= 12
                    && Math.abs(r.right - e.screenBounds.right) <= 12 && Math.abs(r.bottom - e.screenBounds.bottom) <= 12;
        } catch (Exception x) { return false; }
    }

    private boolean inCall() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) svc.getSystemService(android.content.Context.AUDIO_SERVICE);
            int m = am == null ? 0 : am.getMode();
            return m == android.media.AudioManager.MODE_IN_CALL || m == android.media.AudioManager.MODE_IN_COMMUNICATION;
        } catch (Exception e) { return false; }
    }

    void checkStop() throws StopException {
        if (stop) throw new StopException();
    }

    static final class StopException extends Exception {
        StopException() { super("stopped"); }
    }
}
