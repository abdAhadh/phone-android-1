package app.phoneagent;

import java.util.ArrayList;
import java.util.List;

/**
 * One ongoing conversation with Pilot. Follow-ups ("now send it to Rahul") continue the same AI
 * conversation, so the model still has the earlier requests, its actions and what it said. The session ends
 * after IDLE_MS without a task or a message, or when the person closes the chat.
 */
final class Session {
    static final long IDLE_MS = 5 * 60 * 1000;
    /**
     * Past 16 turns (each turn is the model's message and the answer to it, so 32 messages) the history is replaced by
     * a short written summary, to keep each step fast.
     */
    static final int MAX_TURNS = 32;

    static final class Msg {
        static final int USER = 0, AGENT = 1, QUESTION = 2, GUIDE = 3;
        final int kind;
        String text;
        final List<String> options;
        Msg(int kind, String text, List<String> options) {
            this.kind = kind;
            this.text = text;
            this.options = options == null ? new ArrayList<String>() : options;
        }
    }

    final String id;
    final List<Msg> msgs = new ArrayList<Msg>();
    /** The AI conversation that follow-ups continue. Null until the first task, or after a reset. */
    Brain brain;
    String brainModel;
    /** The finish call of the last task, still to be answered when the next request comes. */
    Brain.Turn pendingFinish;
    /** What to tell the model about that call when the next request comes; null means it was shown to the user. */
    String pendingPrefix;
    /** Lines of what happened, for the summary when the history gets long. */
    final List<String> actions = new ArrayList<String>();
    boolean guideOnly;
    int tasks;
    /** The clock, swappable in unit tests. */
    interface Clock { long now(); }
    private final Clock clock;
    long lastActive;
    boolean ended;
    /** A task is running: the chat never goes quiet in the middle of one, however long it takes. */
    private boolean busy;

    Session() { this(new Clock() { @Override public long now() { return System.currentTimeMillis(); } }); }
    Session(Clock clock) { this.clock = clock; this.id = Server.newRunId(); lastActive = clock.now(); }

    synchronized void touch() { lastActive = clock.now(); }
    /** Called when a task starts and ends; each step also counts as activity (see touch). */
    synchronized void setBusy(boolean b) { busy = b; lastActive = clock.now(); }

    synchronized boolean expired() { return ended || (!busy && clock.now() - lastActive > IDLE_MS); }

    synchronized Msg add(int kind, String text, List<String> options) {
        Msg m = new Msg(kind, text, options);
        msgs.add(m);
        while (msgs.size() > 40) msgs.remove(0);
        touch();
        return m;
    }

    synchronized List<Msg> snapshot() { return new ArrayList<Msg>(msgs); }

    /** The last n action lines (requests, steps and their results), oldest first. */
    synchronized List<String> recentActions(int n) {
        return new ArrayList<String>(actions.subList(Math.max(0, actions.size() - n), actions.size()));
    }

    synchronized void action(String line) {
        actions.add(line);
        while (actions.size() > 60) actions.remove(0);
    }

    /** A written account of the session so far, used when the AI history is reset. */
    synchronized String summary() {
        StringBuilder sb = new StringBuilder("Earlier in this conversation:\n");
        for (Msg m : msgs) {
            String who = m.kind == Msg.USER ? "User" : "You";
            sb.append("- ").append(who).append(": ").append(m.text.replace('\n', ' ')).append('\n');
        }
        int from = Math.max(0, actions.size() - 15);
        if (from < actions.size()) {
            sb.append("Your last actions:\n");
            for (int i = from; i < actions.size(); i++) sb.append("- ").append(actions.get(i)).append('\n');
        }
        return sb.toString();
    }
}
