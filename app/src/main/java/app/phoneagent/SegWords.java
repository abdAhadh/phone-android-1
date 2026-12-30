package app.phoneagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The words said after the requests that already went, in one listening session's transcript. The transcript is
 * revised as it goes (punctuation, a word finished or corrected), so the cut is found by matching whole words, never
 * by a count of characters, and it always falls between two words.
 */
final class SegWords {
    private SegWords() {}

    static String after(String all, String sent) {
        if (all == null) return "";
        String[] a = all.trim().isEmpty() ? new String[0] : all.trim().split("\\s+");
        if (sent == null || sent.trim().isEmpty()) return all.trim();
        String[] p = sent.trim().split("\\s+");
        List<String> an = norm(a), pn = norm(p);
        // The last few words that went, found again in the new transcript, nearest to where they were.
        for (int k = Math.min(3, pn.size()); k >= 1; k--) {
            int best = -1, bestDist = Integer.MAX_VALUE;
            for (int end = k - 1; end < an.size(); end++) {
                boolean ok = true;
                for (int j = 0; j < k && ok; j++) {
                    String want = pn.get(pn.size() - k + j), got = an.get(end - k + 1 + j);
                    // The last word may have been finished since ("pala" then "palakkad").
                    ok = want.isEmpty() ? got.isEmpty() : (j == k - 1 ? got.startsWith(want) : got.equals(want));
                }
                if (!ok) continue;
                int dist = Math.abs(end + 1 - p.length);
                if (dist <= bestDist) { best = end; bestDist = dist; }
            }
            if (best >= 0 && bestDist <= 3) return join(a, best + 1);
        }
        // Not found: the same number of words in.
        return join(a, Math.min(p.length, a.length));
    }

    private static List<String> norm(String[] w) {
        List<String> out = new ArrayList<>();
        for (String x : w) out.add(x.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", ""));
        return out;
    }

    private static String join(String[] a, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < a.length; i++) { if (b.length() > 0) b.append(' '); b.append(a[i]); }
        return b.toString();
    }
}
