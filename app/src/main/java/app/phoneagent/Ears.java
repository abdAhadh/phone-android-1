package app.phoneagent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * v0.11: Pilot's ears. One voice AI (Gemini Live 1, through Pilot's server) hears everything the mic hears and
 * decides what the person wants, whether they spoke to Pilot at all, and whether they said yes, no or stop. It never
 * touches the phone: each of its calls goes to {@link Sink}, and the hands (the agent) do the work.
 *
 * The session opens when listening starts and stays open for follow-ups. Before the server's time limit it opens the
 * next session at a quiet moment and fills it in from the task record, so nothing the person says is lost. If the
 * ears can't be reached, {@link #up()} is false and Pilot goes on with the running words alone.
 */
final class Ears {
    interface Sink {
        void onRequest(Ears e, String goal, String said, String kind, double sure);
        void onAnswer(Ears e, String to, boolean yes, String said);
        void onStop(Ears e, String said);
        void onNotForMe(Ears e, String heard);
        void onSay(Ears e, String text);
        /** The ears can't be reached any more (after retrying). Pilot goes on without them. */
        void onLost(Ears e, String why);
    }

    static final int SAMPLE_RATE = 16000;
    private static final int MAX_PENDING_BYTES = SAMPLE_RATE * 2 * 15;   // 15 s of sound while connecting
    private static final long READY_LIMIT_MS = 5000;    // no session after this: try once more, then give up
    private static final long QUIET_FOR_MOVE_MS = 700;
    private static final long RETIRE_MS = 6000;   // how long the old session keeps hearing after a move
    private Link retiring;
    /** When the ears last showed they heard speech (their own detection, or words). */
    volatile long lastSpeechAt;

    boolean heardSince(long t) { return lastSpeechAt >= t; }
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .build();

    private final Context ctx;
    private final Sink sink;
    private volatile String apps = "", openApp = "";
    private final java.util.function.Supplier<List<String>> record;

    private Link link;          // the session in use
    private Link next;          // the session that takes over before the time limit
    private volatile boolean ended;
    private int failures;
    private long lastLoudAt;
    private String lastGoal = "";
    private long lastGoalAt;

    /** record: short lines that fill a new session in (what was asked, what the hands did, what is held). */
    Ears(Context ctx, Sink sink, java.util.function.Supplier<List<String>> record) {
        this.ctx = ctx.getApplicationContext();
        this.sink = sink;
        this.record = record;
    }

    /** Opens the first session. apps: the installed apps' names; openApp: the app on screen. */
    synchronized void open(String apps, String openApp) {
        this.apps = apps == null ? "" : apps;
        this.openApp = openApp == null ? "" : openApp;
        if (link == null && !ended) link = new Link(false);
        main.removeCallbacks(keepGoing);
        main.postDelayed(keepGoing, 100);
    }

    /** Gemini misses words that come after a gap in the sound (a replay of a deaf session showed it), so while the
     *  ears are open and the mic sends nothing (pilot not listening, between requests), they get quiet instead. */
    private static final byte[] QUIET = new byte[3200];
    private volatile long lastFedAt;
    private final Runnable keepGoing = new Runnable() { @Override public void run() {
        if (ended) return;
        if (System.currentTimeMillis() - lastFedAt > 250) { feedRaw(QUIET, QUIET.length, false); }
        main.postDelayed(this, 100);
    } };

    /** True while a session is ready to hear (or being set up after a short drop). */
    synchronized boolean up() { return !ended && link != null && !link.dead; }

    /** More sound from the mic. loud: the mic heard speech in this piece (used only to pick a quiet moment). */
    void feed(byte[] pcm, int len, boolean loud) {
        lastFedAt = System.currentTimeMillis();
        // Gemini hears 100 ms pieces better than the mic's 50 ms ones, and hears nothing after a faint steady hiss
        // (the emulator's mic, peak 8), while digital quiet works: a replay of a missed session showed both. So the
        // sound goes in 100 ms pieces, and a piece far below any voice (peak under 64 of 32767) goes as quiet.
        java.util.List<byte[]> ready = new java.util.ArrayList<byte[]>();
        boolean anyLoud;
        synchronized (this) {
            pieceLoud |= loud;
            anyLoud = pieceLoud;
            int at = 0;
            while (at < len) {
                int n = Math.min(piece.length - pieceLen, len - at);
                System.arraycopy(pcm, at, piece, pieceLen, n);
                pieceLen += n; at += n;
                if (pieceLen == piece.length) { ready.add(piece.clone()); pieceLen = 0; pieceLoud = false; }
            }
        }
        for (byte[] out : ready) {
            if (peak(out, out.length) < 64) java.util.Arrays.fill(out, (byte) 0);
            feedRaw(out, out.length, anyLoud);
        }
    }

    private final byte[] piece = new byte[3200];
    private int pieceLen;
    private boolean pieceLoud;

    private static int peak(byte[] b, int len) {
        int p = 0;
        for (int i = 0; i + 1 < len; i += 2) { int v = Math.abs((short) ((b[i] & 0xff) | (b[i + 1] << 8))); if (v > p) p = v; }
        return p;
    }

    private void feedRaw(byte[] pcm, int len, boolean loud) {
        Link l, n;
        synchronized (this) {
            if (ended) return;
            if (loud) lastLoudAt = System.currentTimeMillis();
            l = link; n = next;
            if (n != null && n.ready && System.currentTimeMillis() - lastLoudAt > QUIET_FOR_MOVE_MS) { swap(); l = link; n = null; }
        }
        Link r = retiring;
        if (l != null) l.audio(pcm, len);
        if (n != null) n.audio(pcm, len);
        if (r != null && r != l) r.audio(pcm, len);
    }

    /** Something that happened on the phone, so the ears understand follow-ups ("no, the other one"). */
    void note(String text) {
        Link l;
        synchronized (this) { l = link; if (next != null) next.send(msg("note", "text", text)); }
        if (l != null) l.send(msg("note", "text", text));
    }

    /** Something the ears must know before the user's next words (a held step, a question): the gateway takes no
     *  update to a running session, so a fresh session opens with it in its setup and takes over at a quiet moment,
     *  as before the time limit. The old session hears until then. */
    void refresh(String why) {
        synchronized (this) {
            if (ended || link == null) return;
            if (next != null) next.close();
            next = new Link(true);
        }
        AgentLog.add("Ears: fresh session for " + why);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears fresh session: " + why);
    }

    void setOpenApp(String app) { openApp = app == null ? "" : app; }

    /** Closes the ears for good. */
    synchronized void end() {
        if (ended) return;
        ended = true;
        main.removeCallbacks(keepGoing);
        if (link != null) link.close();
        if (next != null) next.close();
        if (retiring != null) retiring.close();
        link = null; next = null; retiring = null;
    }

    private synchronized void swap() {
        final Link old = link;
        link = next;
        next = null;
        // The old session keeps hearing for a few seconds: a new one can miss words in its first moments, and the
        // same words heard by both are dropped as a repeat (or are the same answer).
        if (retiring != null) retiring.close();
        retiring = old;
        if (old != null) main.postDelayed(new Runnable() { @Override public void run() {
            synchronized (Ears.this) { if (retiring == old) retiring = null; }
            old.close();
        } }, RETIRE_MS);
        AgentLog.add("Ears: moved to a new session");
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears moved to a new session");
    }

    /** The same request, with nothing new, is dropped: the ears sometimes call twice for one sentence. */
    private synchronized boolean repeat(String goal, String kind) { return repeat(goal, kind, 20000); }

    private synchronized boolean repeat(String goal, String kind, long withinMs) {
        String g = (kind + ":" + goal).toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}:]+", " ").trim();
        long now = System.currentTimeMillis();
        boolean same = g.equals(lastGoal) && now - lastGoalAt < withinMs;
        lastGoal = g; lastGoalAt = now;
        return same;
    }

    private static String msg(String type, String k, String v) {
        try { return new JSONObject().put("type", type).put(k, v).toString(); } catch (Exception e) { return "{}"; }
    }

    private String url() {
        String base = Server.base(ctx);
        return base.replaceFirst("^http", "ws") + "/api/v1/voice/live" + (Tests.on() ? "?debug=1" : "");
    }

    /** One WebSocket session with the server. */
    private final class Link extends WebSocketListener {
        final boolean refill;
        volatile WebSocket ws;
        volatile boolean open, ready, dead;
        final ArrayDeque<Object> pending = new ArrayDeque<Object>();
        int pendingBytes;
        final long startedAt = System.currentTimeMillis();

        Link(boolean refill) {
            this.refill = refill;
            final Link me = this;
            new Thread(new Runnable() { @Override public void run() {
                try {
                    Request.Builder rb = new Request.Builder().url(url());
                    for (Map.Entry<String, String> h : new Route(ctx).auth().entrySet()) rb.header(h.getKey(), h.getValue());
                    ws = HTTP.newWebSocket(rb.build(), me);
                } catch (Exception e) { failed("couldn't connect (" + e.getMessage() + ")"); }
            } }, "pilot-ears").start();
            Timing.mark(refill ? "ears: next session opening" : "ears: opening");
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() { if (!ready && !dead) failed("no session after " + READY_LIMIT_MS / 1000 + " s"); }
            }, READY_LIMIT_MS);
        }

        // Test builds keep what each session was sent (synthetic test sound), so a session that heard nothing can be
        // replayed against the server alone.
        private java.io.OutputStream dump; private java.io.Writer dumpTimes; private long dumpBytes;
        private void dump(byte[] pcm, int len) {
            if (!Tests.on()) return;
            try {
                if (dump == null) {
                    java.io.File dir = new java.io.File(ctx.getExternalFilesDir(null), "ears");
                    dir.mkdirs();
                    String n = "s" + startedAt;
                    dump = new java.io.FileOutputStream(new java.io.File(dir, n + ".pcm"));
                    dumpTimes = new java.io.FileWriter(new java.io.File(dir, n + ".txt"));
                }
                dump.write(pcm, 0, len);
                dumpTimes.write((System.currentTimeMillis() - startedAt) + " " + dumpBytes + " " + len + (ready ? " r" : "") + "\n");
                dumpBytes += len;
                if (dumpBytes % (32000 * 2) < len) { dump.flush(); dumpTimes.flush(); }
            } catch (Exception ignored) { }
        }

        void audio(byte[] pcm, int len) {
            dump(pcm, len);
            ByteString b = ByteString.of(pcm, 0, len);
            synchronized (this) {
                if (dead) return;
                if (!open) {
                    if (pendingBytes + len > MAX_PENDING_BYTES) return;
                    pending.add(b); pendingBytes += len; return;
                }
            }
            ws.send(b);
        }

        void send(String text) {
            synchronized (this) {
                if (dead) return;
                if (!open) { pending.add(text); return; }
            }
            ws.send(text);
        }

        void close() {
            dead = true;
            try { if (dump != null) { dump.close(); dumpTimes.close(); } } catch (Exception ignored) { }
            WebSocket w = ws;
            if (w != null) { try { w.send("{\"type\":\"end\"}"); } catch (Exception ignored) { } w.close(1000, "done"); }
        }

        @Override public void onOpen(WebSocket w, Response r) {
            try {
                JSONObject start = new JSONObject().put("type", "start").put("apps", apps).put("open_app", openApp);
                JSONArray notes = new JSONArray();
                List<String> rec = refill && record != null ? record.get() : null;
                if (rec != null) for (String s : rec) notes.put(s);
                start.put("notes", notes);
                w.send(start.toString());
                if (Tests.on()) AgentLog.add("Ears: start sent (" + apps.length() + " chars of apps, " + notes.length() + " notes, open app " + openApp + ")");
            } catch (Exception ignored) { }
            synchronized (this) {
                open = true;
                for (Object o : pending) { if (o instanceof ByteString) w.send((ByteString) o); else w.send((String) o); }
                pending.clear(); pendingBytes = 0;
            }
        }

        @Override public void onMessage(WebSocket w, String text) {
            JSONObject m;
            try { m = new JSONObject(text); } catch (Exception e) { return; }
            String type = m.optString("type");
            if ("ready".equals(type)) {
                ready = true; failures = 0;
                Timing.once("ears ready");
                AgentLog.add("Ears: ready (" + m.optString("model") + ", " + (System.currentTimeMillis() - startedAt) + " ms)");
                return;
            }
            if ("closing".equals(type)) {
                synchronized (Ears.this) { if (link == this && next == null && !ended) next = new Link(true); }
                return;
            }
            if ("closed".equals(type)) { gone(m.optString("why")); return; }
            if ("error".equals(type)) { AgentLog.add("Ears: " + m.optString("message")); return; }
            if ("gw".equals(type)) { AgentLog.add("Ears gateway: " + m.optString("event") + " " + m.optString("body")); return; }
            if ("speech".equals(type) || "heard".equals(type)) lastSpeechAt = System.currentTimeMillis();
            if ("speech".equals(type)) return;
            if ("heard".equals(type)) {
                if (m.optBoolean("final") && Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears heard: " + m.optString("text"));
                return;
            }
            if (!"call".equals(type)) return;
            final String id = m.optString("id"), name = m.optString("name");
            JSONObject a = m.optJSONObject("args");
            if (a == null) a = new JSONObject();
            synchronized (Ears.this) { if (link != this && next != this) return; }
            if (next == this && !ready) return;
            AgentLog.add("Ears: " + name + " " + a);
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears " + name + " " + a);
            String out = "ok";
            if ("request".equals(name)) {
                String goal = a.optString("goal"), kind = a.optString("kind", "new");
                if (repeat(goal, kind)) { out = "already passed on"; AgentLog.add("Ears: same request again, dropped"); }
                else sink.onRequest(Ears.this, goal, a.optString("said"), kind, a.optDouble("sure", 1.0));
            } else if ("answer".equals(name)) {
                // Two sessions can hear the same answer while one takes over from the other: it counts once.
                if (repeat(a.optString("to") + " " + a.optBoolean("yes", false), "answer", RETIRE_MS + 1000)) { out = "already passed on"; AgentLog.add("Ears: same answer again, dropped"); }
                else sink.onAnswer(Ears.this, a.optString("to"), a.optBoolean("yes", false), a.optString("said"));
            }
            else if ("stop".equals(name)) { if (repeat("stop", "stop", 3000)) out = "already passed on"; else sink.onStop(Ears.this, a.optString("said")); }
            else if ("not_for_me".equals(name)) sink.onNotForMe(Ears.this, a.optString("heard"));
            else if ("say".equals(name)) sink.onSay(Ears.this, a.optString("text"));
            else out = "unknown tool";
            try { w.send(new JSONObject().put("type", "result").put("id", id).put("output", out).toString()); } catch (Exception ignored) { }
        }

        @Override public void onFailure(WebSocket w, Throwable t, Response r) {
            failed((r != null ? "HTTP " + r.code() + " " : "") + (t == null ? "" : t.getMessage()));
        }

        @Override public void onClosed(WebSocket w, int code, String reason) { gone("closed " + code); }

        private void failed(String why) {
            if (dead) return;
            dead = true;
            try { if (ws != null) ws.cancel(); } catch (Exception ignored) { }
            AgentLog.add("Ears: " + why);
            replace(this, why);
        }

        private void gone(String why) {
            if (dead) return;
            dead = true;
            replace(this, why);
        }
    }

    /** A session ended or failed: the next one takes over, a new one opens, or (after two tries) the ears are lost. */
    private void replace(Link l, String why) {
        boolean lost = false;
        synchronized (this) {
            if (ended) return;
            if (next == l) { next = null; return; }
            if (link != l) return;
            if (next != null && next.ready) { swap(); return; }
            failures++;
            if (failures <= 2) { link = new Link(true); AgentLog.add("Ears: opening again (" + why + ")"); }
            else { link = null; lost = true; }
        }
        if (lost) sink.onLost(this, why);
    }
}
