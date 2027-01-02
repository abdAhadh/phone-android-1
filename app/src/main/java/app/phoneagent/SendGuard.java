package app.phoneagent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Keeps one task from sending the same message twice to the same chat, and decides when Enter in a text field
 * sends (a message box) so it goes through Allow like a Send button. Sent texts are kept per chat, so the same
 * words can still go to two people in one task. Plain Java, no Android, so it has unit tests.
 */
final class SendGuard {
    // EditorInfo.IME_ACTION_* values (copied, so this class runs in plain unit tests).
    static final int IME_GO = 2, IME_SEARCH = 3, IME_SEND = 4;

    private static final Pattern SEARCHY = Pattern.compile(
            "(?i)(\\b(search|url|address|web address|go to|find|query|look up|recipients?|phone number|type a name)\\b"
            + "|search_|url_bar|omnibox|location_bar|recipient)");

    /**
     * True if pressing Enter in this field may send something, so it needs Allow. fieldText is the field's label,
     * hint and view id together; imeAction is the keyboard's action for the field, or -1 if unknown.
     */
    static boolean enterSends(String fieldText, int imeAction) {
        if (imeAction == IME_SEND) return true;
        if (imeAction == IME_SEARCH || imeAction == IME_GO) return false;
        return fieldText == null || !SEARCHY.matcher(fieldText).find();
    }

    private final Map<String, Set<String>> sent = new HashMap<String, Set<String>>();
    private String spotChat;
    private int spotX = -1, spotY = -1;
    private boolean any;

    private static String norm(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** True if this text already went to this chat in this task (short texts like "ok" are never blocked). */
    boolean alreadySent(String chat, String text) {
        String t = norm(text);
        if (t.length() <= 3) return false;
        Set<String> s = sent.get(chat == null ? "" : chat);
        return s != null && s.contains(t);
    }

    /**
     * Where this text went already in this task when the chat here can't be told apart from it: this screen shows no
     * chat title, or the send was recorded with none, in the same app. Returns that chat's title ("" if it had none),
     * or null. A screen read while the app redraws after Send can miss the title (Jan 2: Messages showed no top bar
     * 5 s after a send, the AI typed the same text again, and it went twice).
     */
    String unclearChatMatch(String chat, String text) {
        String t = norm(text);
        if (t.length() <= 3) return null;
        String c = chat == null ? "" : chat;
        boolean untitled = title(c).isEmpty();
        for (Map.Entry<String, Set<String>> e : sent.entrySet()) {
            String k = e.getKey();
            if (k.equals(c) || !app(k).equals(app(c)) || !e.getValue().contains(t)) continue;
            if (untitled || title(k).isEmpty()) return title(k);
        }
        return null;
    }

    private static String title(String chat) {
        int i = chat.indexOf('|');
        return i < 0 ? "" : chat.substring(i + 1).trim();
    }

    /**
     * True if this text was already sent somewhere in this task and the screen shows it outside the text box, as a
     * message in the conversation. That catches a second send to the same person even when the chat's title was
     * read differently the second time (a screen read can pick up "Make a call" instead of the name).
     */
    boolean shownAfterSend(String text, Iterable<String> shownTexts) {
        String t = norm(text);
        // Only words: a number typed into a To field is a recipient, not a message, and shows on screen anyway.
        if (t.length() <= 3 || !t.matches(".*\\p{L}.*")) return false;
        boolean sentSomewhere = false;
        for (Set<String> s : sent.values()) if (s.contains(t)) { sentSomewhere = true; break; }
        if (!sentSomewhere || shownTexts == null) return false;
        for (String l : shownTexts) if (norm(l).contains(t)) return true;
        return false;
    }

    /** A message went to this chat. */
    void noteSent(String chat, String text) {
        any = true;
        String t = norm(text);
        if (t.isEmpty()) return;
        String c = chat == null ? "" : chat;
        Set<String> s = sent.get(c);
        if (s == null) { s = new HashSet<String>(); sent.put(c, s); }
        s.add(t);
    }

    /** Where a Send button was tapped in this chat. In most chat apps that spot turns into the voice-note button. */
    void noteSendSpot(String chat, int x, int y) { any = true; spotChat = chat == null ? "" : chat; spotX = x; spotY = y; }

    /** New text was typed: a fresh Send at that spot is fine again. */
    void clearSpot() { spotX = -1; spotY = -1; }

    /**
     * True if a tap here would hit the spot where Send was just tapped in the same chat (now the voice-note
     * button), unless the element there is a Send button again.
     */
    boolean tapsSentSpot(String chat, int x, int y, int near, String label) {
        // Same app is enough: the chat's title can read differently from one screen to the next.
        if (spotX < 0 || !app(chat).equals(app(spotChat))) return false;
        if (Math.abs(x - spotX) > near || Math.abs(y - spotY) > near) return false;
        return !norm(label).matches(".*\\bsend\\b.*");
    }

    private static String app(String chat) {
        if (chat == null) return "";
        int i = chat.indexOf('|');
        return i < 0 ? chat : chat.substring(0, i);
    }

    /** Something was sent in this task. */
    boolean sentAny() { return any; }
}
