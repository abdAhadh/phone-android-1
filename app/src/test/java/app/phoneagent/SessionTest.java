package app.phoneagent;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SessionTest {
    static final class FakeClock implements Session.Clock {
        long t = 1000;
        @Override public long now() { return t; }
    }

    @Test public void aLongTaskKeepsItsChat() {
        FakeClock c = new FakeClock();
        Session s = new Session(c);
        s.setBusy(true);
        c.t += 6 * 60 * 1000;                  // a 6-minute task
        assertFalse(s.expired());
        s.setBusy(false);                      // it ends: the idle time counts from here
        c.t += 60 * 1000;
        assertFalse(s.expired());              // "now send that to 5554" a minute later continues the chat
    }

    @Test public void aQuietChatEnds() {
        FakeClock c = new FakeClock();
        Session s = new Session(c);
        c.t += Session.IDLE_MS + 1;
        assertTrue(s.expired());
    }

    @Test public void stepsCountAsActivity() {
        FakeClock c = new FakeClock();
        Session s = new Session(c);
        c.t += Session.IDLE_MS - 1000;
        s.touch();
        c.t += Session.IDLE_MS - 1000;
        assertFalse(s.expired());
    }
}
