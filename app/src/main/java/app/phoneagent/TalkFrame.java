package app.phoneagent;

import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

/** Lays the spoken words out the way the bubble's frame does, and keeps only the lines that fit in it. */
final class TalkFrame {
    private TalkFrame() {}

    static String lastLines(String words, TextPaint paint, int width, ChatPanel panel) {
        if (words == null) words = "";
        if (words.isEmpty() || width <= 0) return words;
        StaticLayout l = StaticLayout.Builder.obtain(words, 0, words.length(), paint, width)
                .setLineSpacing(0, 1.12f)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build();
        int n = l.getLineCount();
        panel.talkNeeds(n);
        int keep = panel.talkLines();
        return n > keep ? words.substring(l.getLineStart(n - keep)).trim() : words;
    }
}
