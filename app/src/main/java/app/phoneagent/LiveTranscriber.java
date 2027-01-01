package app.phoneagent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Streams microphone audio (16 kHz, 16-bit mono PCM) to Gemini's live transcription model and reports the words as
 * they are recognised. The phone never holds the server's key: Pilot's server hands out a single-use token
 * for each session. Hold-to-talk: the session marks the start and end of speech itself (no automatic pause
 * detection), so it never cuts the person off mid-sentence.
 */
final class LiveTranscriber {
    interface Listener {
        /** The words so far (final and still-changing ones together). Main thread. */
        void onText(String shown);
        /** The session ended. text is everything heard (may be empty); error is null unless something failed. Main thread. */
        void onDone(String text, String error);
    }

    static final int SAMPLE_RATE = 16000;
    private static final long END_WAIT_MS = 2600;      // after letting go, wait at most this long for the last words
    private static final long SETTLE_MS = 300;         // after a final piece arrives, wait this long for more
    private static final long STABLE_MS = 350;         // after letting go, words unchanged this long count as final
    private static final long WORDS_CAP_MS = 1200;     // with words on screen, never wait longer than this after letting go
    private static final int MAX_PENDING_BYTES = SAMPLE_RATE * 2 * 15;   // 15 s of audio while connecting

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(5, TimeUnit.SECONDS)   // a stalled network shows within about 5 s (it was 15)
            .build();

    // A token fetched ahead of time, so pressing the dot doesn't wait for the server.
    private static JSONObject spareToken;
    private static long spareAt;
    private static boolean fetching;
    private static long failedAt;   // when getting a token last failed

    /** Set once a connection with the spoken-languages hint closed before it was ready: later ones go without it. */
    static volatile boolean skipLanguages;

    /** True if the server couldn't give a voice token in the last two minutes. */
    static synchronized boolean unavailable() { return failedAt > 0 && System.currentTimeMillis() - failedAt < 20000; }

    private final Context ctx;
    private volatile Listener listener;   // null while it's a warm connection nobody uses yet
    private final Handler main = new Handler(Looper.getMainLooper());
    private final JSONArray vocabulary;

    private volatile WebSocket ws;
    private JSONObject token;
    private int urlIndex = 0;
    private volatile boolean ready, ending, finished;
    private final List<byte[]> pending = new ArrayList<byte[]>();
    private int pendingBytes = 0;
    private final StringBuilder finals = new StringBuilder();
    private String interim = "";
    private long startedAt, readyAt, firstWordsAt;

    LiveTranscriber(Context ctx, JSONArray vocabulary, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.vocabulary = vocabulary;
        this.listener = listener;
    }

    // ------------------------------------------------------------------ tokens

    /** Fetches a spare token in the background if there is no fresh one. */
    static void prefetch(final Context c, final JSONArray vocabulary) { prefetch(c, vocabulary, 0); }

    /** A failed fetch tries again after 5 s and then 15 s (one failure used to block voice for two minutes). */
    private static void prefetch(final Context c, final JSONArray vocabulary, final int attempt) {
        synchronized (LiveTranscriber.class) {
            if (fetching || (spareToken != null && fresh(spareToken))) return;
            fetching = true;
        }
        new Thread("pa-voice-token") {
            @Override public void run() {
                JSONObject t = null;
                try { t = Server.voiceToken(c, vocabulary); } catch (Exception e) { AgentLog.add("Voice: couldn't get a token ahead of time (" + e.getMessage() + ")"); }
                synchronized (LiveTranscriber.class) {
                    if (t != null) { spareToken = t; spareAt = System.currentTimeMillis(); failedAt = 0; }
                    else failedAt = System.currentTimeMillis();
                    fetching = false;
                }
                if (t == null && attempt < 2) {
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override public void run() { prefetch(c, vocabulary, attempt + 1); }
                    }, attempt == 0 ? 5000 : 15000);
                }
            }
        }.start();
    }

    private static boolean fresh(JSONObject t) {
        long exp = t.optLong("expires_at", 0);
        return exp == 0 ? System.currentTimeMillis() - spareAt < 20 * 60 * 1000L : System.currentTimeMillis() < exp - 3 * 60 * 1000L;
    }

    private static synchronized JSONObject takeSpare() {
        JSONObject t = spareToken;
        spareToken = null;
        return t != null && fresh(t) ? t : null;
    }

    // ------------------------------------------------------------------ a warm connection

    // A connection opened ahead of time (setup done, no audio yet), so the first words show without waiting for it.
    private static LiveTranscriber warm;
    /** Called when a warm connection closes before anyone used it (Gemini closes idle ones): the dot opens another. */
    static volatile Runnable warmLost;
    /** Test hook: the transcription mode to ask the server for ("verbatim"), or null for the server's choice. */
    static volatile String testMode;
    private static final long WARM_MAX_MS = 4 * 60 * 1000L;   // younger than Gemini's session limit, with room to spare
    private volatile long warmReadyAt;

    /** Test hook: the warm connection goes away without a word, as Gemini closes an idle one. */
    /** The warm one isn't needed any more (screen off, or a while since Pilot was used): it closes, so it doesn't hold a session. */
    static void closeWarm() {
        LiveTranscriber w;
        synchronized (LiveTranscriber.class) { w = warm; warm = null; }
        if (w != null) { w.cancel(); AgentLog.add("Voice: closed the warm connection (not needed now)"); }
    }

    static void testDropWarm() {
        LiveTranscriber w;
        synchronized (LiveTranscriber.class) { w = warm; warm = null; }
        if (w != null) w.cancel();
        synchronized (LiveTranscriber.class) { spareToken = null; }
        AgentLog.add("Voice: test dropped the warm connection");
    }

    /** Opens a connection ahead of time if there isn't a fresh one (it costs nothing while no audio is sent). */
    static void prewarm(Context c, JSONArray vocabulary) {
        // The old connection is cancelled and the new one started outside the class lock: a closing connection takes
        // its own lock first and then this one, so holding both here the other way round could hang the main thread.
        LiveTranscriber old, fresh;
        synchronized (LiveTranscriber.class) {
            if (warm != null && !warm.finished && (warm.warmReadyAt == 0 || System.currentTimeMillis() - warm.warmReadyAt < WARM_MAX_MS)) return;
            old = warm;
            fresh = unavailable() ? null : new LiveTranscriber(c, vocabulary, null);
            warm = fresh;
        }
        if (old != null) old.cancel();
        if (fresh != null) fresh.start();
    }

    /** A session for this listener: the warm connection if one is ready, otherwise a new one (call start() on it). */
    static LiveTranscriber obtain(Context c, JSONArray vocabulary, Listener l) {
        LiveTranscriber w, stale = null;
        String why;
        synchronized (LiveTranscriber.class) {
            w = warm;
            why = w == null ? "none" : w.finished ? "closed" : w.warmReadyAt == 0 ? "not ready yet" : System.currentTimeMillis() - w.warmReadyAt > WARM_MAX_MS ? "too old" : null;
            if (w != null && why != null) {
                // Not ready yet: it keeps connecting and this session takes it over (its audio waits, nothing is lost).
                if ("not ready yet".equals(why)) why = "connecting";
                else { stale = w; w = null; }
            }
            if (w != null) warm = null;
        }
        if (w != null && "connecting".equals(why)) {
            // (Outside the class lock: adopt takes the connection's own lock.)
            w.adopt(l);
            AgentLog.add("Voice: taking over the warm connection while it connects");
            Timing.mark("warm voice connection taken while it connects");
            return w;
        }
        if (stale != null) stale.cancel();   // a stale warm socket is closed, not left open
        if (w == null) { AgentLog.add("Voice: no warm connection to use (" + why + "), connecting now"); Timing.mark("voice connecting (no warm connection: " + why + ")"); return new LiveTranscriber(c, vocabulary, l); }
        Timing.mark("warm voice connection used");
        w.adopt(l);
        return w;
    }

    private boolean adopted;
    /** The warm connection becomes this listening session: speech goes out at once. */
    private synchronized void adopt(Listener l) {
        adopted = true;
        listener = l;
        startedAt = System.currentTimeMillis();
        AgentService svc = AgentService.get();
        if (svc != null) svc.clearHeadStarts();
        if (warmReadyAt > 0) AgentLog.add("Voice: using the warm connection (opened " + ((startedAt - warmReadyAt) / 1000) + " s ago)");
        if (RealtimeEars.enabled(ctx) && !Prefs.ears(ctx)) ears = RealtimeEars.obtain(ctx);
        // Ready: speech goes out at once. Still connecting: setupComplete sends the waiting audio, all of it at once.
        if (ready) { try { ws.send("{\"realtimeInput\":{\"activityStart\":{}}}"); } catch (Exception ignored) { } }
    }

    // ------------------------------------------------------------------ session

    /** Starts connecting. Audio given to {@link #feed} before the connection is up is kept and sent once it is. */
    /** The first request went to the agent: the realtime voice opens nothing more in this listen. */
    void firstRequestDone() { RealtimeEars e = ears; if (e != null) e.firstRequestDone(); }

    /** Realtime voice hears the same audio (null when it's off or unavailable). */
    private RealtimeEars ears;

    void start() {
        if (adopted) return;   // the warm connection is already up
        startedAt = System.currentTimeMillis();
        AgentService svc = AgentService.get();
        if (svc != null && listener != null) svc.clearHeadStarts();
        if (listener != null && RealtimeEars.enabled(ctx) && !Prefs.ears(ctx)) ears = RealtimeEars.obtain(ctx);
        new Thread("pa-voice") {
            @Override public void run() {
                try {
                    token = takeSpare();
                    if (token == null) token = Server.voiceToken(ctx, vocabulary);
                    connect();
                } catch (Exception e) {
                    synchronized (LiveTranscriber.class) { failedAt = System.currentTimeMillis(); }
                    fail("Voice is unavailable right now (" + e.getMessage() + ").");
                }
                prefetch(ctx, vocabulary);   // a token for next time
            }
        }.start();
    }

    private void connect() throws Exception {
        JSONArray urls = token.optJSONArray("urls");
        if (urls == null || urlIndex >= urls.length()) { fail("Voice is unavailable right now."); return; }
        String url = urls.getString(urlIndex) + "?access_token=" + URLEncoder.encode(token.getString("token"), "UTF-8");
        ws = HTTP.newWebSocket(new Request.Builder().url(url).build(), new Socket());
    }

    private final class Socket extends WebSocketListener {
        @Override public void onOpen(WebSocket w, Response r) {
            try {
                JSONObject cfg = token.optJSONObject("config");
                JSONObject setup = new JSONObject().put("model", token.getString("model"))
                        .put("generationConfig", new JSONObject().put("responseModalities", new JSONArray().put("TEXT")));
                if (cfg != null) {
                    if (cfg.has("inputAudioTranscription")) setup.put("inputAudioTranscription", cfg.get("inputAudioTranscription"));
                    if (cfg.has("realtimeInputConfig")) setup.put("realtimeInputConfig", cfg.get("realtimeInputConfig"));
                }
                w.send(new JSONObject().put("setup", setup).toString());
            } catch (Exception e) {
                fail("Voice setup failed: " + e.getMessage());
            }
        }

        @Override public void onMessage(WebSocket w, String text) { handle(text); }
        @Override public void onMessage(WebSocket w, ByteString bytes) { handle(bytes.utf8()); }

        @Override public void onFailure(WebSocket w, Throwable t, Response r) {
            if (finished || w != ws) return;
            int code = r == null ? 0 : r.code();
            if (reconnect("connection failed: " + t)) return;
            if (!ready && urlIndex == 0 && (code == 404 || code == 400)) {
                AgentLog.add("Voice: first address refused (" + code + "), trying the other one");
                urlIndex = 1;
                try { connect(); return; } catch (Exception ignored) { }
            }
            AgentLog.add("Voice connection failed: " + t + (code > 0 ? " (HTTP " + code + ")" : ""));
            if (ending && hasWords()) finish(null);
            else fail("Voice connection dropped. Tap me to try again.");
        }

        @Override public void onClosing(WebSocket w, int code, String reason) {
            if (finished || w != ws) return;
            if (code != 1000 && reconnect("closed by Gemini (" + code + " " + reason + ")")) return;
            if (!ready && !skipLanguages) { skipLanguages = true; AgentLog.add("Voice: closed before ready; next connections go without the language hint"); }
            AgentLog.add("Voice: closed by Gemini (" + code + " " + reason + ")");
            if (hasWords() || ending) finish(code == 1000 || hasWords() ? null : "Voice stopped: " + reason);
            else fail("Voice stopped: " + (reason == null || reason.isEmpty() ? "code " + code : reason));
        }
    }

    private void handle(String text) {
        if (finished) return;
        try {
            JSONObject m = new JSONObject(text);
            if (m.has("setupComplete")) {
                readyAt = System.currentTimeMillis();
                AgentLog.add("Voice: connected in " + (readyAt - startedAt) + " ms");
                synchronized (this) {
                    ready = true;
                    reconnecting = false;
                    if (listener == null) { warmReadyAt = readyAt; AgentLog.add("Voice: warm connection ready"); return; }
                    Timing.mark("voice ready (" + (pending.size() * 50) + " ms of speech waiting, sent at once)");
                    ws.send("{\"realtimeInput\":{\"activityStart\":{}}}");
                    for (byte[] b : pending) sendAudio(b);
                    pending.clear();
                    pendingBytes = 0;
                    if (ending) sendEnd();
                }
                return;
            }
            JSONObject sc = m.optJSONObject("serverContent");
            if (sc != null) {
                JSONObject it = sc.optJSONObject("interimInputTranscription");
                if (it != null && it.has("text")) { interim = it.optString("text"); words(); }
                JSONObject ft = sc.optJSONObject("inputTranscription");
                if (ft != null && ft.has("text")) {
                    String piece = ft.optString("text");
                    if (finals.length() > 0 && !piece.startsWith(" ") && !piece.isEmpty()) finals.append(' ');
                    finals.append(piece);
                    interim = "";
                    words();
                    if (ending) { main.removeCallbacks(endNow); main.postDelayed(endNow, SETTLE_MS); }
                }
                if (ending && (sc.optBoolean("turnComplete", false) || sc.optBoolean("generationComplete", false)) && hasWords()) {
                    main.removeCallbacks(endNow);
                    main.postDelayed(endNow, 120);
                }
            }
        } catch (Exception e) {
            AgentLog.add("Voice: odd message (" + e.getMessage() + ")");
        }
    }

    private volatile long lastTextAt, endAt;
    private String lastShown = "";

    private void words() {
        String now = shown();
        if (!now.equals(lastShown)) {
            lastShown = now; lastTextAt = System.currentTimeMillis();
            // Tests: when Gemini's words arrive, so the delay can be split into Gemini's part and the bubble's.
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST words arrive: " + now);
        }
        if (ears != null) ears.heard(now);
        if (firstWordsAt == 0) {
            firstWordsAt = System.currentTimeMillis();
            Timing.mark("first words from the transcriber");
            AgentLog.add("Voice: first words after " + (firstWordsAt - startedAt) + " ms");
        }
        final String shown = shown();
        final Listener l = listener;
        if (l != null) main.post(new Runnable() { @Override public void run() { if (!finished) l.onText(shown); } });
    }

    private boolean hasWords() { return !shown().isEmpty(); }

    private String shown() {
        String f = finals.toString().trim(), i = interim.trim();
        String now = (f + (f.isEmpty() || i.isEmpty() ? "" : " ") + i).trim();
        // After a reconnect the words are heard again from the start: the old ones stay until the new ones catch up.
        if (carried != null) { if (now.length() >= carried.length()) carried = null; else return carried; }
        return now;
    }

    // ------------------------------------------------------------------ a dropped connection mid-sentence

    private static final int MAX_SENT_BYTES = SAMPLE_RATE * 2 * 60;   // the last minute of speech, to replay
    private final List<byte[]> sent = new ArrayList<byte[]>();
    private int sentBytes, reconnects;
    private volatile boolean reconnecting;
    private volatile String carried;

    /**
     * The connection dropped while they talk (a stalled network: Dec 31, "no pong within 15000ms"): connect again
     * once and send everything they said so far, at once, so no word is lost. False if it can't (it then ends as before).
     */
    private synchronized boolean reconnect(String why) {
        if (listener == null || finished || ending || reconnects >= 3) return false;
        // Not connected yet: only a lost internet is worth waiting out (a refused address has its own fallback).
        if (!ready && !reconnecting && Net.online(ctx)) return false;
        reconnects++;
        AgentLog.add("Voice: " + why + "; connecting again and sending the " + (sentBytes / 32) + " ms said so far");
        Timing.mark("voice reconnecting");
        carried = shown();
        List<byte[]> replay = new ArrayList<byte[]>(sent);
        replay.addAll(pending);
        pending.clear(); pending.addAll(replay);
        pendingBytes = 0; for (byte[] b : pending) pendingBytes += b.length;
        sent.clear(); sentBytes = 0;
        finals.setLength(0); interim = "";
        ready = false;
        final WebSocket old = ws;
        ws = null;
        if (old != null) { try { old.cancel(); } catch (Exception ignored) { } }
        reconnecting = true;
        new Thread("pa-voice-again") {
            @Override public void run() {
                try {
                    // No connection (a lift, a tunnel): the mic keeps going and its sound waits; connect once it's back.
                    if (!Net.online(ctx)) {
                        AgentLog.add("Voice: no internet; still listening, connecting when it's back");
                        long w = Net.waitOnline(ctx, 60000, new java.util.function.BooleanSupplier() {
                            @Override public boolean getAsBoolean() { return !finished && !ending; } });
                        if (w < 0) { fail("Voice connection dropped. Tap me to try again."); return; }
                        AgentLog.add("Voice: internet back after " + w + " ms");
                        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST voice back after a lost connection");
                    }
                    JSONObject t = takeSpare();
                    if (t == null) t = Server.voiceToken(ctx, vocabulary);
                    synchronized (LiveTranscriber.this) { token = t; urlIndex = 0; }
                    connect();
                } catch (Exception e) {
                    fail("Voice connection dropped. Tap me to try again.");
                }
                prefetch(ctx, vocabulary);
            }
        }.start();
        return true;
    }

    /** More audio from the microphone (or a test file). Any thread. */
    synchronized void feed(byte[] pcm, int len) {
        if (finished || ending) return;
        if (ears != null) ears.feed(pcm, len);
        byte[] b = new byte[len];
        System.arraycopy(pcm, 0, b, 0, len);
        if (ready) { sendAudio(b); return; }
        // While connecting (or waiting for the internet), the newest 15 s are kept.
        while (pendingBytes + len > MAX_PENDING_BYTES && !pending.isEmpty()) pendingBytes -= pending.remove(0).length;
        pending.add(b);
        pendingBytes += len;
    }

    private void sendAudio(byte[] b) {
        if (listener != null && sentBytes < MAX_SENT_BYTES) { sent.add(b); sentBytes += b.length; }
        try {
            String data = Base64.encodeToString(b, Base64.NO_WRAP);
            ws.send("{\"realtimeInput\":{\"audio\":{\"data\":\"" + data + "\",\"mimeType\":\"audio/pcm;rate=" + SAMPLE_RATE + "\"}}}");
        } catch (Exception ignored) { }
    }

    private void sendEnd() {
        try {
            ws.send("{\"realtimeInput\":{\"activityEnd\":{}}}");
            ws.send("{\"realtimeInput\":{\"audioStreamEnd\":true}}");
        } catch (Exception ignored) { }
    }

    /** The finger is lifted: no more audio; wait briefly for the last words, then report. */
    synchronized void end() {
        if (finished || ending) return;
        ending = true;
        endAt = System.currentTimeMillis();
        if (ears != null) ears.end();
        if (ready) sendEnd();
        main.postDelayed(endNow, ready ? END_WAIT_MS : END_WAIT_MS + 2500);
        main.postDelayed(stableCheck, STABLE_MS);
    }

    /**
     * After letting go: once words are on screen and haven't changed for STABLE_MS, they are the request
     * (at most WORDS_CAP_MS). Waiting the full END_WAIT_MS for Gemini's last message made the bubble feel slow.
     */
    private final Runnable stableCheck = new Runnable() {
        @Override public void run() {
            if (finished) return;
            long now = System.currentTimeMillis();
            if (hasWords() && (now - Math.max(lastTextAt, endAt) >= STABLE_MS || now - endAt >= WORDS_CAP_MS)) { finish(null); return; }
            main.postDelayed(this, 80);
        }
    };

    private final Runnable endNow = new Runnable() {
        @Override public void run() { finish(null); }
    };

    /** Drops the session without reporting anything. */
    synchronized void cancel() {
        if (ears != null) ears.cancel();
        finished = true;
        main.removeCallbacks(endNow);
        main.removeCallbacks(stableCheck);
        if (ws != null) ws.cancel();
    }

    private void fail(String error) { finish(error); }

    private synchronized void finish(final String error) {
        if (finished) return;
        finished = true;
        if (listener == null) {   // a warm connection that closed before anyone used it
            synchronized (LiveTranscriber.class) { if (warm == this) warm = null; }
            if (ws != null) { try { ws.close(1000, "done"); } catch (Exception ignored) { } }
            AgentLog.add("Voice: warm connection closed" + (error != null ? " (" + error + ")" : ""));
            Runnable lost = warmLost;
            if (lost != null) main.postDelayed(lost, 1000);   // a new one, so the next tap isn't cold (VoiceDot spaces them out)
            return;
        }
        main.removeCallbacks(endNow);
        main.removeCallbacks(stableCheck);
        final String text = shown();
        if (ws != null) { try { ws.close(1000, "done"); } catch (Exception ignored) { } }
        // Transcription failed (or never got going): close the realtime connection too, so it doesn't keep costing.
        if (ears != null && (error != null || endAt == 0)) ears.cancel();
        if (endAt > 0) {
            String m = "Voice: let go to final words in " + (System.currentTimeMillis() - endAt) + " ms (last new words "
                    + (lastTextAt > endAt ? "+" + (lastTextAt - endAt) + " ms after letting go)" : "came before letting go)");
            AgentLog.add(m);
            android.util.Log.i("PhoneAgent", "TEST " + m);
        }
        AgentLog.add("Voice: finished after " + (System.currentTimeMillis() - startedAt) + " ms"
                + (error != null ? " with a problem: " + error : ""));
        main.post(new Runnable() { @Override public void run() { listener.onDone(text, text.isEmpty() ? error : null); } });
    }
}
