package app.phoneagent;

import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

/** Lays the spoken words out the way the bubble does (greedy lines at the full width) and keeps the lines that fit. */
final class TalkFrame {
    private TalkFrame() {}

    static final class Fit {
        String shown;   // the words shown: the last lines, whole
        int lines;      // how many lines the bubble has now (it never has fewer than before in a turn)
        float widest;   // the widest of the shown lines, in px
    }

    /** linesBefore: the bubble's lines so far in this turn; most: 3 for spoken words, 5 for a greeting. */
    static Fit fit(String words, TextPaint paint, int width, int linesBefore, int most) {
        Fit f = new Fit();
        if (words == null) words = "";
        f.shown = words; f.lines = Math.max(1, linesBefore);
        if (words.isEmpty() || width <= 0) return f;
        StaticLayout l = StaticLayout.Builder.obtain(words, 0, words.length(), paint, width)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build();
        int n = l.getLineCount();
        f.lines = Math.max(f.lines, Math.min(most, n));
        int first = Math.max(0, n - f.lines);
        if (first > 0) f.shown = words.substring(l.getLineStart(first)).trim();
        for (int i = first; i < n; i++) f.widest = Math.max(f.widest, l.getLineWidth(i));
        return f;
    }
}
