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

    @Test public void nextRequestStartsOnAWholeWord() {
        // His video: "search for trains to Palakkad" showed as "s to Palakkad".
        assertEquals("Search for trains to Palakkad", SegWords.after("Open MakeMyTrip. Search for trains to Palakkad", "Open MakeMyTrip."));
        assertEquals("to Palakkad tomorrow", SegWords.after("search for trains, to Palakkad tomorrow", "Search for trains."));
        assertEquals("and then book it", SegWords.after("trains to Palakkad and then book it", "trains to Pala"));
        assertEquals("", SegWords.after("open settings.", "Open settings"));
        assertEquals("set a timer", SegWords.after("set a timer", ""));
        // Revised so much that nothing matches: the same number of words in, never mid-word.
        assertEquals("go back", SegWords.after("uno dos go back", "one two"));
    }

    @Test public void everyShownWordIsLowercase() {
        assertEquals("pilot is hidden. open pilot", Style.low("Pilot is hidden. Open Pilot"));
        assertNull(Style.low(null));
    }

    @Test public void justSentWordsKeepTheFrame() {
        BubbleRule.State st = new BubbleRule.State();
        st.held = true;
        assertEquals(BubbleRule.Show.LIVE, BubbleRule.pick(st));
        st.working = true; st.hasStatus = true;
        assertEquals(BubbleRule.Show.STEP, BubbleRule.pick(st));
    }

    @Test public void sideButtonAnswers() {
        assertEquals(1, SideButton.yesNo("yes please"));
        assertEquals(1, SideButton.yesNo("Yeah, go ahead."));
        assertEquals(0, SideButton.yesNo("no, not now"));
        assertEquals(0, SideButton.yesNo("Skip it"));
        assertEquals(-1, SideButton.yesNo("open whatsapp"));
        assertEquals(-1, SideButton.yesNo(""));
    }

    @Test public void notesShowAsPoints() {
        java.util.List<MemorySummary.Point> p = MemorySummary.plain("## About the person\n- Mom is Ammi in contacts\n- Likes aisle seats\n\n## Notes on the app swiggy\n- usual order: masala dosa");
        assertEquals(3, p.size());
        assertEquals("Mom is Ammi in contacts", p.get(0).text);
        assertEquals("in swiggy", p.get(2).text);
        assertEquals("usual order: masala dosa", p.get(2).sub.get(0));
        assertNotNull(MemorySummary.parse("{\"points\":[{\"point\":\"you call your mom ammi\",\"sub\":[]}]}"));
        assertNull(MemorySummary.parse("not json"));
    }
}
