package app.phoneagent;

/**
 * When Pilot acts on words while the person is still talking (his ask, Dec 31: "it should immediately start working
 * as soon as I speak, before I finish my sentence and as soon as the agent understands the intent"). Plain Java, so
 * the rules have unit tests. There are no keyword shortcuts here: the AI decides what the words mean; these rules
 * only say when to show it the words again and when a spoken request is over.
 */
final class SpeechRules {
    private SpeechRules() {}

    /** The run starts on the first two words: the AI looks at once, and again on each new word, until it is clear. */
    static final int START_WORDS = 2;
    static boolean startNow(String words) { return words(words) >= START_WORDS; }

    /** New words settle this long before the AI looks again (several words that come together go in one look). */
    static final long SETTLE_MS = 150, SETTLE_CAP_MS = 450;

    /**
     * The AI asked to wait for more words: true once there are new words (more than it saw) that have settled, or
     * that came SETTLE_CAP_MS ago while more keep coming. v0.9 waited for three more words, which held a request for
     * 20 s when only two more came (Dec 31 trace).
     */
    static boolean lookAgain(String seen, String now, long msSinceChange, long msSinceFirstNew) {
        if (norm(now).equals(norm(seen)) || words(now) == 0) return false;
        return msSinceChange >= SETTLE_MS || msSinceFirstNew >= SETTLE_CAP_MS;
    }

    // ---- the end of a spoken request (tap to talk carries on listening for the next one)

    /** Quiet after loud speech ends a request after this long (longer when the words sound unfinished). */
    static final long QUIET_MS = 1400, QUIET_UNFINISHED_MS = 2400;
    /**
     * Words that haven't changed this long also end it, whatever the loudness (a quiet voice never passed the
     * loudness bar, and steady room noise never went quiet: 3 of 4 runs on Dec 31 never ended).
     */
    static final long STILL_MS = 1800, STILL_UNFINISHED_MS = 3000;
    static final long WORDS_STILL_FOR_QUIET_MS = 700;
    /**
     * Words that end a sentence ("...at 7:00.") and don't sound cut off end it sooner. The transcriber adds the full
     * stop only once the voice pauses, and the loudness rule still needs the voice to have gone quiet, so a mid-sentence
     * full stop ("tomorrow morning." then "at") doesn't end it (Jan 1: the alarm request ended 2.1 s after its last word).
     */
    static final long QUIET_DONE_MS = 1000, WORDS_STILL_DONE_MS = 450;

    /** Why the request is over now, or null if it isn't. */
    static String ended(String words, boolean unfinished, boolean heardLoud, long msSinceLoud, long msSinceWordsChanged) {
        // Quiet only counts once the words have also stopped coming (new words mean they are still talking).
        boolean sentenceDone = !unfinished && words != null && words.trim().matches("(?s).*[.?!]$");
        if (heardLoud && msSinceLoud > (unfinished ? QUIET_UNFINISHED_MS : sentenceDone ? QUIET_DONE_MS : QUIET_MS) && words(words) > 0
                && msSinceWordsChanged > (sentenceDone ? WORDS_STILL_DONE_MS : WORDS_STILL_FOR_QUIET_MS)) return "quiet after speech";
        if (words(words) > 0 && msSinceWordsChanged > (unfinished ? STILL_UNFINISHED_MS : STILL_MS)) return "words stayed the same";
        return null;
    }

    /**
     * The room's level for the loudness rule. Quiet pieces teach it quickly; loud pieces raise it slowly, so steady
     * noise (a fan, a cafe) is learnt within about 10 s while a few seconds of speech hardly move it.
     */
    static int noiseFloor(int floor, int peak, int bar) {
        // Only pieces near the room's level teach it quickly. Soft parts of speech (above the room, below the bar)
        // used to as well: in a long sentence with no pause the floor climbed until the bar passed the speech itself
        // and it counted as quiet, which cut the request off at "...an alarm for" (Dec 31, the mid-sentence clip).
        if (peak <= floor * 3 / 2) return Math.max(200, floor + (peak - floor) / 10);
        if (peak <= bar) return Math.max(200, floor + (peak - floor) / 200);
        return Math.max(200, floor + Math.max(1, (peak - floor) / 400));
    }

    /** The loudness bar: well above the room, but never above half the loudest speech heard. */
    static int bar(int floor, int loudest) {
        int b = Math.max(1800, floor * 3);
        return loudest > 0 ? Math.max(1800, Math.min(b, loudest / 2)) : b;
    }

    static boolean same(String a, String b) { return norm(a).equals(norm(b)); }

    static int words(String s) { s = s == null ? "" : s.trim(); return s.isEmpty() ? 0 : s.split("\\s+").length; }
    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ").replaceAll("\\s+", " ").trim();
    }
}
