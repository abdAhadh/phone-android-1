package app.phoneagent;

/**
 * Where pilot may glance in idle (his ask after v0.9): never toward the edge it sits by, because the apps are on the
 * other side. Near the left edge it only looks right, near the right edge only left, near the top never up, near the
 * bottom never down; in a corner only inward. Away from every edge it looks straight ahead and only blinks.
 *
 * The zone is worked out once the dot has settled (never during a drag), and again when the screen changes (rotation,
 * fold, size). Its borders are sticky: once in a zone, the dot has to move a little past the border to leave it, so a
 * small nudge on a border doesn't flip it. Plain Java, so the unit tests can cover a grid of places and screens.
 */
final class Gaze {
    private Gaze() {}

    static final int LEFT = 1, RIGHT = 2, UP = 4, DOWN = 8;

    /** Edge bands, as a share of the visible width and height, and the stickiness at their borders. */
    static final float SIDE_BAND = .32f, TOPBOT_BAND = .22f, SLACK = .04f;

    /** h: -1 near the left edge, 0 neither, 1 near the right edge. v: -1 near the top, 0 neither, 1 near the bottom. */
    static final class Zone {
        final int h, v;
        Zone(int h, int v) { this.h = h; this.v = v; }
        @Override public boolean equals(Object o) { return o instanceof Zone && ((Zone) o).h == h && ((Zone) o).v == v; }
        @Override public int hashCode() { return h * 3 + v; }
        @Override public String toString() { return (v < 0 ? "top" : v > 0 ? "bottom" : "middle") + "-" + (h < 0 ? "left" : h > 0 ? "right" : "centre"); }
    }

    /**
     * The zone for the dot's centre (cx, cy) in the visible area (left, top, right, bottom: the screen less the bars and
     * the camera cutout), given the zone it was in before (null if none).
     */
    static Zone zone(float cx, float cy, float left, float top, float right, float bottom, Zone before) {
        int h = band((cx - left) / Math.max(1f, right - left), SIDE_BAND, before == null ? null : before.h);
        int v = band((cy - top) / Math.max(1f, bottom - top), TOPBOT_BAND, before == null ? null : before.v);
        return new Zone(h, v);
    }

    /** -1, 0 or 1 for a place f (0 to 1 across the area), with the band it was in before kept until it is SLACK past it. */
    static int band(float f, float band, Integer before) {
        f = Math.max(0f, Math.min(1f, f));
        float lo = band, hi = 1f - band;
        if (before != null) {
            if (before == -1 && f < lo + SLACK) return -1;
            if (before == 1 && f > hi - SLACK) return 1;
            if (before == 0 && f > lo - SLACK && f < hi + SLACK) return 0;
        }
        return f < lo ? -1 : f > hi ? 1 : 0;
    }

    /** The directions pilot may glance in from a zone (LEFT | RIGHT | UP | DOWN); 0 means straight ahead, blink only. */
    static int looks(Zone z) {
        int m = 0;
        if (z.h < 0) m |= RIGHT;
        if (z.h > 0) m |= LEFT;
        if (z.v < 0) m |= DOWN;
        if (z.v > 0) m |= UP;
        return m;
    }

    /** One of the allowed directions, picked by r (0 to 1); 0 if there is none. */
    static int pick(int looks, float r) {
        int n = Integer.bitCount(looks);
        if (n == 0) return 0;
        int k = Math.min(n - 1, (int) (r * n));
        for (int d = 1; d <= DOWN; d <<= 1) if ((looks & d) != 0 && k-- == 0) return d;
        return 0;
    }

    static String name(int d) {
        return d == LEFT ? "left" : d == RIGHT ? "right" : d == UP ? "up" : d == DOWN ? "down" : "ahead";
    }

    static String names(int looks) {
        if (looks == 0) return "ahead";
        StringBuilder b = new StringBuilder();
        for (int d = 1; d <= DOWN; d <<= 1) if ((looks & d) != 0) b.append(b.length() == 0 ? "" : "+").append(name(d));
        return b.toString();
    }

    // ---- idle timing
    /** A blink comes at a random gap of 15 to 20 seconds; about one in four is a glance instead. */
    static final long BLINK_MIN_MS = 15_000, BLINK_MAX_MS = 20_000;
    static final float GLANCE_SHARE = .25f;
    static long nextGap(float r) { return BLINK_MIN_MS + (long) (Math.max(0f, Math.min(1f, r)) * (BLINK_MAX_MS - BLINK_MIN_MS)); }
}
