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

    /**
     * How much of the words after sent a hearing covered: the ears can end a request early ("then open the") while
     * the running words already have more ("then open the display"). The words past the hearing's last words stay
     * unsent, so they still reach the AI with what comes next. Returns the new sent text: all, less those words.
     * With no clear match it returns all (the whole segment counts as sent, as before).
     */
    static String sentThrough(String all, String sent, String heard) {
        if (all == null || heard == null || heard.trim().isEmpty()) return all == null ? "" : all;
        String seg = after(all, sent);
        String[] s = seg.isEmpty() ? new String[0] : seg.split("\\s+");
        List<String> sn = norm(s), hn = new ArrayList<>();
        for (String x : norm(heard.trim().split("\\s+"))) if (!x.isEmpty()) hn.add(x);
        if (s.length == 0 || hn.isEmpty()) return all;
        for (int k = Math.min(3, hn.size()); k >= 1; k--) {
            int best = -1, bestDist = Integer.MAX_VALUE;
            for (int end = k - 1; end < sn.size(); end++) {
                boolean ok = true;
                for (int j = 0; j < k && ok; j++) ok = sn.get(end - k + 1 + j).equals(hn.get(hn.size() - k + j));
                if (!ok) continue;
                int dist = Math.abs(end + 1 - hn.size());
                if (dist <= bestDist) { best = end; bestDist = dist; }
            }
            if (best >= 0 && bestDist <= 3) {
                int left = s.length - (best + 1);
                if (left <= 0) return all;
                String[] a = all.trim().split("\\s+");
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < a.length - left; i++) { if (b.length() > 0) b.append(' '); b.append(a[i]); }
                return b.toString();
            }
        }
        return all;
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
