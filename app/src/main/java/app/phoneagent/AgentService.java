package app.phoneagent;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The accessibility service: reads the screen, takes screenshots, performs taps, typing and
 * swipes, and shows the floating Stop panel. The AI loop itself lives in {@link Agent}.
 */
public class AgentService extends AccessibilityService {

    private static volatile AgentService instance;
    public static AgentService get() { return instance; }

    boolean phoneLocked() {
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    /** Steps realtime voice ran while the person talked, for the agent's next input. */
    private final java.util.concurrent.ConcurrentLinkedQueue<String> headStarts = new java.util.concurrent.ConcurrentLinkedQueue<String>();
    void noteHeadStart(String line) { headStarts.add(line); Agent a = current(); if (a != null) a.wake(); }
    String takeHeadStarts() {
        StringBuilder sb = new StringBuilder();
        String l;
        while ((l = headStarts.poll()) != null) sb.append("\n\n(").append(l).append(" Carry on from this screen.)");
        return sb.toString();
    }
    void clearHeadStarts() { headStarts.clear(); }

    private final Handler main = new Handler(Looper.getMainLooper());
    volatile long lastEventAt = 0;
    private volatile Agent current;

    WindowManager wm;
    /** Whether the dot, bubble and guide circle are on screen and touchable: one owner for that. */
    final Overlays overlays = new Overlays();
    private VoiceDot voice;


    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        AgentLog.add("Accessibility access is on.");
        // Turned on while a payment app is on screen: no new window event will come, so look once now, before
        // the dot goes up (a dot over a payment app is one more thing such apps stop a payment for).
        String pay = paymentAppOnScreen();
        if (pay != null) { stepAsideFor(pay, "on screen when turned on"); return; }
        // Android doesn't always have the window list ready in this call (on an Android 15 test phone Pilot, turned
        // on by the shortcut over a payment app that then sent no event, stayed on). So look again a few times.
        lookAgainForPayment(1);
        Notice.cancelPaymentOff(this);   // back on: the "i turned myself off" notice is out of date
        Prefs.setSteppedAside(this, false);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST back on, way back set: " + BackOn.shortcut(this));
        main.post(new Runnable() { @Override public void run() { ensureChat(); } });
        main.postDelayed(aloneCheck, 1000);
        Server.warm(this);
        new Thread("pa-apps") { @Override public void run() { launcherApps(); } }.start();
        // The list of apps (names only) stays current: an install or uninstall reads it again.
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.content.Intent.ACTION_PACKAGE_ADDED);
            f.addAction(android.content.Intent.ACTION_PACKAGE_REMOVED);
            f.addDataScheme("package");
            android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, android.content.Intent i) { phone.appsChanged(); }
            };
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, android.content.Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(r, f);
        } catch (Exception ignored) { }
        refreshDot();
    }

    /** Shows or removes the floating voice dot, following the setting on the main screen. */
    public void refreshDot() {
        main.post(new Runnable() {
            @Override public void run() {
                if (wm == null) return;
                if (voice == null) voice = new VoiceDot(AgentService.this, wm);
                // No account, no dot: a signed-out phone shows the dot again once it signs in.
                if (Prefs.voiceDot(AgentService.this) && Account.signedIn(AgentService.this)) voice.show(); else voice.remove();
                overlays.attach(voice, chat, guide);
            }
        });
    }

    /** Starts a task from the voice dot, with the same settings as the main screen. */
    void startVoiceTask(String text) {
        if (!Server.configured(this)) { showPanel("This copy of me has no server address yet.", false); return; }
        startTask(text, "voice", false);
    }

    /**
     * They said yes to the side button: Pilot adds "talk to pilot" to the app list and sets the button itself, as a
     * task. When the task ends, the bubble says how to call Pilot now.
     */
    void setUpSideButton() { setUpSideButton(1); }

    /**
     * One try at the side button setup; when the phone shows it isn't set afterwards, one more try (in a test the AI
     * once said it was done after only opening the list).
     */
    private void setUpSideButton(final int attempt) {
        if (attempt == 1) {
            SideButton.enableTalkEntry(this);
            AgentLog.add("Side button: setting it up for you");
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST side button setup started");
        } else AgentLog.add("Side button: it isn't set yet, trying once more");
        final long began = android.os.SystemClock.uptimeMillis();
        // Other phones: the digital assistant page opens straight away, so the task is a pick and a confirm
        // (finding the page through Settings sometimes took 15 taps). On Samsung, a moment for the app list to take
        // in "talk to pilot" before Settings reads it.
        boolean opened = !SideButton.samsung() && SideButton.openAssistantPage(this);
        String t0 = opened ? SideButton.pickTask() : SideButton.task();
        final String task = attempt > 1 ? "Pilot isn't the digital assistant yet. " + t0 : t0;
        main.postDelayed(new Runnable() { @Override public void run() { startTask(task, "voice", false); } }, opened ? 1500 : 600);
        main.postDelayed(new Runnable() {
            @Override public void run() {
                long t = android.os.SystemClock.uptimeMillis() - began;
                if (isRunning() && t < 240000) { main.postDelayed(this, 1000); return; }
                if (t < 3000) { main.postDelayed(this, 1000); return; }
                Boolean set = SideButton.isSet(AgentService.this);
                AgentLog.add("Side button: " + (set == null ? "can't read the setting" : set ? "set" : "not set"));
                if (Boolean.FALSE.equals(set) && attempt < 2) { setUpSideButton(attempt + 1); return; }
                String line = Boolean.FALSE.equals(set)
                        ? "I couldn't finish the side button. Tap me and start speaking. You can try it again from my settings."
                        : "Done. " + SideButton.how() + " or tap me, then talk.";
                if (Boolean.FALSE.equals(set)) SideButton.turnOff(AgentService.this); else Prefs.setSideButton(AgentService.this, true);
                Prefs.setSideOffered(AgentService.this, true);
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST side button setup ended: " + (set == null ? "unknown" : set) + ", said: " + line);
                chatNote(line, 20000);
            }
        }, 3000);
    }

    /** Setup just finished: the first-run tutorial shows on the dot. */
    void setupFinished() { main.post(new Runnable() { @Override public void run() { if (voice != null) voice.maybeTutorial(); } }); }

    /** Test hook (any thread but main): Pilot taps the centre of its own dot. */
    void testSelfTapOnDot() {
        android.graphics.Rect r = lastDot;
        if (r == null) { AgentLog.add("TEST self tap: no dot"); return; }
        // Five taps: whether the dot window gets an injected touch on the emulator varies from tap to tap.
        boolean ok = true;
        for (int i = 0; i < 5; i++) { ok &= tapScreen(r.centerX(), r.centerY()); sleep(400); }
        android.util.Log.i("PhoneAgent", "TEST self tap on the dot " + (ok ? "done" : "did not go through"));
    }
    private volatile android.graphics.Rect lastDot;

    /** Test hook: logs where the dot is ("TEST dot at x,y"), so tests tap it where it really is. */
    void testWhereDot() { main.post(new Runnable() { @Override public void run() { if (voice != null) voice.logPosition(); } }); }

    /** Test hook: the same as a quick tap on the dot. */
    void testTapDot() { main.post(new Runnable() { @Override public void run() { if (voice != null) voice.tapForTest(); } }); }

    void simulateVoiceFile(final String path, final boolean tap) {
        main.post(new Runnable() { @Override public void run() { if (voice != null) voice.simulateFile(path, tap); } });
    }

    /** Test hook: a tap-to-talk session fed with revised transcripts, frames split by " / ". */
    void simulateFrames(final String frames, final long paceMs) {
        main.post(new Runnable() { @Override public void run() { if (voice != null) voice.simulateFrames(frames.split(" / "), paceMs); } });
    }

    /** Test hook: types a fake transcript into the voice bubble and lets go. */
    void simulateVoice(final String text, final long paceMs) {
        main.post(new Runnable() { @Override public void run() { if (voice != null) voice.simulate(text, paceMs); } });
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Guide mode waits for the person to act in the app (not in Pilot's own windows), and the load waits
        // count only the app's events: Pilot's own bubble changing ("Thinking…") isn't the page loading.
        CharSequence pkg = event.getPackageName();
        // A payment app on screen. Any event of its counts, not only a new window: Android holds back one event
        // of each kind for 200 ms and a newer one of that kind (Pilot's own bubble, the system's) replaces it,
        // so the payment app's "new window" may never arrive; its redraw events always do. Events from a second
        // window (split screen, pop-up view) count the same way. A payment app's home screen widget also sends
        // events under its name, so anything but a new window is checked against the windows on screen.
        if (pkg != null && !steppingAside && PaymentApps.blocksAccessibility(pkg.toString()) && Prefs.offForPayments(this)
                && (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || paymentAppOnScreen() != null)) {
            stepAsideFor(pkg.toString(), "event " + AccessibilityEvent.eventTypeToString(event.getEventType()));
            return;
        }
        if (pkg != null && getPackageName().contentEquals(pkg)) return;
        lastEventAt = System.currentTimeMillis();
        // Setup may have finished while this service was being bound again: the tutorial shows once the dot is up.
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && voice != null
                && lastEventAt - tutorialCheckAt > 1000) { tutorialCheckAt = lastEventAt; voice.maybeTutorial(); }
        String what = null;
        switch (event.getEventType()) {
            case AccessibilityEvent.TYPE_VIEW_CLICKED: what = "tapped " + describe(event); break;
            case AccessibilityEvent.TYPE_VIEW_LONG_CLICKED: what = "long-pressed " + describe(event); break;
            case AccessibilityEvent.TYPE_VIEW_SCROLLED: what = "scrolled"; break;
            case AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED: what = "typed in a text field"; break;
            case AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED: what = "opened a new screen"; break;
            default: break;
        }
        if (what != null) {
            // A tap, long-press or typing outranks the scroll or redraw that often follows it within a second
            // (turning on dark theme redraws the whole page), so the guide doesn't miss that they acted.
            long now = System.currentTimeMillis();
            boolean weak = "scrolled".equals(what) || "opened a new screen".equals(what);
            String prev = userActionWhat;
            boolean prevStrong = prev != null && !"scrolled".equals(prev) && !"opened a new screen".equals(prev);
            if (!(weak && prevStrong && now - userActionAt < 1500)) userActionWhat = what;
            userActionAt = now;
        }
    }

    private long tutorialCheckAt;

    private static String describe(AccessibilityEvent e) {
        CharSequence t = e.getText() != null && !e.getText().isEmpty() ? e.getText().get(0) : e.getContentDescription();
        String s = t == null ? "" : t.toString().trim();
        if (s.length() > 40) s = s.substring(0, 40) + "…";
        return s.isEmpty() ? "something" : "\"" + s + "\"";
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST service unbound");
        stopTask("Accessibility access was turned off.");
        removeDot();
        removeChat();
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        stopTask("Service stopped.");
        removeDot();
        removeChat();
        instance = null;
        super.onDestroy();
    }

    private void removeChat() {
        main.post(new Runnable() {
            @Override public void run() {
                if (chat != null) chat.destroy();
                if (guide != null) guide.clear();
                chat = null;
                guide = null;
                overlays.attach(voice, null, null);
            }
        });
    }

    private void removeDot() {
        final VoiceDot v = voice;
        if (v != null) main.post(new Runnable() { @Override public void run() { v.remove(); } });
    }

    // ---------------------------------------------------------------- the conversation

    private volatile Session session;
    private ChatPanel chat;
    private GuideOverlay guide;
    private volatile long userActionAt;
    private volatile String userActionWhat;

    /** The open conversation, or a new one if the last went quiet for too long or was closed. */
    synchronized Session session() {
        Session s = session;
        if (s == null || s.expired()) {
            if (s != null) AgentLog.add("New chat (the last one " + (s.ended ? "was closed" : "went quiet") + ").");
            s = new Session();
            session = s;
            final Session ns = s;
            main.post(new Runnable() { @Override public void run() { if (chat != null) chat.setSession(ns); } });
        }
        return s;
    }

    /** True while a conversation is open (follow-ups continue it). */
    boolean hasSession() { Session s = session; return s != null && !s.expired() && !s.msgs.isEmpty(); }

    void endSession() {
        Session s = session;
        if (s != null) s.ended = true;
        session = null;
        AgentLog.add("Chat closed.");
        main.post(new Runnable() {
            @Override public void run() {
                if (chat != null) { chat.setQuestion(null); chat.setSession(null); chat.hide(); }
                if (voice != null) voice.onSessionEnded();
            }
        });
    }

    private void ensureChat() {
        if (chat != null || wm == null) return;
        chat = new ChatPanel(this, wm, new ChatPanel.Actions() {
            @Override public void onReply(String text, String how) { userMessage(text, how); }
            @Override public void onClose() { if (isRunning()) stopByUser(); endSession(); }
            @Override public void onGuideToggle() {
                Session s = session();
                s.guideOnly = !s.guideOnly;
                AgentLog.add("Guide mode " + (s.guideOnly ? "on" : "off"));
                Agent a = current;
                if (a != null && a.working()) a.post(s.guideOnly ? "(Guide mode is now on: show me where to tap with point_at instead of tapping.)"
                        : "(Guide mode is now off: you can tap for me again.)");
            }
        });
        guide = new GuideOverlay(this, wm, brandFont(false));
        // Made during a screenshot: it starts hidden like the dot (the controller applies the current state).
        overlays.attach(voice, chat, guide);
        chat.setSession(session);
    }

    /** Called on the main thread by the voice dot when it moves or appears. */
    void dotDragging(boolean d) { if (chat != null) chat.setDragging(d); }
    void dotMoved(android.graphics.Rect r) { lastDot = new android.graphics.Rect(r); overlays.setDotRect(r); ensureChat(); if (chat != null) { chat.setDotGone(false); chat.setDot(r); } }
    /** The dot went away: so does the bubble. */
    void dotGone() { overlays.setDotRect(null); main.post(new Runnable() { @Override public void run() { if (chat != null) chat.setDotGone(true); } }); }

    /** The words being spoken now (null when not listening, "" before the first words). */
    void clearChatNote() {
        main.post(new Runnable() { @Override public void run() { if (chat != null) chat.clearNote(); } });
    }

    void chatPlaceholder(final String text) {
        main.post(new Runnable() { @Override public void run() { ensureChat(); if (chat != null) chat.setPlaceholder(text); } });
    }

    void chatLive(final String words) {
        Runnable r = new Runnable() { @Override public void run() { ensureChat(); if (chat != null) chat.setLive(words); } };
        // Already on the main thread (the words come from the voice listener there): show them now rather than queue
        // them behind the next frames (Jan 1 trace: each queued hop waited up to 0.5 s behind drawing on the test phone).
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) r.run(); else main.post(r);
    }
    /** The final words of a spoken request, shown in place of the last live words. */
    void chatHandedOver(final String words) {
        main.post(new Runnable() { @Override public void run() { if (chat != null) chat.handedOver(words); } });
    }

    /** A short hint in the chat, cleared after ms. */
    void chatNote(final String text, final long ms) {
        main.post(new Runnable() {
            @Override public void run() {
                ensureChat();
                if (chat == null) return;
                chat.note(text, ms);   // the bubble keeps its time (it pauses while the dot is dragged)
            }
        });
    }

    /**
     * Called before an action that needs the phone. On a locked phone it shows Android's unlock prompt and waits
     * (up to 2 minutes) for the unlock. True once unlocked (or if it was never locked).
     */
    boolean awaitUnlock(Agent a) throws Agent.StopException {
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (km == null || !km.isKeyguardLocked()) return true;
        AgentLog.add("Waiting for the phone to be unlocked");
        setStatus("Unlock your phone to continue");
        if (!AssistActivity.askUnlock()) {
            // No Pilot screen over the lock screen to ask from: open a fresh one, which asks.
            try {
                startActivity(new Intent(this, AssistActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("unlock_only", true));
            } catch (Exception ignored) { }
        }
        long end = System.currentTimeMillis() + 120000, asked = System.currentTimeMillis();
        while (System.currentTimeMillis() < end) {
            a.checkStop();
            if (!km.isKeyguardLocked()) { AgentLog.add("Unlocked, carrying on"); sleep(400); return true; }
            if (System.currentTimeMillis() - asked > 1500 && AssistActivity.askUnlock()) asked = Long.MAX_VALUE / 2;
            sleep(250);
        }
        return false;
    }

    /** Side button: show the dot (for this chat, if it was hidden) and listen right away. */
    /** The side button (or "talk to pilot"): the dot listens. Off in Settings, the side button doesn't call Pilot. */
    void onAssist(boolean talkEntry) {
        if (!talkEntry && !Prefs.sideButton(this)) { AgentLog.add("Side button: off in settings, so I'm not listening"); return; }
        if (!Account.signedIn(this)) {
            AgentLog.add("TEST side button: not signed in, opening the app");
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        main.post(new Runnable() {
            @Override public void run() {
                if (wm == null) return;
                ensureChat();
                if (voice == null) voice = new VoiceDot(AgentService.this, wm);
                if (!voice.showing()) voice.showTemporarily();
                overlays.attach(voice, chat, guide);
                voice.startHandsFree();
            }
        });
    }

    /** True if Pilot is the phone's default digital assistant (the side button opens it). */
    static boolean isAssistant(android.content.Context c) {
        try {
            android.app.role.RoleManager rm = c.getSystemService(android.app.role.RoleManager.class);
            return rm != null && rm.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT);
        } catch (Exception e) { return false; }
    }


    private void refreshChat() { main.post(new Runnable() { @Override public void run() { if (chat != null) chat.refreshMessages(); } }); }

    /** Something the person typed, tapped or said in the chat: an answer or a note for the running task, or a follow-up. */
    void userMessage(String text, String how) {
        if (text == null || text.trim().isEmpty()) return;
        text = text.trim();
        Agent a = current;
        if (a != null && a.working()) {
            session().add(Session.Msg.USER, text, null);
            refreshChat();
            AgentLog.add("You (" + how + "): " + text);
            a.post(text);
            return;
        }
        startTask(text, "voice".equals(how) ? "voice" : "typed", false);
    }

    /** Safety net for the rule in the prompt: no em or en dashes in anything shown to the person. */
    static String plain(String s) {
        if (s == null) return null;
        return s.replaceAll("(\\d)\\s*[\u2013\u2014]\\s*(\\d)", "$1 to $2").replaceAll("\\s*[\u2014\u2013]\\s*", ", ").replaceAll(",\\s*,", ",").replaceAll("\\s+([,.])", "$1").trim();
    }

    void agentSays(String m) { session().add(Session.Msg.AGENT, plain(m), null); refreshChat(); }

    void askUser(String q, java.util.List<String> options) {
        java.util.List<String> clean = new java.util.ArrayList<>();
        if (options != null) for (String o : options) clean.add(plain(o));
        final Session.Msg m = session().add(Session.Msg.QUESTION, plain(q), clean);
        questionOpen = true;
        earsHold("q", q + (clean.isEmpty() ? "" : " (options: " + android.text.TextUtils.join(", ", clean) + ")"));
        main.post(new Runnable() { @Override public void run() { ensureChat(); if (chat != null) chat.setQuestion(m); listenForAnswer(); } });
    }

    /** A question or an Allow step is showing: the microphone opens by itself, so the answer is spoken, never tapped. */
    private void listenForAnswer() { if (voice != null) voice.listenForAnswer(); }

    void clearQuestion() { questionOpen = false; earsReleased(); main.post(new Runnable() { @Override public void run() { if (chat != null) chat.setQuestion(null); } }); }

    private volatile boolean questionOpen, allowOpen;
    /** A question or an Allow step is showing: a tap on the dot answers it instead of stopping the task. */
    boolean waitingOnUser() { return isRunning() && (questionOpen || allowOpen); }

    void showGuide(final android.graphics.Rect r, final String label, String explanation) {
        if (explanation != null && !explanation.isEmpty()) session().add(Session.Msg.GUIDE, plain(explanation), null);
        userActionAt = 0;
        main.post(new Runnable() {
            @Override public void run() { ensureChat(); if (guide != null) guide.point(r, label); if (chat != null) chat.refreshMessages(); }
        });
    }

    /** Moves the circle to the target's new place (the person scrolled), with no new message. */
    void moveGuide(final android.graphics.Rect r, final String label) {
        main.post(new Runnable() { @Override public void run() { if (guide != null) guide.point(r, label); } });
    }

    /**
     * Guide mode is waiting on the person: the bubble shows what to tap (not a working step) and the dot
     * stops spinning and pulses gently instead.
     */
    void yourTurn(final boolean on) {
        main.post(new Runnable() {
            @Override public void run() {
                if (chat != null) chat.setYourTurn(on);
                if (voice != null) voice.setYourTurn(on);
            }
        });
    }

    void clearGuide() { main.post(new Runnable() { @Override public void run() { if (guide != null) guide.clear(); } }); }

    /** What the person did in another app since that time (tapped, scrolled, typed, a new screen), or null. */
    String userActionSince(long t) { return userActionAt > t ? userActionWhat : null; }

    // ---------------------------------------------------------------- task control

    public boolean isRunning() { Agent a = current; return a != null && a.working(); }
    Agent current() { Agent a = current; return a != null && a.working() ? a : null; }

    /** Messages that reached a run just as it ended: the first starts a new request, the rest go to it. */
    void lateMessages(final java.util.List<String> texts) {
        main.post(new Runnable() { @Override public void run() {
            // They are in the chat already (shown when they were said), so they aren't added a second time.
            for (String t : texts) {
                AgentLog.add("Picked up a late message: " + t);
                if (isRunning()) { Agent a = current; if (a != null) a.post(t); }
                else startTask(t, "voice", false, true);
            }
        } });
    }

    /** stillSpeaking: early start, while the person holds the dot; their words come in with Agent.updateSpeech. */
    synchronized void startTask(String goal, String source, boolean stillSpeaking) { startTask(goal, source, stillSpeaking, false); }

    /** inChat: the words are in the chat already (a late message), so they aren't shown twice. */
    synchronized void startTask(String goal, String source, boolean stillSpeaking, boolean inChat) {
        if (!Account.signedIn(this)) {
            // Signing up comes first (his ask): no tasks without an account.
            AgentLog.add("TEST task refused: not signed in");
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        if (isRunning()) {
            // A new message while a task runs goes to that task, so it isn't lost.
            userMessage(goal, source);
            return;
        }
        userStopped = false;
        Session s = session();
        if (!stillSpeaking && !inChat) s.add(Session.Msg.USER, goal, null);
        current = new Agent(this, s, goal, Prefs.modelId(this), Prefs.fast(this), source, stillSpeaking);
        main.post(new Runnable() {
            @Override public void run() {
                ensureChat();
                if (chat != null) { chat.setSession(session); chat.setStatus("Starting…", true); }
                if (voice != null) voice.onTaskRunning(true);
            }
        });
        current.start();
    }

    /** Early start: begins the task from the words so far. Returns the run, or null if it couldn't start. */
    Agent startEarly(String words) {
        if (isRunning() || !Server.configured(this)) return null;
        AgentLog.add("Early start from: " + words);
        startTask(words, "voice", true);
        return current();
    }

    /** Early start: the person let go; their final words go to the run, and into the chat. */
    void earlyFinal(Agent a, String text) {
        if (text == null || text.trim().isEmpty()) { userStopped = true; AgentLog.add("Early start dropped: nothing more was said"); a.speechFinal(""); a.requestStop(); return; }
        if (text != null && !text.trim().isEmpty()) {
            session().add(Session.Msg.USER, text.trim(), null);
            refreshChat();
            AgentLog.add("You said: " + text.trim());
        }
        a.speechFinal(text);
    }

    private volatile boolean userStopped = false;

    public void stopTask(String why) {
        Agent a = current;
        if (a != null && a.isAlive()) {
            a.requestStop();
            AgentLog.add("Stopping: " + why);
        }
    }

    /**
     * The person tapped the dot to stop. They see "stopped. tap me again if you need me." at once; the run is broken off behind it (the request in
     * flight is cancelled and no further action is taken).
     */
    /** Test hook: shows the face in one look (idle, listening, working, done) without a task. */
    void testGlance(final boolean glance) {
        main.post(new Runnable() { @Override public void run() { if (voice != null) voice.testGlance(glance); } });
    }

    /** Rotation, fold or unfold, a new screen size: the dot keeps its side and height, and pilot's glances follow. */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        main.postDelayed(new Runnable() { @Override public void run() { if (voice != null) voice.onScreenChanged(); } }, 300);
    }

    void testFaceLook(final String look) {
        main.post(new Runnable() { @Override public void run() { if (voice != null) voice.testLook(look); } });
    }

    /** What the bubble says when a task was stopped (his words, after v0.9). */
    static final String STOPPED = "stopped. tap me again if you need me.";

    void stopByUser() {
        if (!isRunning()) return;
        userStopped = true;
        stopTask("you tapped the dot.");
        session().add(Session.Msg.AGENT, STOPPED, null);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST stop message: " + STOPPED);
        main.post(new Runnable() {
            @Override public void run() {
                if (guide != null) guide.clear();
                if (chat != null) { chat.setQuestion(null); chat.setStatus(null, false); }
                if (voice != null) voice.onTaskRunning(false);
            }
        });
    }

    void onAgentFinished(String raw, final boolean ok, boolean stopped) {
        final String message = plain(raw);
        earsNote((stopped ? "The task was stopped: " : ok ? "Pilot finished the task and told the user: " : "Pilot couldn't finish and told the user: ") + message);
        earsQuiet();
        AssistActivity.release();   // called up on the lock screen: done with it
        if (!userStopped && !(stopped && message.startsWith("Stopped"))) session().add(Session.Msg.AGENT, message, null);
        else if (!userStopped) session().add(Session.Msg.AGENT, STOPPED, null);
        final boolean well = ok && !stopped && !userStopped;
        main.post(new Runnable() {
            @Override public void run() {
                if (voice != null) { voice.onTaskRunning(false); if (well) voice.onTaskDone(); }
                if (chat != null) { chat.setQuestion(null); chat.setStatus(null, false); }
            }
        });
        main.postDelayed(new Runnable() {
            @Override public void run() { if (!isRunning() && !hasSession() && voice != null) voice.onSessionEnded(); }
        }, Session.IDLE_MS + 2000);
    }

    // ---------------------------------------------------------------- status (shown in the chat)

    /** Inter at a weight (the design's 450 for the bubble, 520 for the island), made once per weight. */
    private final java.util.Map<Integer, android.graphics.Typeface> fonts = new java.util.HashMap<Integer, android.graphics.Typeface>();
    android.graphics.Typeface brandFont(boolean bold) { return brandFont(bold ? 600 : 450); }
    synchronized android.graphics.Typeface brandFont(int weight) {
        android.graphics.Typeface t = fonts.get(weight);
        if (t != null) return t;
        try {
            t = new android.graphics.Typeface.Builder(getAssets(), "fonts/inter.ttf")
                    .setFontVariationSettings("'wght' " + weight + ", 'opsz' 16").setWeight(weight).build();
        } catch (Exception e) { t = null; }
        if (t == null) t = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, weight, false);
        fonts.put(weight, t);
        return t;
    }

    /** While running: what the agent is doing. Otherwise: a short message in the chat (e.g. a setup problem). */
    public void showPanel(final String text, final boolean running) {
        main.post(new Runnable() {
            @Override public void run() {
                if (running && userStopped) return;
                ensureChat();
                if (chat == null) return;
                if (running) chat.setStatus(text, true);
                else { session().add(Session.Msg.AGENT, text, null); chat.setStatus(null, false); chat.refreshMessages(); }
            }
        });
    }

    public void setStatus(String text) {
        if (isRunning()) showPanel(plain(text), true);
    }

    /** Tests: every 100 ms, log any moment the bubble is on screen while the dot is hidden (it should never happen). */
    private long aloneSince = 0;
    private final Runnable aloneCheck = new Runnable() {
        @Override public void run() {
            if (Tests.autoConfirm == null) { main.postDelayed(this, 1000); return; }
            boolean alone = chat != null && voice != null && chat.onScreen() && voice.hiddenNow();
            long now = System.currentTimeMillis();
            if (alone && aloneSince == 0) aloneSince = now;
            if (!alone && aloneSince != 0) {
                long ms = now - aloneSince; aloneSince = 0;
                if (ms >= 150) android.util.Log.i("PhoneAgent", "TEST bubble shown without the dot for " + ms + " ms");
            }
            main.postDelayed(this, 100);
        }
    };

    /** Asks the person to allow a step, in the bubble by the dot. True only if they press Allow within 90 seconds. */
    boolean askConfirm(final String question) {
        String auto = Tests.autoConfirm;
        if (auto != null && !"ask".equals(auto)) { AgentLog.add("TEST auto-answer: " + auto); return "allow".equals(auto); }
        final CountDownLatch answered = new CountDownLatch(1);
        final AtomicBoolean allowed = new AtomicBoolean(false);
        final String text = plain(question);
        main.post(new Runnable() {
            @Override public void run() {
                if (chat == null) { answered.countDown(); return; }
                chat.setAllow(text,
                        new Runnable() { @Override public void run() { allowed.set(true); answered.countDown(); } },
                        new Runnable() { @Override public void run() { allowed.set(false); answered.countDown(); } });
                listenForAnswer();
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST allow asked, listening for yes or no");
            }
        });
        Agent a = current;
        long end = System.currentTimeMillis() + 90000;
        earsHold("a", text);
        allowOpen = true;
        try {
            while (System.currentTimeMillis() < end) {
                if (await(answered, 300)) break;
                if (a != null && a.stopRequested()) break;
                // The ears heard the answer and judged it (in any language): yes only for a clear yes to this step.
                int v = allowVoice.getAndSet(-1);
                if (v >= 0) { allowed.set(v == 1); AgentLog.add("You answered the Allow step by voice: " + (v == 1 ? "yes" : "no")); break; }
                // Without the ears, the spoken words are read by an AI with the question (no word list).
                String said = a == null ? null : a.takeAllowAnswer();
                if (said != null) { allowed.set(YesNo.yes(this, text, said)); break; }
            }
        } finally { allowOpen = false; earsReleased(); }
        main.post(new Runnable() { @Override public void run() { if (chat != null) chat.setAllow(null, null, null); } });
        return allowed.get();
    }

    // ---------------------------------------------------------------- screen and actions (ScreenReader, PhoneActions)

    final ScreenReader reader = new ScreenReader(this);
    final PhoneActions phone = new PhoneActions(this);
    static final String[] SETTINGS_PAGES = PhoneActions.SETTINGS_PAGES;

    void waitForIdle(long maxMs) { reader.waitForIdle(maxMs); }
    void waitForIdle(long maxMs, long quietMs) { reader.waitForIdle(maxMs, quietMs); }
    ScreenState capture(boolean withScreenshot) { return reader.capture(withScreenshot); }
    boolean gesture(Path path, long durationMs) { return phone.gesture(path, durationMs); }
    boolean tapScreen(int x, int y) { return phone.tapScreen(x, y); }
    void tapRing(final int x, final int y) { phone.tapRing(x, y); }
    boolean longPressScreen(int x, int y) { return phone.longPressScreen(x, y); }
    boolean swipeScreen(int x1, int y1, int x2, int y2, long ms) { return phone.swipeScreen(x1, y1, x2, y2, ms); }
    boolean setText(AccessibilityNodeInfo node, String text) { return phone.setText(node, text); }
    boolean pressEnter(AccessibilityNodeInfo node) { return phone.pressEnter(node); }
    int imeAction() { return phone.imeAction(); }
    AccessibilityNodeInfo focusedInput() { return phone.focusedInput(); }
    boolean globalKey(String key) { return phone.globalKey(key); }
    List<String[]> launcherApps() { return phone.launcherApps(); }
    String openApp(String name) { return phone.openApp(name); }
    static int distance(String a, String b) { return PhoneActions.distance(a, b); }
    String foregroundPackage() { return phone.foregroundPackage(); }
    void waitForOpen(String fromPkg, long maxMs) { phone.waitForOpen(fromPkg, maxMs); }
    boolean waitForChange(long maxMs, Agent a) throws Agent.StopException { return phone.waitForChange(maxMs, a); }
    String setAlarm(int hour, int minute, String label) { return phone.setAlarm(hour, minute, label); }
    String setTimer(int seconds, String label) { return phone.setTimer(seconds, label); }
    String openSettings(String page) { return phone.openSettings(page); }
    String openUrl(String url) { return phone.openUrl(url); }

    // ---------------------------------------------------------------- the ears (v0.11)

    /**
     * Pilot's ears: one voice AI that hears everything the mic hears while Pilot listens and says what the person
     * wants (request), their answer to a held step or question (answer), stop, or that it wasn't said to Pilot. Opened
     * when listening starts, kept 60 s after it stops (for follow-ups and answers), then closed. Null or down: Pilot
     * goes on with the running words alone, as before.
     */
    private Ears ears;
    private int earsQuestion;   // numbers for the held steps and questions the ears are told about
    private volatile String earsHeld;   // the id of the held step or question the ears' answer is for
    private final java.util.concurrent.atomic.AtomicInteger allowVoice = new java.util.concurrent.atomic.AtomicInteger(-1);
    private final Runnable earsIdle = new Runnable() { @Override public void run() {
        Ears e = ears;
        if (e != null && !isRunning() && (voice == null || !voice.listeningNow())) { ears = null; e.end(); AgentLog.add("Ears: closed (quiet for five minutes)"); }
        else if (e != null) main.postDelayed(this, EARS_KEEP_MS);
    } };

    /** The ears setting changed (tests): ears that are open close at once when turned off. */
    void earsSettingChanged() { if (!Prefs.ears(this)) { Ears e = ears; ears = null; if (e != null) { e.end(); AgentLog.add("Ears: turned off"); } } }

    private long lastDeafRefreshAt;
    /** A fresh ears session, at most once in 30 s (a session that stays deaf mustn't be replaced over and over). */
    void earsRefresh(String why) {
        long now = System.currentTimeMillis();
        if (now - lastDeafRefreshAt < 30000) return;
        lastDeafRefreshAt = now;
        Ears e = ears; if (e != null) e.refresh(why);
    }

    boolean earsHeardSince(long t) { Ears e = ears; return e != null && e.heardSince(t); }

    boolean earsUp() { Ears e = ears; return e != null && e.up(); }

    /** Listening starts: the ears open if they aren't open (Prefs: on unless a test turns them off). */
    void earsListen(String openApp) {
        main.removeCallbacks(earsIdle);
        if (!Prefs.ears(this) || !Server.configured(this)) return;
        if (ears == null || !ears.up()) {
            StringBuilder apps = new StringBuilder();
            try { for (String[] a : launcherApps()) { if (apps.length() > 0) apps.append(", "); apps.append(a[0]); } } catch (Exception ignored) { }
            ears = new Ears(this, earsSink, new java.util.function.Supplier<java.util.List<String>>() {
                @Override public java.util.List<String> get() { return earsRecord(); }
            });
            ears.open(apps.toString(), openApp);
        }
    }

    /** Listening stopped: the ears stay a minute for follow-ups and answers, then close. */
    /** The ears stay this long after listening stops, fed with quiet: a new session misses words in its first second
     *  or so, so the next tap within these minutes finds them already hearing (like the warm voice connection). */
    private static final long EARS_KEEP_MS = 5 * 60000;
    void earsQuiet() { main.removeCallbacks(earsIdle); main.postDelayed(earsIdle, EARS_KEEP_MS); }

    void earsFeed(byte[] pcm, int n, boolean loud) { Ears e = ears; if (e != null) e.feed(pcm, n, loud); }

    /** Something the ears should know (what the hands did, what's held, what's done). Any thread. */
    void earsNote(String text) { Ears e = ears; if (e != null && text != null && !text.isEmpty()) e.note(text); }

    /** What a new ears session is filled in with: the request and what has happened since. */
    private java.util.List<String> earsRecord() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        Session s = session;
        if (s != null) for (String l : s.recentActions(8)) out.add(l);
        String h = earsHeld, ht = earsHeldText;
        if (ht != null) out.add(ht);
        if (h != null) out.add("Still waiting for the user's answer to " + h + ".");
        return out;
    }

    private final Ears.Sink earsSink = new Ears.Sink() {
        @Override public void onRequest(Ears e, final String goal, final String said, final String kind, double sure) {
            main.post(new Runnable() { @Override public void run() { if (voice != null) voice.earsRequest(goal, said, kind); } });
        }
        @Override public void onAnswer(Ears e, String to, boolean yes, final String said) {
            if (allowOpen) { allowVoice.set(yes ? 1 : 0); AgentLog.add("Ears: the user " + (yes ? "agreed" : "said no") + " (" + said + ")"); return; }
            Agent a = current;
            if (questionOpen && a != null) { a.post(said); return; }
            // No question is open any more: it is what they said, as a request or a follow-up.
            main.post(new Runnable() { @Override public void run() { if (voice != null) voice.earsRequest(said, said, "add"); } });
        }
        @Override public void onStop(Ears e, String said) {
            main.post(new Runnable() { @Override public void run() {
                AgentLog.add("Ears: stop");
                if (voice != null) voice.earsHeard();
                if (isRunning()) stopByUser();
            } });
        }
        @Override public void onNotForMe(Ears e, final String heard) {
            main.post(new Runnable() { @Override public void run() { if (voice != null) voice.earsNotForMe(heard); } });
        }
        @Override public void onSay(Ears e, final String text) {
            if (text == null || text.trim().isEmpty()) return;
            chatNote(text, 6000);
        }
        @Override public void onLost(Ears e, String why) {
            AgentLog.add("Ears: lost (" + why + "); going on with the running words");
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears lost: " + why);
            main.post(new Runnable() { @Override public void run() { if (voice != null) voice.earsLost(); } });
            earsComeBack(e);
        }
    };

    /** The ears were lost (often the connection): once the phone is online again, and Pilot is still listening or
     *  working, they open again, so the rest of the talk is heard by them, not the running words alone. */
    private final java.util.ArrayDeque<Long> earsComebacks = new java.util.ArrayDeque<Long>();
    private void earsComeBack(final Ears lostOne) {
        // A server that keeps failing (not the connection) mustn't be reopened over and over: 3 tries in 5 minutes.
        long now = System.currentTimeMillis();
        synchronized (earsComebacks) {
            while (!earsComebacks.isEmpty() && now - earsComebacks.peekFirst() > 300000) earsComebacks.pollFirst();
            if (earsComebacks.size() >= 3) { AgentLog.add("Ears: lost again; staying with the running words for now"); return; }
            earsComebacks.addLast(now);
        }
        new Thread("pa-ears-back") { @Override public void run() {
            long end = System.currentTimeMillis() + 120000;
            AgentService.sleep(2000);
            while (System.currentTimeMillis() < end) {
                if (ears != lostOne) return;   // something else replaced or closed them
                boolean online = Net.online(AgentService.this);
                if (online) {
                    main.post(new Runnable() { @Override public void run() {
                        if (ears != lostOne || !(isRunning() || (voice != null && voice.listeningNow()))) return;
                        ears = null;
                        AgentLog.add("Ears: online again, opening them again");
                        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears back after a lost connection");
                        earsListen(null);
                    } });
                    return;
                }
                AgentService.sleep(1000);
            }
        } }.start();
    }

    /** A held step or a question is showing: the ears are told, so the person's answer comes back with its id. */
    String earsHold(String kind, String text) {
        String id = kind + (++earsQuestion);
        earsHeld = id;
        allowVoice.set(-1);
        String line = ("a".equals(kind) ? "Pilot is holding this step for the user's yes, id " : "Pilot asked the user, id ") + id + ": " + text;
        earsHeldText = line;
        earsNote(line);
        Ears e = ears; if (e != null) e.refresh("held " + id);
        return id;
    }
    void earsReleased() { earsHeld = null; earsHeldText = null; }
    private volatile String earsHeldText;

    // ---------------------------------------------------------------- payment apps

    private volatile boolean steppingAside;

    /** After Pilot is turned on: the payment app may be on screen before Android hands over the window list. */
    private void lookAgainForPayment(final int look) {
        final long[] waits = {50, 150, 400, 1000, 2500};
        if (look > waits.length) return;
        main.postDelayed(new Runnable() { @Override public void run() {
            if (instance != AgentService.this || steppingAside) return;
            String pay = paymentAppOnScreen();
            if (pay != null) { stepAsideFor(pay, "on screen soon after turned on, look " + look); return; }
            lookAgainForPayment(look + 1);
        } }, waits[look - 1]);
    }

    /** A payment app in any app window on screen (split screen and pop-up view count), or null. Reads only each window's app name. */
    private String paymentAppOnScreen() {
        if (!Prefs.offForPayments(this)) return null;
        try {
            // The window in front first: it is known before the full list is.
            AccessibilityNodeInfo front = getRootInActiveWindow();
            CharSequence fp = front == null ? null : front.getPackageName();
            if (fp != null && PaymentApps.blocksAccessibility(fp.toString())) return fp.toString();
        } catch (Exception ignored) { }
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                CharSequence p = r == null ? null : r.getPackageName();
                if (p != null && PaymentApps.blocksAccessibility(p.toString())) return p.toString();
            }
        } catch (Exception ignored) { }
        return null;
    }

    /**
     * Each time Pilot turns itself off for a payment app, a short record goes to Pilot's traces, with no task needed:
     * which app, what Pilot noticed, and how long from noticing to off. Before this, nothing reached the traces when a
     * payment app was opened by hand (the Fold's case on Jan 1 couldn't be read). Best effort, in the background.
     */
    private void traceStepAside(final String pkg, final String why, final long noticed) {
        final long offMs = System.currentTimeMillis() - noticed;
        final android.content.Context c = getApplicationContext();
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST pay trace: " + PaymentApps.name(pkg) + ", " + why + ", off in " + offMs + " ms");
        new Thread(new Runnable() { @Override public void run() {
            try {
                Route route = new Route(c);
                long now = System.currentTimeMillis();
                org.json.JSONObject b = new org.json.JSONObject()
                        .put("run_id", Server.newRunId()).put("task", "turned off for " + PaymentApps.name(pkg))
                        .put("source", "payment app").put("outcome", "stepped_aside").put("failed", false).put("steps", 0)
                        .put("result", "Pilot turned itself off so " + PaymentApps.name(pkg) + " can take a payment (" + why + "), "
                                + offMs + " ms from noticing to off.")
                        .put("started_at", noticed).put("ended_at", now).put("model", "").put("app_version", BuildInfo.VERSION)
                        .put("session_id", "").put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
                        .put("android", android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
                        .put("log", "Turning Pilot off so " + PaymentApps.name(pkg) + " can take your payment (" + why + "); off "
                                + offMs + " ms after it was noticed.");
                Http.send("POST", Server.base(c) + "/api/v1/trace", route.auth(), b.toString(), 20000, true);
            } catch (Exception ignored) { }
        } }, "pilot-pay-trace").start();
    }

    private void sayTurnedOff(final String name) {
        final android.content.Context app = getApplicationContext();
        Runnable r = new Runnable() { @Override public void run() {
            android.widget.Toast.makeText(app, Style.low("I turned myself off so " + name
                    + " can take your payment. Turn me back on with your accessibility shortcut, or in my app."), android.widget.Toast.LENGTH_LONG).show();
        } };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else main.post(r);
        // Android drops the toast when Pilot isn't the app in front (most of the time here), so a notice goes out too.
        Prefs.setSteppedAside(app, true);
        Notice.paymentOff(app, name);
    }

    /**
     * UPI apps such as Google Pay refuse to take a payment while an app like Pilot has accessibility turned on.
     * Pilot doesn't try to hide from that check: it turns its own service off, so the payment goes through, and says
     * how to turn it back on (the accessibility shortcut, if they set one up, is one press). It turns off in the
     * same call that saw the app: the app may look for Pilot as soon as it opens.
     */
    private void stepAsideFor(String pkg, String why) {
        synchronized (this) { if (steppingAside) return; steppingAside = true; }
        final long noticed = System.currentTimeMillis();
        AgentLog.add("Turning Pilot off so " + PaymentApps.name(pkg) + " can take your payment (" + why + ")");
        disableSelf();
        traceStepAside(pkg, why, noticed);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST pay disableSelf returned");
        sayTurnedOff(PaymentApps.name(pkg));
        stopByUser();
    }

    /**
     * Pilot itself is asked to open a payment app: it is off before that app can look. The app is started and, in
     * the same call, Pilot turns itself off (the start has to come first: once off, Android may not let Pilot
     * open anything).
     */
    String openPaymentApp(String pkg, String label, Intent launch) {
        synchronized (this) { if (steppingAside) return "Pilot is turning itself off for a payment app."; steppingAside = true; }
        final long noticed = System.currentTimeMillis();
        AgentLog.add("Opening " + label + " and turning Pilot off first so it can take your payment");
        try { startActivity(launch); }
        catch (Exception e) { steppingAside = false; return "Could not open " + label + ": " + e.getMessage(); }
        disableSelf();
        traceStepAside(pkg, "asked to open it", noticed);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST pay disableSelf returned");
        sayTurnedOff(PaymentApps.name(pkg));
        stopByUser();
        return "Opened " + label + ". Pilot has turned itself off so " + label + " can take the payment, and can do nothing more until they turn it back on.";
    }

    // ---------------------------------------------------------------- helpers

    static boolean await(CountDownLatch l, long ms) {
        try { return l.await(ms, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { return false; }
    }

    static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
