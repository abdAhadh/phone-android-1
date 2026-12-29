package app.phoneagent;

/**
 * The voice dot's states and what a tap does in each. Plain Java, so the rules have unit tests.
 *   state: IDLE (plane), LISTENING (mic open), THINKING (stopped listening, the last words are coming), WORKING (task
 *   running, mic closed)
 *   mode while listening: TAP (a tap turns listening on; it stays on, acting on each request mid-sentence, until the
 *   next tap), SIDE (side button or an answer: ends after a pause)
 * Holding the dot only drags it: it never starts listening.
 */
final class VoiceRules {
    enum State { IDLE, LISTENING, THINKING, WORKING }
    enum Mode { NONE, TAP, SIDE }
    enum Tap { START_TAP_TALK, STOP_TAP_TALK, STOP_LISTENING, ANSWER, STOP_TASK, NOTHING }

    /** A short tap on the dot. waitingOnUser: a question or an Allow step is showing in the bubble. */
    static Tap onTap(State state, Mode mode, boolean waitingOnUser) {
        switch (state) {
            case LISTENING:
                // Tap to talk: the second tap stops listening and the task with it ("pause the agent").
                return mode == Mode.TAP ? Tap.STOP_TAP_TALK : Tap.STOP_LISTENING;
            case THINKING:
                return mode == Mode.TAP ? Tap.STOP_TAP_TALK : Tap.NOTHING;
            case WORKING:
                // Pilot is asking: a tap is how they answer by voice, not a Stop.
                return waitingOnUser ? Tap.ANSWER : Tap.STOP_TASK;
            default:
                return Tap.START_TAP_TALK;
        }
    }
}
