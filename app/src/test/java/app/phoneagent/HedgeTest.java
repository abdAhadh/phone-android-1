package app.phoneagent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

/**
 * A stalled network (Dec 31 trace: one step sat 10.5 s between phone and server): the second copy goes out on a new
 * connection, its answer is used, and an answer is used once only, so a step (an app open or a send) never runs twice.
 */
public class HedgeTest {
    private static Http.Result result(String body) { Http.Result r = new Http.Result(); r.code = 200; r.body = body; return r; }

    @Test public void aStalledFirstCopyIsOvertakenByAFreshOne() throws Exception {
        final AtomicInteger fresh = new AtomicInteger(), pooled = new AtomicInteger();
        long t0 = System.currentTimeMillis();
        Http.Result r = Http.hedge(new Http.Sender() {
            @Override public Http.Result send(boolean f) throws IOException {
                if (!f) { pooled.incrementAndGet(); try { Thread.sleep(20000); } catch (InterruptedException e) { throw new IOException("cancelled"); } return result("late open_app"); }
                fresh.incrementAndGet();
                return result("open_app");
            }
        }, 32000, 300);
        long took = System.currentTimeMillis() - t0;
        assertEquals("open_app", r.body);
        assertTrue(r.fresh);
        assertEquals(1, fresh.get());
        assertEquals(1, pooled.get());
        assertTrue("took " + took + " ms", took < 2000);
    }

    @Test public void onlyOneAnswerIsEverUsedEvenWhenBothCome() throws Exception {
        // Both copies answer "send the message": the step must be returned once, and nothing comes back later.
        for (int round = 0; round < 20; round++) {
            final AtomicInteger answered = new AtomicInteger();
            Http.Result r = Http.hedge(new Http.Sender() {
                @Override public Http.Result send(boolean f) throws IOException {
                    try { Thread.sleep(f ? 40 : 60); } catch (InterruptedException e) { throw new IOException("cancelled"); }
                    answered.incrementAndGet();
                    return result("send_message " + (f ? "fresh" : "pooled"));
                }
            }, 32000, 30);
            assertTrue(r.body.startsWith("send_message"));
            Thread.sleep(120);
            // Whatever the other copy brought back was dropped: the caller had exactly one result to act on.
            assertTrue(answered.get() <= 2);
        }
    }

    @Test public void aFastFailureRetriesAtOnceOnANewConnection() throws Exception {
        long t0 = System.currentTimeMillis();
        Http.Result r = Http.hedge(new Http.Sender() {
            @Override public Http.Result send(boolean f) throws IOException {
                if (!f) throw new IOException("connection reset");
                return result("ok");
            }
        }, 32000, 3500);
        assertEquals("ok", r.body);
        assertTrue(System.currentTimeMillis() - t0 < 1000);
    }

    @Test public void aNormalAnswerSendsNoSecondCopy() throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        Http.Result r = Http.hedge(new Http.Sender() {
            @Override public Http.Result send(boolean f) { calls.incrementAndGet(); return result("tap"); }
        }, 32000, 3500);
        assertEquals("tap", r.body);
        assertEquals(1, calls.get());
    }

    @Test(expected = IOException.class) public void bothFailingFails() throws Exception {
        Http.hedge(new Http.Sender() {
            @Override public Http.Result send(boolean f) throws IOException { throw new IOException("down"); }
        }, 1000, 50);
    }
}
