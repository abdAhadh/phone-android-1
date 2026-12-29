package app.phoneagent;

import static org.junit.Assert.*;
import org.junit.Test;

/** The v0.7.1 fixes found in the traces of 29 Dec, as plain checks. */
public class TraceFixesTest {
    @Test public void cutOffWordsWaitForMore() {
        assertTrue(VoiceDot.soundsUnfinished("Can you"));
        assertTrue(VoiceDot.soundsUnfinished("Now can you show me how I can read my"));
        assertTrue(VoiceDot.soundsUnfinished("search for flights from Bangalore to"));
        assertFalse(VoiceDot.soundsUnfinished("No, I meant the Play Store."));
        assertFalse(VoiceDot.soundsUnfinished("Um. Okay, close this."));
        assertFalse(VoiceDot.soundsUnfinished("open the clock"));
    }

    @Test public void questionsDuringATaskAreSpotted() {
        assertTrue(Agent.isQuestion("What happened?"));
        assertTrue(Agent.isQuestion("Why can't you change the date"));
        assertFalse(Agent.isQuestion("Go to Payments and Subscriptions."));
        assertFalse(Agent.isQuestion("Hmm?"));
    }

    @Test public void answerMustMatchTheScreen() {
        String tree = "[3] Fri, 31 Dec\n[4] IndiGo 6:35 AM ₹7,340\n";
        assertEquals("1 January", Agent.missingClaim("I've changed the date to 1 January.", tree));
        assertNull(Agent.missingClaim("The cheapest is IndiGo for ₹7,340 on 31 Dec.", tree));
        assertEquals("₹9,472", Agent.missingClaim("Fares from ₹9,472.", tree));
        assertNull(Agent.missingClaim("Dark theme is on.", tree));
        assertNull(Agent.missingClaim("Flights on 1st Jan", "[1] Jan 1, Fri"));
    }

    @Test public void islandKeepsWordsForTheSameStep() {
        assertTrue(BubbleRule.sameWords("Closing the account menu", "Closing account menu"));
        assertFalse(BubbleRule.sameWords("Opening Play Store settings", "Closing account menu"));
    }

    @Test public void routeRowsMatchWhenOnlyTheSummaryChanged() {
        assertTrue(Actions.sameLead("Screen timeout Not set", "Screen timeout After 10 minutes of inactivity"));
        assertFalse(Actions.sameLead("Screen timeout", "Screen saver"));
    }
}
