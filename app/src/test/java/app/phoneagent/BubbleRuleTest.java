package app.phoneagent;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class BubbleRuleTest {
    private static BubbleRule.Show pick(BubbleRule.State s) { return BubbleRule.pick(s); }

    @Test public void aTapShowsOnlyTheGreetingNotTheLastReply() {
        BubbleRule.State s = new BubbleRule.State();
        s.listening = true; s.replyWaiting = true;
        assertEquals(BubbleRule.Show.LIVE, pick(s));
        // Tap off with no words: listening ends, and the old reply does not come back.
        s.listening = false; s.replyWaiting = false;
        assertEquals(BubbleRule.Show.NOTHING, pick(s));
    }

    @Test public void oneThingAtATime() {
        BubbleRule.State s = new BubbleRule.State();
        s.working = true; s.hasStatus = true; s.replyWaiting = true;
        assertEquals(BubbleRule.Show.STEP, pick(s));
        s.question = true;
        assertEquals(BubbleRule.Show.QUESTION, pick(s));
        s.allow = true;
        assertEquals(BubbleRule.Show.ALLOW, pick(s));
        s.listening = true;   // answering by voice: the question stays, their words show under it
        assertEquals(BubbleRule.Show.ALLOW, pick(s));
    }

    @Test public void aFreshReplyShowsAfterTheTask() {
        BubbleRule.State s = new BubbleRule.State();
        s.replyWaiting = true;
        assertEquals(BubbleRule.Show.REPLY, pick(s));
    }

    @Test public void theBubbleGoesWithTheDot() {
        BubbleRule.State s = new BubbleRule.State();
        s.dotGone = true; s.listening = true; s.question = true; s.replyWaiting = true;
        assertEquals(BubbleRule.Show.NOTHING, pick(s));
    }
}
