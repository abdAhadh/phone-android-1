package app.phoneagent;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/** What the agent saw on one screen: a numbered list of elements and an optional screenshot. */
public final class ScreenState {
    public static final class Element {
        public int id;
        public AccessibilityNodeInfo node;
        public Rect screenBounds;   // real screen pixels
        public String label;        // text / description used for display and safety checks
        public boolean clickable, editable, scrollable;
    }

    public final List<Element> elements = new ArrayList<Element>();
    public String packageName = "";
    public int screenW, screenH;      // real screen pixels
    public int shotW, shotH;          // size of the image sent to the model
    public String screenshotB64;      // JPEG, may be null
    public String screenshotNote;     // why there is no screenshot, if any
    public String treeText = "";

    public double scale() { return screenW == 0 ? 1.0 : (double) shotW / (double) screenW; }

    public int toScreenX(int x) { return (int) Math.round(x / scale()); }
    public int toScreenY(int y) { return (int) Math.round(y / scale()); }
    public int toShot(int v) { return (int) Math.round(v * scale()); }

    /** The element with exactly this label (after the screen moved, e.g. a scroll), or null. */
    public Element byLabel(String label) {
        if (label == null || label.isEmpty()) return null;
        for (Element e : elements) if (label.equals(e.label)) return e;
        return null;
    }

    /**
     * Which chat or page this is, for the double-send guard: the app plus the title near the top (the contact or
     * group name in a chat app). Two chats in the same app have different titles.
     */
    public String chatKey() {
        String title = "";
        int top = (int) (screenH * 0.03), bottom = (int) (screenH * 0.17);
        for (Element e : elements) {
            if (e.screenBounds == null || e.label == null) continue;
            String l = e.label.trim();
            if (l.isEmpty() || l.length() > 60 || e.editable) continue;
            // Buttons in a chat's top bar are not its name ("Make a call", "Video call", "Details").
            if (l.matches("(?i)(navigate up|back|more (conversation )?options|search|menu|(make a |start a )?(video |voice )?call|details|info|conversation details)")) continue;
            if (e.screenBounds.top >= top && e.screenBounds.bottom <= bottom) { title = l; break; }
        }
        return packageName + "|" + title;
    }

    /** Texts on screen outside any text box (messages in a conversation, labels). */
    public java.util.List<String> shownTexts() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (Element e : elements) if (e.label != null && !e.editable && !e.label.trim().isEmpty()) out.add(e.label);
        return out;
    }

    /**
     * The element on this (newer) screen that is the one the AI chose on an older screen: the same label in the same
     * place (within 12 px), in the same app. Null if it moved, changed or went away.
     */
    public Element sameAs(Element was, String wasPackage) {
        if (was == null || was.screenBounds == null) return null;
        if (wasPackage != null && !wasPackage.equals(packageName)) return null;
        for (Element e : elements) {
            if (e.screenBounds == null) continue;
            if (!String.valueOf(e.label).equals(String.valueOf(was.label))) continue;
            if (Math.abs(e.screenBounds.left - was.screenBounds.left) <= 12 && Math.abs(e.screenBounds.top - was.screenBounds.top) <= 12
                    && Math.abs(e.screenBounds.right - was.screenBounds.right) <= 12 && Math.abs(e.screenBounds.bottom - was.screenBounds.bottom) <= 12) return e;
        }
        return null;
    }

    /** The element the AI meant, after the screen moved on: the same thing in the same place, or, when its label was
     *  the only one of its kind on the screen the AI saw and is the only one now, that element in its new place
     *  (a list that re-sorted, a suggestion that moved up). Null when it can't be told apart or is gone. */
    public Element sameOrMoved(Element was, String wasPackage, ScreenState wasScreen) {
        Element e = sameAs(was, wasPackage);
        if (e != null || was == null || wasScreen == null) return e;
        if (wasPackage != null && !wasPackage.equals(packageName)) return null;
        String l = was.label == null ? "" : was.label.trim();
        if (l.length() < 2) return null;
        // Only one of its kind on both screens: that one, wherever it went.
        if (count(wasScreen, l) == 1 && count(this, l) == 1) {
            for (Element x : elements) if (x.label != null && x.label.trim().equals(l) && x.editable == was.editable
                    && (x.clickable == was.clickable || x.editable)) return x;
            return null;
        }
        // Several with this label (list rows, "add to cart"): the one that is the same nth of its kind, when the
        // page only shifted (a banner loaded above it), and it moved less than a fifth of the screen.
        int nth = indexOfKind(wasScreen, was, l);
        Element x = nthOfKind(this, l, nth);
        if (x == null || x.editable != was.editable || was.screenBounds == null || x.screenBounds == null) return null;
        if (count(wasScreen, l) != count(this, l)) return null;
        int limit = Math.max(1, screenH) / 5;
        return Math.abs(x.screenBounds.centerY() - was.screenBounds.centerY()) < limit
                && Math.abs(x.screenBounds.centerX() - was.screenBounds.centerX()) < Math.max(1, screenW) / 5 ? x : null;
    }

    boolean sameAsPlace(Element was, Element now) {
        return was != null && now != null && was.screenBounds != null && now.screenBounds != null
                && Math.abs(now.screenBounds.left - was.screenBounds.left) <= 12 && Math.abs(now.screenBounds.top - was.screenBounds.top) <= 12;
    }

    private static int indexOfKind(ScreenState s, Element e, String label) {
        int n = 0;
        for (Element x : s.elements) { if (x == e) return n; if (x.label != null && x.label.trim().equals(label)) n++; }
        return -1;
    }

    private static Element nthOfKind(ScreenState s, String label, int nth) {
        if (nth < 0) return null;
        int n = 0;
        for (Element x : s.elements) if (x.label != null && x.label.trim().equals(label)) { if (n == nth) return x; n++; }
        return null;
    }

    private static int count(ScreenState s, String label) {
        int n = 0;
        for (Element x : s.elements) if (x.label != null && x.label.trim().equals(label)) n++;
        return n;
    }

    public Element byId(int id) {
        for (Element e : elements) if (e.id == id) return e;
        return null;
    }

    /** The smallest element whose bounds contain the point (screenshot coordinates). */
    public Element atShotPoint(int x, int y) {
        int sx = toScreenX(x), sy = toScreenY(y);
        Element best = null;
        long bestArea = Long.MAX_VALUE;
        for (Element e : elements) {
            if (e.screenBounds.contains(sx, sy)) {
                long a = (long) e.screenBounds.width() * e.screenBounds.height();
                if (a < bestArea) { bestArea = a; best = e; }
            }
        }
        return best;
    }
}
