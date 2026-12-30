package app.phoneagent;

/**
 * What the one bubble beside the dot shows: exactly one thing, picked here and nowhere else. Plain Java, so the
 * rules ("one thing at a time", "a tap shows only the greeting") have unit tests.
 */
final class BubbleRule {
    enum Show { NOTHING, LIVE, NOTE, ALLOW, QUESTION, STEP, REPLY }

    static final class State {
        boolean dotGone;       // the dot was dragged away: the bubble goes with it
        boolean listening;     // live words, or the greeting while nothing is said yet
        boolean note;          // a short hint
        boolean allow;         // an Allow step
        boolean question;      // a question with answers
        boolean working;       // a step is running
        boolean hasStatus;
        boolean replyWaiting;  // a reply or guide line came in and hasn't been shown and closed yet
        boolean held;          // words just handed over, before the task shows its first step
    }

    static Show pick(State s) {
        if (s.dotGone) return Show.NOTHING;
        // A question or an Allow step stays up while they answer by voice: their words show under it.
        if (s.allow) return Show.ALLOW;
        if (s.question) return Show.QUESTION;
        if (s.listening) return Show.LIVE;
        if (s.held && !s.working) return Show.LIVE;
        if (s.note) return Show.NOTE;
        if (s.working && s.hasStatus) return Show.STEP;
        // An older reply never comes back by itself: only one that came in since the person last spoke.
        if (s.replyWaiting) return Show.REPLY;
        return Show.NOTHING;
    }

    /** "Closing the account menu" and "Closing account menu" are the same step: the words stay as they are. */
    static boolean sameWords(String a, String b) {
        if (a == null || b == null) return a == b;
        return key(a).equals(key(b));
    }
    private static String key(String s) {
        return s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ")
                .replaceAll("\\b(the|a|an|my|your|of|to)\\b", " ").replaceAll("\\s+", " ").trim();
    }

}
