package app.phoneagent;

import org.json.JSONObject;

/** One AI provider's side of the conversation. Keeps its own append-only history. */
interface Brain {
    /**
     * Screenshot pruning: only the newest screen keeps its picture. Every step uploads the whole conversation, so
     * old pictures made each step slower on a phone's connection; the model still sees older steps as text.
     */
    int KEEP_MAX = 1, KEEP_MIN = 1;

    final class Old {
        private Old() {}
        /** Shortens an old turn's text: keeps the action's outcome, drops the old screen listing. */
        static String trim(String t) {
            int i = t.indexOf("\n\nThe screen now:");
            if (i < 0) i = t.indexOf("\n\nThe current screen:");
            if (i < 0) return t;
            return t.substring(0, i) + "\n\n(Older screen removed to save space.)";
        }
    }

    final class Turn {
        String text = "";          // any text the model wrote
        String callId;             // provider's id for the tool call, may be null
        String name;               // tool name, null if no call
        JSONObject args = new JSONObject();
        boolean refused;           // the model declined; stop the task
        boolean truncated;         // output was cut off
    }

    /** Starts the conversation with the task and first screen. */
    void start(String text, String imageB64) throws Exception;

    /** Calls the API, appends the model's turn to the history and returns it. */
    Turn next() throws Exception;

    /** Answers the turn's tool call. */
    void answer(Turn t, String text, String imageB64, boolean isError) throws Exception;

    /** Adds a plain user message (and a screenshot, or null), e.g. when the model didn't call a tool. */
    void nudge(String text, String imageB64) throws Exception;

    /** Hands the conversation to the next request's run (a follow-up in the same chat). */
    void attach(Agent agent, Route route);

    /** How many turns the history holds. */
    int turns();

    /** A one-line usage summary for the log. */
    String usage();
}
