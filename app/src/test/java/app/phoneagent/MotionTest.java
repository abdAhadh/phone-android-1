package app.phoneagent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The drag motion: the bubble's tuck curves and the dot's release spring (his ask after v0.9). */
public class MotionTest {
    @Test public void tuckOutEndsInsideTheDotWithNoJump() {
        float prev = 0f;
        for (int i = 0; i <= 100; i++) {
            float v = Motion.tuckOut(i / 100f);
            assertTrue(v >= prev - 1e-4f);
            assertTrue("no jump at " + i, v - prev < .06f);
            prev = v;
        }
        assertEquals(1f, Motion.tuckOut(1f), 1e-4f);
        assertEquals(0f, Motion.tuckAlpha(0f), 1e-4f);
        assertEquals(1f, Motion.tuckAlpha(1f), 1e-4f);
    }

    @Test public void tuckInOvershootsALittleAndSettles() {
        float max = 0f, prev = 0f;
        for (int i = 0; i <= 600; i++) {
            float v = Motion.tuckIn(i / 600f);
            max = Math.max(max, v);
            assertTrue("no jump at " + i, Math.abs(v - prev) < .03f);
            prev = v;
        }
        assertTrue("overshoot " + max, max > 1.003f && max < 1.04f);
        assertEquals(1f, Motion.tuckIn(.97f), .01f);
        // The bubble is never larger than about 3% over its size.
        assertTrue(Motion.tuckScale(max) < 1.035f);
    }

    @Test public void releaseSpringRestsAtTheEdgeWithoutBouncingPastIt() {
        float[] speeds = { 0f, 800f, -800f, 3000f, -3000f };
        for (float v : speeds) {
            Motion.Spring sp = new Motion.Spring(500f, v, 1040f);
            float t = 0f, furthest = 0f;
            while (!sp.done() && t < 2f) { sp.step(1 / 60f); t += 1 / 60f; furthest = Math.max(furthest, sp.x - 1040f); }
            assertTrue("settles, speed " + v, sp.done());
            assertTrue("settles within a second, speed " + v + ": " + t, t < 1.0f);
            assertTrue("overshoots the edge by " + furthest + " px, speed " + v, furthest < 24f);
        }
    }

    @Test public void theSpringIsTheSameAtAnyFrameRate() {
        Motion.Spring a = new Motion.Spring(0f, 0f, 1000f), b = new Motion.Spring(0f, 0f, 1000f);
        for (int i = 0; i < 18; i++) a.step(1 / 60f);
        for (int i = 0; i < 36; i++) b.step(1 / 120f);
        assertEquals(a.x, b.x, 1f);
    }

    @Test public void aFlickChoosesTheSideItWasThrownToward() {
        assertTrue(Motion.toRight(400f, 3000f, 1080f));     // left half, thrown right
        assertTrue(!Motion.toRight(700f, -3000f, 1080f));   // right half, thrown left
        assertTrue(!Motion.toRight(400f, 0f, 1080f));
        assertTrue(Motion.toRight(700f, 0f, 1080f));
    }

    @Test public void flyingIsLeftOnlyAtItsRestPoints() {
        long[] rest = Motion.WORKING_REST_MS;
        for (long t = 0; t < 3 * Motion.WORKING_LOOP_MS; t += 7) {
            long w = Motion.untilRest(t);
            assertTrue("wait " + w + " at " + t, w > 0 && w <= 1600 + 15);
            long at = (t + w) % Motion.WORKING_LOOP_MS;
            boolean onRest = false;
            for (long p : rest) if (at == p % Motion.WORKING_LOOP_MS) onRest = true;
            assertTrue("lands at " + at, onRest);
        }
    }
}
