package app.phoneagent;

/**
 * The motion curves for the dot and its bubble, in plain Java (no Android), so the same code moves the app and draws
 * the 60 fps proof clip in the unit tests.
 *
 * Drag (his ask after v0.9): as the dot lifts, the bubble shrinks into the dot and fades (170 ms, easing in). While the
 * dot moves there is only the dot. On release the dot springs to the nearest side, carrying the finger's speed (a
 * quick flick can carry it to the other side). Once it has settled, the bubble grows back out of it on a soft spring.
 */
final class Motion {
    private Motion() {}

    // ---- the bubble
    static final long TUCK_OUT_MS = 170, TUCK_IN_MS = 600;
    static final float TUCK_DAMPING = .8f, TUCK_CYCLES = 1.7f;
    /** The bubble shrinks toward a point this far past its edge on the dot's side: just inside the ball's edge. */
    static final int PIVOT_DP = 24;

    /** The bubble's scale at t (0 = inside the dot, 1 = shown). */
    static float tuckScale(float t) { return .18f + .82f * t; }
    /** The bubble's alpha at t: it is gone a little before it reaches the dot, and back a little after it leaves it. */
    static float tuckAlpha(float t) { return Math.max(0f, Math.min(1f, (t - .08f) / .5f)); }
    /** Going in: an ease-in cubic, (.4, 0, .9, .6). */
    static float tuckOut(float f) { return bezier(.4f, 0f, .9f, .6f, f); }
    /** Coming out: a damped spring that overshoots about 2% and settles, as a curve from 0 to 1 over TUCK_IN_MS. */
    static float tuckIn(float f) { return spring(f, TUCK_DAMPING, TUCK_CYCLES); }

    /** x(t) = 1 - e^(-z w t)(cos(wd t) + z w / wd sin(wd t)), t from 0 to 1, w = 2 pi cycles. */
    static float spring(float t, float damping, float cycles) {
        if (t >= 1f) return 1f;
        if (t <= 0f) return 0f;
        double w = 2 * Math.PI * cycles, wd = w * Math.sqrt(1 - damping * damping);
        return (float) (1 - Math.exp(-damping * w * t) * (Math.cos(wd * t) + damping * w / wd * Math.sin(wd * t)));
    }

    /** A CSS-style cubic bezier easing (control points x1,y1,x2,y2), solved for y at x. */
    static float bezier(float x1, float y1, float x2, float y2, float x) {
        if (x <= 0f) return 0f;
        if (x >= 1f) return 1f;
        float lo = 0f, hi = 1f, t = x;
        for (int i = 0; i < 24; i++) {
            float bx = 3 * (1 - t) * (1 - t) * t * x1 + 3 * (1 - t) * t * t * x2 + t * t * t;
            if (Math.abs(bx - x) < 1e-5f) break;
            if (bx < x) lo = t; else hi = t;
            t = (lo + hi) / 2;
        }
        return 3 * (1 - t) * (1 - t) * t * y1 + 3 * (1 - t) * t * t * y2 + t * t * t;
    }

    // ---- the bubble growing while they speak: a soft spring with no visible overshoot (damping .9)
    static final long GROW_MS = 340;
    static float grow(float f) { return spring(f, .9f, 1.3f); }

    // ---- the dot
    /** How far ahead the finger's speed carries the dot when choosing a side, in seconds of travel. */
    static final float FLING_LOOKAHEAD_S = .18f;
    /** Lifted while held or dragged. */
    static final float LIFT_SCALE = 1.06f;

    /** The side the dot goes to: the one its projected stop is nearer to. */
    static boolean toRight(float centerX, float vx, float screenW) { return centerX + vx * FLING_LOOKAHEAD_S > screenW / 2f; }

    /**
     * A spring for the dot's x after release: response about 0.38 s, damping 0.86 (no visible bounce at a wall), starting
     * with the finger's speed. step() advances it; done() when it rests within half a pixel.
     */
    static final class Spring {
        float x, v, target;
        final float k, c;
        Spring(float x, float v, float target) {
            this.x = x; this.v = v; this.target = target;
            double w = 2 * Math.PI / .38;
            k = (float) (w * w);
            c = (float) (2 * .86 * w);
        }
        void step(float dt) {
            // Small fixed steps keep it steady whatever the frame time.
            int n = Math.max(1, (int) Math.ceil(dt / .004f));
            float h = dt / n;
            for (int i = 0; i < n; i++) {
                float a = -k * (x - target) - c * v;
                v += a * h;
                x += v * h;
            }
        }
        boolean done() { return Math.abs(x - target) < .5f && Math.abs(v) < 20f; }
    }

    // ---- pilot's face
    /** The flying loop (working.webp) passes exactly through the resting pose at these times of each 6 s loop. */
    static final long[] WORKING_REST_MS = { 1600, 2950, 4500, 6000 };
    static final long WORKING_LOOP_MS = 6000;
    /** How long until the flying loop is next at rest, from this far into it (at most 1.6 s). */
    static long untilRest(long intoLoop) {
        long t = ((intoLoop % WORKING_LOOP_MS) + WORKING_LOOP_MS) % WORKING_LOOP_MS;
        for (long p : WORKING_REST_MS) if (p - t >= 15) return p - t;
        return WORKING_LOOP_MS - t + WORKING_REST_MS[0];
    }
}
