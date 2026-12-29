package app.phoneagent;

import static org.junit.Assert.assertEquals;

import org.junit.Test;
import app.phoneagent.VoiceRules.Mode;
import app.phoneagent.VoiceRules.State;
import app.phoneagent.VoiceRules.Tap;

public class VoiceRulesTest {
    @Test public void tapStartsAndStopsTapToTalk() {
        assertEquals(Tap.START_TAP_TALK, VoiceRules.onTap(State.IDLE, Mode.NONE, false));
        assertEquals(Tap.STOP_TAP_TALK, VoiceRules.onTap(State.LISTENING, Mode.TAP, false));
    }

    @Test public void tapDuringAQuestionAnswersItInsteadOfStopping() {
        assertEquals(Tap.ANSWER, VoiceRules.onTap(State.WORKING, Mode.NONE, true));
        assertEquals(Tap.STOP_TASK, VoiceRules.onTap(State.WORKING, Mode.NONE, false));
    }

    @Test public void tapWhileThinkingCountsInTapToTalk() {
        assertEquals(Tap.STOP_TAP_TALK, VoiceRules.onTap(State.THINKING, Mode.TAP, false));
        assertEquals(Tap.NOTHING, VoiceRules.onTap(State.THINKING, Mode.SIDE, false));
    }

    @Test public void sideButtonListeningStopsOnATap() {
        assertEquals(Tap.STOP_LISTENING, VoiceRules.onTap(State.LISTENING, Mode.SIDE, false));
    }
}
