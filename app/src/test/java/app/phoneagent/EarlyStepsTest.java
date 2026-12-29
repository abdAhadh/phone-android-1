package app.phoneagent;

import static org.junit.Assert.*;
import org.junit.Test;

/** An action chosen from partial words still runs when the person only adds another step. */
public class EarlyStepsTest {
    @Test public void addedStepKeepsTheChoice() {
        assertTrue(Agent.onlyAddsSteps("Open the Clock app and then start a timer for 3 minutes,",
                "Open the Clock app and then start a timer for 3 minutes, and after that open the display settings."));
        assertTrue(Agent.onlyAddsSteps("Open WhatsApp", "Open WhatsApp and then message Mom"));
    }
    @Test public void changedDetailsAskAgain() {
        assertFalse(Agent.onlyAddsSteps("start a timer for 3 minutes", "start a timer for 3 minutes 30 seconds"));
        assertFalse(Agent.onlyAddsSteps("text Mom hi", "text Mom hi I'll be late"));
        assertFalse(Agent.onlyAddsSteps("open the clock", "open the clock"));
        assertFalse(Agent.onlyAddsSteps("set an alarm", "turn off the alarm and then"));
    }
}
