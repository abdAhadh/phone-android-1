package app.phoneagent;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SendGuardTest {
    @Test public void enterInAMessageBoxSends() {
        assertTrue(SendGuard.enterSends("Text message  com.google.android.apps.messaging:id/compose_message_text", -1));
        assertTrue(SendGuard.enterSends("Message  com.whatsapp:id/entry", -1));
        assertTrue(SendGuard.enterSends("", SendGuard.IME_SEND));
        assertTrue(SendGuard.enterSends(null, -1));
    }

    @Test public void enterInASearchBoxDoesNot() {
        assertFalse(SendGuard.enterSends("Search or type web address  com.android.chrome:id/url_bar", -1));
        assertFalse(SendGuard.enterSends("Search YouTube", -1));
        assertFalse(SendGuard.enterSends("anything", SendGuard.IME_SEARCH));
        assertFalse(SendGuard.enterSends("anything", SendGuard.IME_GO));
        // The To field of a new conversation picks a recipient; Enter there sends nothing.
        assertFalse(SendGuard.enterSends("Type a name, phone number, or email  com.google.android.apps.messaging:id/recipient_text_view", -1));
        assertTrue(SendGuard.enterSends("Reply to thread", -1));
    }

    @Test public void aSentTextShownInTheChatBlocksASecondSendEvenIfTheTitleReadsDifferently() {
        SendGuard g = new SendGuard();
        g.noteSent("messaging|Make a call", "second test");
        assertFalse(g.alreadySent("messaging|5554", "second test"));
        assertTrue(g.shownAfterSend("second test", java.util.Arrays.asList("5554", "second test", "Now")));
        assertFalse(g.shownAfterSend("second test", java.util.Arrays.asList("5556", "Now")));   // a new chat
        assertFalse(g.shownAfterSend("hello there", java.util.Arrays.asList("hello there")));   // never sent
        g.noteSent("messaging|New conversation", "5554");
        assertFalse(g.shownAfterSend("5554", java.util.Arrays.asList("5554")));   // a number is a recipient
    }

    @Test public void aChatReadWithNoTitleIsFlaggedBeforeASecondSend() {
        // Jan 2: 5 s after a send, Messages showed no top bar, the screen read found no title, and the text went twice.
        SendGuard g = new SendGuard();
        g.noteSent("messaging|5554", "second test");
        assertEquals("5554", g.unclearChatMatch("messaging|", "second test"));
        assertNull(g.unclearChatMatch("whatsapp|", "second test"));   // another app
        assertNull(g.unclearChatMatch("messaging|5556", "second test"));   // another chat, titled: fine to send
        assertFalse(g.alreadySent("messaging|", "second test"));   // not a sure match, so not refused as one
        g.noteSent("messaging|", "happy new year");
        assertEquals("", g.unclearChatMatch("messaging|5556", "happy new year"));
    }

    @Test public void sameTextCanGoToTwoChatsButNotTwiceToOne() {
        SendGuard g = new SendGuard();
        g.noteSent("messaging|5554", "Happy new year");
        assertTrue(g.alreadySent("messaging|5554", "happy  new year "));
        assertFalse(g.alreadySent("messaging|5556", "Happy new year"));
        assertFalse(g.alreadySent("messaging|5554", "ok"));   // short replies are never blocked
        assertTrue(g.sentAny());
    }

    @Test public void sentSpotIsTheVoiceNoteButtonInTheSameApp() {
        SendGuard g = new SendGuard();
        g.noteSendSpot("whatsapp|Rahul", 1000, 2000);
        assertTrue(g.tapsSentSpot("whatsapp|Rahul", 1010, 1990, 120, "Voice message"));
        assertFalse(g.tapsSentSpot("whatsapp|Rahul", 1010, 1990, 120, "Send"));
        assertTrue(g.tapsSentSpot("whatsapp|Rahul Kumar", 1010, 1990, 120, ""));   // same app, title read differently
        assertFalse(g.tapsSentSpot("telegram|Rahul", 1010, 1990, 120, ""));
        assertFalse(g.tapsSentSpot("whatsapp|Rahul", 500, 1990, 120, ""));
        g.clearSpot();
        assertFalse(g.tapsSentSpot("whatsapp|Rahul", 1000, 2000, 120, ""));
    }
}
