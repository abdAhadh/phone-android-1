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

    private static final int MAX_STEPS = 40;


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
    private long prefetchedAt;
    /** What the pill last said, so the end of speech can replace a "listening" line. */
    private volatile String shown = "";
    private void show(String s) { shown = s == null ? "" : s; svc.setStatus(s); }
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
                    ScreenState st = svc.capture(true);
                    prefetched = st; prefetchedStep = at; prefetchedAt = System.currentTimeMillis();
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

    /** New things from the person since the model last heard from them, as text to add to its next input. */
    private static final Pattern NEXT_STEP = Pattern.compile("^[,.;]*\\s*(and then|and after that|after that|then|and also|also|and)\\b",
            Pattern.CASE_INSENSITIVE);
    /**
     * True when the final words only add another step after the words the AI chose from ("open the clock and start a
     * timer for 3 minutes" + "and then open display settings"): the chosen action still fits, so it runs at once and the
     * new step comes with the next turn, instead of a second round trip to ask again.
     */
    static boolean onlyAddsSteps(String partial, String fin) {
        String a = norm(partial), b = norm(fin);
        if (a.isEmpty() || !b.startsWith(a) || b.length() == a.length()) return false;
        return NEXT_STEP.matcher(fin.trim().substring(Math.min(fin.trim().length(), lenOfPrefix(fin.trim(), a)))).find();
    }
    /** Length in the raw text that covers the normalised prefix. */
    private static int lenOfPrefix(String raw, String normPrefix) {
        for (int i = 1; i <= raw.length(); i++) if (norm(raw.substring(0, i)).length() >= normPrefix.length()) return i;
        return raw.length();
    }


    // ------------------------------------------------------------------ routes that worked (RouteMemory)
    private final JSONArray routeSteps = new JSONArray();
    private boolean replayable = true, replayTried;
    private int replayed;
    /** Steps that change nothing a route depends on (talking, waiting), so they don't stop a route from being kept. */
    private static final java.util.Set<String> NO_ROUTE_EFFECT = new java.util.HashSet<String>(java.util.Arrays.asList(
            "wait", "say", "read_memory", "write_memory", "finish"));

    private static boolean lastIsTap(JSONArray steps) {
        JSONObject l = steps.optJSONObject(steps.length() - 1);
        return l != null && ("tap".equals(l.optString("name")) || "long_press".equals(l.optString("name")));
    }

    private String routeKeyWords() { return finalTold || !speech.isEmpty() ? (speech.isEmpty() ? goal : speech) : goal; }

    /**
     * Replays a route that worked before for these same words, checking each element before it is used. Returns a
     * note for the AI (what was done, and where it stopped), or null when there was no route or nothing ran.
     */
    private String replayRoute(String words) throws StopException {
        replayTried = true;
        if (session.guideOnly || guideAsked()) return null;
        JSONArray steps = RouteMemory.get(svc, words);
        if (steps == null) return null;
        long t0 = System.currentTimeMillis();
        AgentLog.add("Replaying a route that worked before (" + steps.length() + " steps)");
        StringBuilder done = new StringBuilder();
        ScreenState now = null;
        String stoppedAt = null;
        for (int i = 0; i < steps.length(); i++) {
            checkStop();
            JSONObject st = steps.optJSONObject(i);
            if (st == null) break;
            String name = st.optString("name");
            JSONObject args;
            try { args = new JSONObject(st.optJSONObject("args").toString()); } catch (Exception e) { break; }
            if (i > 0) svc.waitForIdle(1200, 300);
            now = svc.capture(false);
            if (args.has("_x")) {
                ScreenState.Element e = RouteMemory.find(now, args);
                // An app that is still drawing its first screen: look again a few times before calling it different.
                for (int k = 0; e == null && k < 3; k++) { AgentService.sleep(400); now = svc.capture(false); e = RouteMemory.find(now, args); }
                if (e == null) { stoppedAt = "step " + (i + 1) + " (" + name + " \"" + args.optString("_label") + "\") wasn't on the screen"; break; }
                args.remove("_label"); args.remove("_x"); args.remove("_y"); args.remove("_edit");
                try { args.put("element_id", e.id); } catch (JSONException x) { break; }
            }
            String status = args.optString("status", "");
            if (!status.isEmpty()) show(!speaking && status.toLowerCase(java.util.Locale.ROOT).startsWith("listen") ? "Working on it…" : status);
            String r;
            try { r = actions.execute(name, args, now); } catch (StopException e) { throw e; } catch (Exception e) { r = "That action failed: " + e.getMessage(); }
            AgentLog.add("  route step " + (i + 1) + ": " + name + " -> " + r);
            String low = r.toLowerCase(java.util.Locale.ROOT);
            if (low.matches("(?s).*(not run|did not go through|there is no element|declined|said no|failed).*")) { stoppedAt = "step " + (i + 1) + " didn't work (" + r + ")"; break; }
            replayed++;
            routeSteps.put(st);
            done.append(i + 1).append(". ").append(name).append(" ").append(shortArgs(args)).append("\n");
            if ("open_app".equals(name) || "open_url".equals(name) || "open_settings".equals(name)) svc.waitForOpen(now.packageName, 3000);
        }
        // Let the last step's screen come up before the AI looks at it (a page or dialog opening late was tapped again).
        if (replayed > 0) svc.waitForIdle(2500, 450);
        // The last tap changed nothing on the screen: the route didn't really get there, so the AI does the rest.
        if (replayed > 0 && stoppedAt == null && now != null && lastIsTap(steps)) {
            ScreenState after = svc.capture(false);
            if (after.treeText.equals(now.treeText)) {
                stoppedAt = "its last step (a tap) didn't change the screen";
                replayed--;
                if (routeSteps.length() > 0) routeSteps.remove(routeSteps.length() - 1);
                int cut = done.lastIndexOf("\n", Math.max(0, done.length() - 2));
                done.setLength(cut < 0 ? 0 : cut + 1);
            }
        }
        long ms = System.currentTimeMillis() - t0;
        AgentLog.add("Route replay: " + replayed + " of " + steps.length() + " steps in " + ms + " ms, no AI" + (stoppedAt == null ? "" : "; stopped: " + stoppedAt));
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST route replayed " + replayed + " of " + steps.length() + " steps in " + ms + " ms");
        if (stoppedAt != null) { RouteMemory.forget(svc, words); replayable = true; }
        if (replayed == 0) return null;
        stepsDone += replayed;
        return "Pilot already did these steps for this request, from a route that worked before for the same words:\n" + done
                + (stoppedAt == null ? "That was the whole route. Check that the screen really shows what the request asked for. If it does, "
                        + "finish with the result; if not, do the steps still needed."
                        : "It stopped there because " + stoppedAt + ". Carry on from this screen.");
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
            if (isQuestion(m)) {
                owedAnswer = m;
                sb.append(" This is a question: answer it now with say, in one short plain sentence (what you are doing, or what "
                        + "is in the way), then carry on. If it changes the request, follow the new words.");
            }
            AgentLog.add("You said meanwhile: " + m);
        }
        return sb.toString();
    }

    /** A question the person asked while Pilot works: it gets an answer in the bubble before the next action. */
    private String owedAnswer;
    private static final Pattern QUESTION = Pattern.compile(
            "(\\?\\s*$)|^\\s*(why|what|how|where|when|which|who|is|are|did|didn't|does|can't|cannot|can you not|have you|are you)\\b",
            Pattern.CASE_INSENSITIVE);
    static boolean isQuestion(String m) { return m != null && words(m) >= 2 && QUESTION.matcher(m.trim()).find(); }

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
        AgentService.sleep("voice".equals(source) ? 150 : 600);
        checkStop();

        String routeNote = speaking ? null : replayRoute(goal);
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
        if (routeNote != null) ask += "\n\n" + routeNote;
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
            if (heldWait == null && !replayTried && !speaking && finalTold && stepsDone <= 1 && !actions.sentAny()) {
                String note = replayRoute(speech.isEmpty() ? goal : speech);
                if (note != null) {
                    screen = read(false);
                    brain.nudge(note + news() + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64);
                }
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

            // They asked something while Pilot works ("What happened?"): the answer comes first, in the bubble.
            if (owedAnswer != null) {
                String q = owedAnswer;
                owedAnswer = null;
                if (!"say".equals(name) && !"finish".equals(name) && !"ask_user".equals(name)) {
                    AgentLog.add("Answering your question first: " + q);
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST asked the AI to answer a question asked during the task");
                    brain.answer(t, "Not run: the user asked \"" + q + "\" while you work. Answer it first with say, in one short "
                            + "plain sentence (what you are doing, or what is in the way), then carry on with the task." + news(), null, true);
                    open = null;
                    continue;
                }
            }

            // While they talk: never open something on a half-heard name. The words so far must name it in full.
            if (speaking && ("open_app".equals(name) || "open_settings".equals(name) || "open_url".equals(name))
                    && !RealtimeEars.matches(name, input, speech)) {
                AgentLog.add("Not opening yet: \"" + speech + "\" doesn't name it in full");
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST held an open on a half-heard name: " + name + " " + input);
                brain.answer(t, "Not run: the user's words so far (\"" + speech + "\") don't name that in full yet. Call wait for more of their words.", null, true);
                open = null;
                wantMoreSpeech = true;
                continue;
            }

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
                if (fin.isEmpty() || !(norm(fin).equals(norm(snap)) || onlyAddsSteps(snap, fin))) {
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
            else if (fromPartial && !speaking && !SAFE_WHILE_SPEAKING.contains(name) && !norm(speech).equals(norm(knew))
                    && !onlyAddsSteps(knew, speech)) {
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
                // From the traces: "changed to 1 January" while the screen showed 31 Dec. A date or price in the
                // answer that the screen doesn't show gets one look before it goes to the user.
                String missing = ok && !claimChecked ? missingClaim(msg, screen.treeText) : null;
                if (missing != null) {
                    claimChecked = true;
                    AgentLog.add("Answer check: the screen doesn't show \"" + missing + "\"");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST answer check: screen lacks " + missing);
                    brain.answer(t, "Not finished yet: your message says \"" + missing + "\", but the screen's element list doesn't "
                            + "show it. Look at the screenshot: if the screen really shows it, call finish again with the same "
                            + "message. If not, fix it on the screen first, or finish with what the screen does show." + news()
                            + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, false);
                    open = null;
                    continue;
                }
                // From a v0.7.3 test: the text was typed after the Send tap, so the box still held it, yet the answer said "Sent".
                String unsent = actions.unsentText();
                if (ok && !unsentChecked && unsent != null && SAYS_SENT.matcher(msg).find()) {
                    unsentChecked = true;
                    AgentLog.add("Send check: \"" + unsent + "\" was typed after the last Send");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST send check: typed after the last send");
                    brain.answer(t, "Not finished yet: you typed \"" + unsent + "\" but tapped no Send after typing it, so it may still "
                            + "be in the message box and not sent. Look at the screenshot. If the box still holds the text, tap Send "
                            + "now. If the chat shows it as a sent message and the box is empty, call finish again." + news()
                            + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, false);
                    open = null;
                    continue;
                }
                // From a v0.8 test: the chat showed the same text from an earlier task, and the answer said "sent" with no Send
                // in this one.
                boolean claimsSent = ok && !actions.sentAny() && SAYS_SENT.matcher(msg).find() && !SAYS_NOT_SENT.matcher(msg).find();
                if (claimsSent && noSendChecked && asksToSend()) {
                    // Still no Send: never tell them it went.
                    AgentLog.add("Send check: still nothing sent, so I say so");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST send check: answer replaced, nothing was sent");
                    return "Couldn't finish: I didn't send it this time. The same words in the chat are from before. Ask me again and I'll send it.";
                }
                if (claimsSent && !noSendChecked) {
                    noSendChecked = true;
                    AgentLog.add("Send check: the answer says sent, but nothing was sent in this task");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST send check: says sent with no send");
                    brain.answer(t, "Not finished yet: your message says it was sent, but you haven't tapped Send (or pressed Enter in a "
                            + "message box) in this task. A message already in the chat is from before, not from this task. If the "
                            + "person asked you to send something, they want it sent now, even if the same words show from before: type "
                            + "it in the message box and tap Send. If they only asked about a message from before, call finish again "
                            + "with the same message." + news()
                            + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, false);
                    open = null;
                    continue;
                }
                // From a v0.8 test: Send was tapped and the box was empty, yet the answer said "not sent" (it read an old screen).
                if (!notSentChecked && actions.sentAny() && actions.unsentText() == null && SAYS_NOT_SENT.matcher(msg).find()) {
                    notSentChecked = true;
                    AgentLog.add("Send check: the answer says not sent, but Send was tapped after the text was typed");
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST send check: says not sent after a send");
                    AgentService.sleep(800);
                    screen = read(false);
                    brain.answer(t, "Check before you finish: you tapped Send after typing the text, and an empty message box after "
                            + "Send means it went. Look at the chat in this new screenshot. If the message shows in the conversation, "
                            + "it was sent: finish and say so. Only if the box still holds the text, tap Send." + news()
                            + "\n\nThe screen now:\n" + screen.treeText, screen.screenshotB64, false);
                    open = null;
                    continue;
                }
                if (!finishChecked && handsBack(msg, ok)) {
                    // One check before ending: from the traces, the agent often stopped with work it could still do.
                    finishChecked = true;
                    AgentLog.add("Finish check: \"" + msg + "\"");
                    String sentNote = actions.sentAny() ? "You already sent something in this task: an empty message box after "
                            + "Send means it went, so never send it again. " : "";
                    brain.answer(t, sentNote + "Not finished yet. Your message leaves steps to the user. Before ending, check: is anything "
                            + "left that you can do yourself (scroll, search, tap Install, fill in details, pick a sensible "
                            + "default)? If yes, do it now. If you need a choice from the user, use ask_user and continue. If "
                            + "what's left is only payment, a password or code, unlocking, or a decision only they can make, "
                            + "call finish again with the same message." + news() + "\n\nThe screen now:\n" + screen.treeText,
                            actions.sentAny() ? screen.screenshotB64 : null, false);
                    open = null;
                    continue;
                }
                remember(input.optJSONArray("remember"));
                if (!ok) outcome = "not_done";
                if (ok && replayable && !actions.sentAny() && routeSteps.length() >= 2) {
                    RouteMemory.save(svc, routeKeyWords(), routeSteps);
                    AgentLog.add("Saved this route (" + routeSteps.length() + " steps) for the next time you ask the same");
                } else if (!ok && replayed > 0) RouteMemory.forget(svc, routeKeyWords());
                return (ok ? "" : "Couldn't finish: ") + msg;
            }

            // The same action on the same screen again and again: say so, so the model tries something else.
            JSONObject sig = new JSONObject(input.toString());
            sig.remove("status");
            sig.remove("irreversible");
            // Taps a few pixels apart are the same tap (the Spotify loop tapped 390,809 then 391,810 ...).
            for (String k : new String[]{"x", "y", "x1", "y1", "x2", "y2"}) if (sig.has(k)) sig.put(k, sig.optInt(k) / 24);
            // The same action over and over, even when the screen differs a little each time (a field that
            // keeps its text, a list that reloads): after the fourth try, ask for another way.
            if (LOOPY.contains(name)) {
                String any = name + sig;
                Integer n = tries.get(any);
                n = n == null ? 1 : n + 1;
                tries.put(any, n);
                if (n >= 8) {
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
            if (repeats >= 2 && !"point_at".equals(name) && !"ask_user".equals(name)) {
                repeats = 0;
                brain.answer(t, "Not run: you have tried this same action on this same screen three times and nothing "
                        + "changed. Try a different way, or call finish and say what is blocking the task." + news(), null, true);
                open = null;
                continue;
            }
            // A how-to request ("show me how") is guided: the person does the taps, Pilot points (setup screens aside).
            if ((session.guideOnly || guideAsked()) && HANDS_ON.contains(name) && !"scroll".equals(name) && !Guide.isSetupTap(name, input, screen)) {
                brain.answer(t, "Not run: guide mode is on, so the user does the taps. Use point_at to show them where, "
                        + "and say what to do." + news(), null, true);
                open = null;
                continue;
            }
            String status = input.optString("status", "");
            if (!status.isEmpty()) show(!speaking && status.toLowerCase(java.util.Locale.ROOT).startsWith("listen") ? "Working on it…" : status);
            AgentLog.add("Step " + step + ": " + name + " " + input.toString());
            if (!speaking && !"wait".equals(name)) Timing.once("first step after you finished (" + name + ")");
            stepsDone = step;

            String outcome;
            boolean isError = false;
            JSONObject kept = replayable ? RouteMemory.step(name, input, screen) : null;
            // A route with a step that needs a yes (a send, a booking) is never kept: it would hold what was sent.
            if ((!RouteMemory.KEPT.contains(name) && !NO_ROUTE_EFFECT.contains(name)) || input.optBoolean("irreversible", false)) replayable = false;
            try {
                outcome = heldNote + actions.execute(name, input, screen);
            } catch (StopException e) {
                throw e;
            } catch (Exception e) {
                outcome = "That action failed: " + e.getMessage();
                isError = true;
            }
            AgentLog.add("  -> " + outcome);
            if (kept != null && !isError && !outcome.toLowerCase(java.util.Locale.ROOT).matches("(?s).*(not run|did not go through|there is no element|declined|said no).*")) routeSteps.put(kept);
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
            // Waiting for more words while they talk: nothing on the screen moved, so the AI goes on with the same screen
            // (a screen read and a wait for quiet cost about 2 s between the app's name and opening it, Dec 31 test).
            boolean wordsOnly = "wait".equals(name) && speaking;
            if (wordsOnly) { /* nothing to wait for or read */ }
            else if ("open_url".equals(name) || "open_app".equals(name) || "open_settings".equals(name)
                    || ("type_text".equals(name) && input.optBoolean("press_enter", false))) {
                // A new app or page: wait for it to come to the front, then to settle (an app opening from cold
                // sent no events for a while, so a plain quiet wait read the old app's screen).
                String from = screen.packageName == null ? "" : screen.packageName;
                boolean sameApp = "type_text".equals(name)
                        || ("open_url".equals(name) && from.matches(".*(chrome|browser|firefox|opera|brave|edge).*"))
                        || ("open_settings".equals(name) && from.equals("com.android.settings"));
                if (sameApp) svc.waitForIdle(2500, 450);
                else svc.waitForOpen(from, 3000);
            } else if (!"point_at".equals(name) && !"ask_user".equals(name)) svc.waitForIdle(1500);
            long tcap = System.currentTimeMillis();
            String before = screen.treeText;
            int beforeCount = screen.elements.size();
            if (!wordsOnly) screen = read(isError);
            // Caught in the middle of a page change (a few elements where there were many): from the traces, the AI
            // then tapped the old place again and picked an option on the new page. Let the page finish first.
            if (!isError && SCREEN_ACTIONS.contains(name) && beforeCount >= 12 && screen.elements.size() < Math.max(8, beforeCount * 4 / 10)) {
                AgentLog.add("  (the page was still changing: " + screen.elements.size() + " elements; reading it again)");
                svc.waitForIdle(2500, 600);
                screen = read(isError);
            }
            if (!isError && SCREEN_ACTIONS.contains(name) && before != null && before.equals(screen.treeText)) {
                // A page that opens slowly looks unchanged at first; the AI then tapped again and the second tap landed
                // on the new page (it picked an option there). Look again before saying nothing changed.
                svc.waitForIdle(2500, 600);
                screen = read(isError);
                if (before.equals(screen.treeText)) {
                    outcome += " The screen didn't change after this.";
                    AgentLog.add("  (the screen didn't change)");
                } else AgentLog.add("  (the screen changed late; read it again)");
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

    private boolean finishChecked, claimChecked, unsentChecked, notSentChecked, noSendChecked;
    /** True if the request asks to send something (a text, a message, an email), not only to look. */
    private boolean asksToSend() { String g = goal; return g != null && SENDS.matcher(g).find(); }
    private static final java.util.regex.Pattern SENDS = java.util.regex.Pattern.compile("(?i)\\b(send|text|message|mail|reply|tell)\\b");
    private static final java.util.regex.Pattern SAYS_NOT_SENT = java.util.regex.Pattern.compile(
            "(?i)\\b(not|never|wasn.t|isn.t|hasn.t)\\s+(been\\s+|yet\\s+)?sent\\b|\\b(didn.t|did not)\\s+send\\b");
    private static final java.util.regex.Pattern SAYS_SENT = java.util.regex.Pattern.compile("(?i)\\b(sent|texted|messaged|delivered)\\b");

    private static final Pattern MONTH_DAY = Pattern.compile(
            "(?i)\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\b");
    private static final Pattern PRICE = Pattern.compile("[₹$€£]\\s?(\\d[\\d,]*)");
    /** The first date or price in the answer that the screen's text doesn't show, or null. */
    static String missingClaim(String msg, String tree) {
        if (msg == null || tree == null) return null;
        String t = tree.toLowerCase(java.util.Locale.ROOT).replace(",", "");
        java.util.regex.Matcher p = PRICE.matcher(msg);
        while (p.find()) { String n = p.group(1).replace(",", ""); if (n.length() >= 3 && !t.contains(n)) return p.group(); }
        java.util.regex.Matcher d = MONTH_DAY.matcher(msg);
        while (d.find()) {
            String day = d.group(1), mon = d.group(2).toLowerCase(java.util.Locale.ROOT);
            if (!Pattern.compile("\\b0?" + day + "(st|nd|rd|th)?\\s*(of\\s+)?" + mon).matcher(t).find()
                    && !Pattern.compile("\\b" + mon + "[a-z]*\\s*0?" + day + "\\b").matcher(t).find()) return d.group();
        }
        return null;
    }

    private static final Pattern HAND_BACK = Pattern.compile(
            "(?i)(\\byou (can|could|may|need to|will need to|'ll need to|should)\\b|\\bplease\\b|\\b(tap|scroll|select|choose|"
            + "enter|pick|open|install|download)\\b[^.]*\\b(yourself|to (continue|proceed|finish|find|check))|\\?\\s*$|let me know)");
    private static final Pattern LEGIT_STOP = Pattern.compile(
            "(?i)\\b(pay|payment|checkout|upi|card|password|pin|otp|code|sign in|log ?in|unlock|biometric|fingerprint)\\b");

    /** True if a finish message hands work back that the agent might still be able to do. */
    private static boolean handsBack(String msg, boolean ok) {
        if (msg == null) return false;
        if (LEGIT_STOP.matcher(msg).find()) return false;
        return !ok || HAND_BACK.matcher(msg).find();
    }
    private String lastKey = "";
    private int repeats = 0;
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
                AgentLog.add("Timing: used the screen read when you finished (" + (System.currentTimeMillis() - prefetchedAt) + " ms old)");
            } else r = svc.capture(!speaking);
            prefetched = null;
        }
        if (r.screenshotB64 != null) lastShot = r.screenshotB64;
        return r;
    }

    /** Words the user said in this task (request, later messages and answers), for the guide check. */
    private final StringBuilder heard = new StringBuilder();
    private static final Pattern HOW_TO = Pattern.compile(
            "\\b(how (do|can|should|would) (i|we|you)|how to|show me (how|where)|teach me|guide me|walk me through|"
            + "help me (learn|understand)|explain how)\\b", Pattern.CASE_INSENSITIVE);
    boolean guideAsked() {
        return HOW_TO.matcher(heard.toString() + " " + goal + " " + speech).find();
    }

    // ------------------------------------------------------------------ small helpers

    /** Waits, checking for Stop, and shows a status while waiting. */
    void pause(long ms, String why) throws StopException {
        if (why != null) show(why);
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) { checkStop(); AgentService.sleep(200); }
    }

    void checkStop() throws StopException {
        if (stop) throw new StopException();
    }

    static final class StopException extends Exception {
        StopException() { super("stopped"); }
    }
}
