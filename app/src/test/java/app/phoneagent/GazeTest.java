package app.phoneagent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pilot's idle glances never point at the edge it sits by (his ask after v0.9), over many places and screens. */
public class GazeTest {
    /** Visible areas in px (left, top, right, bottom): phones, a short phone, the Z Fold open and folded, landscape. */
    private static final float[][] SCREENS = {
            { 0, 63, 1080, 2337 },      // Pixel-like, status bar and navigation bar taken off
            { 0, 63, 1080, 1857 },      // a short screen
            { 0, 110, 1812, 2066 },     // Z Fold open
            { 0, 100, 904, 2216 },      // Z Fold folded (cover screen)
            { 136, 0, 2400, 1080 },     // landscape with the cutout on the left
            { 0, 0, 2266, 1018 },       // landscape, navigation bar at the bottom
            { 0, 75, 720, 1520 },       // a small, older phone
    };

    /** How far the dot's centre is from each edge, as a share of the area. */
    private static float[] gaps(float cx, float cy, float[] s) {
        float w = s[2] - s[0], h = s[3] - s[1];
        return new float[] { (cx - s[0]) / w, (s[2] - cx) / w, (cy - s[1]) / h, (s[3] - cy) / h };
    }

    @Test public void neverLooksTowardANearEdgeAnywhere() {
        int checked = 0;
        for (float[] s : SCREENS) {
            for (int i = 0; i <= 40; i++) {
                for (int j = 0; j <= 40; j++) {
                    float cx = s[0] + (s[2] - s[0]) * i / 40f, cy = s[1] + (s[3] - s[1]) * j / 40f;
                    Gaze.Zone z = Gaze.zone(cx, cy, s[0], s[1], s[2], s[3], null);
                    int looks = Gaze.looks(z);
                    float[] g = gaps(cx, cy, s);
                    String at = "at " + cx + "," + cy + " on " + java.util.Arrays.toString(s) + " (" + z + ")";
                    // A direction is allowed only if there is plenty of screen that way.
                    if ((looks & Gaze.LEFT) != 0) assertTrue("looks left too near the left edge " + at, g[0] > .5f);
                    if ((looks & Gaze.RIGHT) != 0) assertTrue("looks right too near the right edge " + at, g[1] > .5f);
                    if ((looks & Gaze.UP) != 0) assertTrue("looks up too near the top " + at, g[2] > .5f);
                    if ((looks & Gaze.DOWN) != 0) assertTrue("looks down too near the bottom " + at, g[3] > .5f);
                    // Never both ways on one axis.
                    assertFalse(at, (looks & Gaze.LEFT) != 0 && (looks & Gaze.RIGHT) != 0);
                    assertFalse(at, (looks & Gaze.UP) != 0 && (looks & Gaze.DOWN) != 0);
                    checked++;
                }
            }
        }
        assertEquals(7 * 41 * 41, checked);
    }

    @Test public void eachZoneLooksInward() {
        float[] s = SCREENS[0];
        float l = s[0], t = s[1], r = s[2], b = s[3];
        float xl = l + 40, xr = r - 40, xm = (l + r) / 2, yt = t + 100, yb = b - 100, ym = (t + b) / 2;
        assertEquals(Gaze.RIGHT, Gaze.looks(Gaze.zone(xl, ym, l, t, r, b, null)));
        assertEquals(Gaze.LEFT, Gaze.looks(Gaze.zone(xr, ym, l, t, r, b, null)));
        assertEquals(Gaze.RIGHT | Gaze.DOWN, Gaze.looks(Gaze.zone(xl, yt, l, t, r, b, null)));
        assertEquals(Gaze.LEFT | Gaze.DOWN, Gaze.looks(Gaze.zone(xr, yt, l, t, r, b, null)));
        assertEquals(Gaze.RIGHT | Gaze.UP, Gaze.looks(Gaze.zone(xl, yb, l, t, r, b, null)));
        assertEquals(Gaze.LEFT | Gaze.UP, Gaze.looks(Gaze.zone(xr, yb, l, t, r, b, null)));
        assertEquals(Gaze.DOWN, Gaze.looks(Gaze.zone(xm, yt, l, t, r, b, null)));
        assertEquals(Gaze.UP, Gaze.looks(Gaze.zone(xm, yb, l, t, r, b, null)));
        assertEquals("middle: straight ahead, blink only", 0, Gaze.looks(Gaze.zone(xm, ym, l, t, r, b, null)));
    }

    @Test public void theDotsSnappedPlacesAlwaysFaceTheScreen() {
        // After a drag the dot sits at the left or right edge (its centre about 34 dp in), at any height.
        for (float[] s : SCREENS) {
            float inset = 34 * 2.6f;
            for (int j = 0; j <= 100; j++) {
                float cy = s[1] + (s[3] - s[1]) * j / 100f;
                int left = Gaze.looks(Gaze.zone(s[0] + inset, cy, s[0], s[1], s[2], s[3], null));
                int right = Gaze.looks(Gaze.zone(s[2] - inset, cy, s[0], s[1], s[2], s[3], null));
                assertTrue((left & Gaze.RIGHT) != 0 && (left & Gaze.LEFT) == 0);
                assertTrue((right & Gaze.LEFT) != 0 && (right & Gaze.RIGHT) == 0);
            }
        }
    }

    @Test public void aSmallNudgeOnABorderDoesNotFlipTheZone() {
        float[] s = SCREENS[0];
        float h = s[3] - s[1], border = s[1] + h * Gaze.TOPBOT_BAND;
        Gaze.Zone z = Gaze.zone(40, border - 5, s[0], s[1], s[2], s[3], null);
        assertEquals(-1, z.v);
        // Nudged back and forth across the border by up to 3% of the height: stays in the top zone.
        for (int k = 0; k < 50; k++) {
            float cy = border + (k % 2 == 0 ? 1 : -1) * h * .03f * ((k % 5) / 4f);
            z = Gaze.zone(40, cy, s[0], s[1], s[2], s[3], z);
            assertEquals("flipped at " + cy, -1, z.v);
        }
        // Moved well past it: changes.
        z = Gaze.zone(40, border + h * .06f, s[0], s[1], s[2], s[3], z);
        assertEquals(0, z.v);
        // And the same stickiness the other way.
        z = Gaze.zone(40, border - h * .03f, s[0], s[1], s[2], s[3], z);
        assertEquals(0, z.v);
        z = Gaze.zone(40, border - h * .06f, s[0], s[1], s[2], s[3], z);
        assertEquals(-1, z.v);
    }

    @Test public void stickinessNeverLetsItLookOffScreen() {
        // Coming from any zone, wherever the dot lands, the allowed looks still keep away from near edges.
        float[] s = SCREENS[2];
        Gaze.Zone[] befores = new Gaze.Zone[9];
        int n = 0;
        for (int h = -1; h <= 1; h++) for (int v = -1; v <= 1; v++) befores[n++] = new Gaze.Zone(h, v);
        for (Gaze.Zone before : befores) {
            for (int i = 0; i <= 60; i++) for (int j = 0; j <= 60; j++) {
                float cx = s[0] + (s[2] - s[0]) * i / 60f, cy = s[1] + (s[3] - s[1]) * j / 60f;
                int looks = Gaze.looks(Gaze.zone(cx, cy, s[0], s[1], s[2], s[3], before));
                float[] g = gaps(cx, cy, s);
                if ((looks & Gaze.LEFT) != 0) assertTrue(g[0] > .4f);
                if ((looks & Gaze.RIGHT) != 0) assertTrue(g[1] > .4f);
                if ((looks & Gaze.UP) != 0) assertTrue(g[2] > .4f);
                if ((looks & Gaze.DOWN) != 0) assertTrue(g[3] > .4f);
            }
        }
    }

    @Test public void offTheVisibleAreaCountsAsTheNearestEdge() {
        // A dot partly under a bar (its centre outside the visible area) is in that edge's zone.
        float[] s = SCREENS[0];
        assertEquals(Gaze.RIGHT | Gaze.DOWN, Gaze.looks(Gaze.zone(-10, s[1] - 30, s[0], s[1], s[2], s[3], null)));
        assertEquals(Gaze.LEFT | Gaze.UP, Gaze.looks(Gaze.zone(s[2] + 10, s[3] + 30, s[0], s[1], s[2], s[3], null)));
    }

    @Test public void picksOnlyAllowedDirections() {
        int[] masks = { 0, Gaze.LEFT, Gaze.RIGHT | Gaze.DOWN, Gaze.LEFT | Gaze.UP };
        for (int m : masks) {
            boolean[] seen = new boolean[16];
            for (int k = 0; k < 100; k++) {
                int d = Gaze.pick(m, k / 100f);
                if (m == 0) { assertEquals(0, d); continue; }
                assertTrue((m & d) != 0 && Integer.bitCount(d) == 1);
                seen[d] = true;
            }
            for (int d = 1; d <= Gaze.DOWN; d <<= 1) if ((m & d) != 0) assertTrue("never picks " + Gaze.name(d), seen[d]);
        }
    }

    @Test public void blinksEvery15To20Seconds() {
        for (int k = 0; k <= 100; k++) {
            long g = Gaze.nextGap(k / 100f);
            assertTrue(g >= 15_000 && g <= 20_000);
        }
        assertEquals(15_000, Gaze.nextGap(0f));
        assertEquals(20_000, Gaze.nextGap(1f));
    }
}
