package app.phoneagent;

import android.content.Context;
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

/**
 * Realtime voice: while the person talks, the same microphone audio also goes to a Gemini Live model that hears
 * the audio itself (no transcript in between). Every second of speech is a short turn, so the model can answer
 * mid-sentence; once the intent is clear it calls one navigation tool (open an app, a link or a settings page) and
 * Pilot runs it at once. The main agent then carries on from that screen. If anything here fails, nothing changes:
 * the transcript path works as before.
 */
final class RealtimeEars {
    private static final long TURN_MS = 1000;          // a new turn after this much audio
    private static final int SAMPLE_RATE = 16000;
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(5, TimeUnit.SECONDS).build();

    private final Context ctx;
    private volatile WebSocket ws;
    private volatile boolean ready, ending, closed, acted;
    private volatile int steps;
    private volatile String lastName = "";
    private final List<byte[]> pending = new ArrayList<byte[]>();
    private long startedAt, audioSinceTurn, audioTotal;
    private JSONObject token;
    private int urlIndex;
    private String model = "";

    RealtimeEars(Context ctx) {
        this.ctx = ctx;
        AgentService s = AgentService.get();
        duringTask = s != null && s.isRunning();
    }
    /** Started while a task was already running: the words are for that task, so nothing is opened under it. */
    private volatile boolean duringTask;
    /**
     * Tap to talk keeps this connection after the first request. Later words may be a TV or people nearby, and they
     * are judged first (ForMe), so only the first request gets a head start (Jan 1 test: background talk about the
     * weather opened a web search).
     */
    private volatile boolean firstDone;
    void firstRequestDone() { firstDone = true; }
    private final java.util.Set<String> noted = new java.util.HashSet<String>();

    // ---- a warm connection (Dec 31: realtime voice was ready 7.1 s after the tap, too late to act mid-sentence)

    private static RealtimeEars warm;
    private static final long WARM_MAX_MS = 4 * 60 * 1000L;
    private volatile boolean warmOnly;
    private volatile long readyAt;

    /** Opens one ahead of time, set up and listening for nothing: it costs nothing until audio is sent. */
    static void prewarm(Context c) {
        if (!enabled(c)) return;
        RealtimeEars old, fresh;
        synchronized (RealtimeEars.class) {
            if (warm != null && !warm.closed && (warm.readyAt == 0 || System.currentTimeMillis() - warm.readyAt < WARM_MAX_MS)) return;
            old = warm;
            fresh = new RealtimeEars(c.getApplicationContext());
            fresh.warmOnly = true;
            warm = fresh;
        }
        if (old != null) old.close();
        fresh.start();
    }

    /** The warm one isn't needed any more: it closes, so it doesn't hold a session. */
    static void closeWarm() {
        RealtimeEars w;
        synchronized (RealtimeEars.class) { w = warm; warm = null; }
        if (w != null) w.close();
    }

    static void testDropWarm() {
        RealtimeEars w;
        synchronized (RealtimeEars.class) { w = warm; warm = null; spare = null; }
        if (w != null) w.close();
    }

    /** For a new listening session: the warm one (ready or still connecting), or a new one. */
    static RealtimeEars obtain(Context c) {
        RealtimeEars w, stale = null;
        synchronized (RealtimeEars.class) {
            w = warm;
            warm = null;
            if (w != null && (w.closed || (w.readyAt > 0 && System.currentTimeMillis() - w.readyAt > WARM_MAX_MS))) { stale = w; w = null; }
        }
        if (stale != null) stale.close();
        if (w == null) {
            Timing.mark("realtime voice connecting (no warm connection)");
            RealtimeEars r = new RealtimeEars(c);
            r.start();
            return r;
        }
        w.adopt();
        return w;
    }

    private synchronized void adopt() {
        warmOnly = false;
        startedAt = System.currentTimeMillis();
        AgentService s = AgentService.get();
        duringTask = s != null && s.isRunning();
        Timing.mark(ready ? "warm realtime voice used" : "warm realtime voice taken while it connects");
        if (ready) { try { ws.send("{\"realtimeInput\":{\"activityStart\":{}}}"); } catch (Exception ignored) { } }
    }

    /** The words the transcriber has heard so far, to check each head start against (no acting on noise). */
    private volatile String heard = "";
    void heard(String words) { if (words != null) heard = words; }

    /** True if the request words name what the tool would open (an app name, a settings page, a search word). */
    /** The note for the agent when the voice heard an app name that the words don't have. */
    static String heardAppNote(String app, String words) {
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST ears heard note: " + app);
        return "Pilot's voice, which hears the audio itself, heard the app as \"" + app + "\", but the speech to text "
                + "wrote \"" + (words == null ? "" : words.trim()) + "\". Nothing was opened. Either can be wrong. The voice "
                + "can only name installed apps, so when they asked for an app that isn't installed it names the closest "
                + "installed one instead; the speech to text can write a less common name as a common word or a "
                + "better-known app. Judge from the installed apps and the whole request which app they said";
    }

    static boolean matches(String name, JSONObject args, String words) {
        String w = " " + words.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", " ") + " ";
        if (w.trim().split("\\s+").length < 2) return false;
        java.util.List<String> keys = new java.util.ArrayList<String>();
        if ("open_app".equals(name)) {
            for (String k : args.optString("app_name").toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+")) keys.add(k);
        } else if ("open_settings".equals(name)) {
            keys.add("setting"); keys.add("settings");
            for (String k : args.optString("page").toLowerCase(java.util.Locale.ROOT).split("[_ ]+")) keys.add(k);
        } else if ("open_url".equals(name)) {
            String u = args.optString("url");
            int q = u.indexOf('?');
            String query = q >= 0 ? android.net.Uri.decode(u.substring(q + 1).replaceAll("[a-z_]+=", " ").replace('+', ' ')) : u;
            for (String k : query.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+")) keys.add(k);
            for (String site : new String[]{"youtube", "maps", "flights", "weather"}) if (u.contains(site)) keys.add(site);
        }
        for (String k : keys) {
            if (k.length() < 3 || k.matches("google|www|com|https|http|search|the|and|for|open|app")) continue;
            if (w.contains(" " + k) || (k.length() >= 5 && w.contains(k.substring(0, k.length() - 1)))) return true;
        }
        return false;
    }

    static boolean enabled(Context c) { return Prefs.realtimeVoice(c); }

    // A token fetched ahead of time, so the next hold connects at once (each token works once, for 30 minutes).
    private static JSONObject spare;
    private static long spareAt;
    private static volatile boolean fetching;

    static void prefetch(final Context c) {
        if (!enabled(c) || fetching) return;
        synchronized (RealtimeEars.class) { if (spare != null && System.currentTimeMillis() - spareAt < 20 * 60 * 1000L) return; }
        fetching = true;
        new Thread("pa-ears-token") {
            @Override public void run() {
                try {
                    JSONObject t = Server.realtimeToken(c, apps());
                    synchronized (RealtimeEars.class) { spare = t; spareAt = System.currentTimeMillis(); }
                } catch (Exception ignored) {
                } finally { fetching = false; }
            }
        }.start();
    }

    private static synchronized JSONObject takeSpare() {
        JSONObject t = spare;
        spare = null;
        return t != null && System.currentTimeMillis() - spareAt < 20 * 60 * 1000L ? t : null;
    }

    private static JSONArray apps() {
        JSONArray apps = new JSONArray();
        AgentService s = AgentService.get();
        if (s != null) for (String[] a : s.launcherApps()) apps.put(a[0]);
        return apps;
    }

    void start() {
        startedAt = System.currentTimeMillis();
        new Thread("pa-ears") {
            @Override public void run() {
                try {
                    token = takeSpare();
                    if (token == null) token = Server.realtimeToken(ctx, apps());
                    model = token.optString("model");
                    connect();
                } catch (Exception e) {
                    AgentLog.add("Realtime voice: unavailable (" + e.getMessage() + "); using the transcript only");
                    closed = true;
                }
                prefetch(ctx);   // for next time
            }
        }.start();
    }

    private void connect() throws Exception {
        JSONArray urls = token.optJSONArray("urls");
        if (closed || urls == null || urlIndex >= urls.length()) { closed = true; return; }
        String url = urls.getString(urlIndex) + "?access_token=" + URLEncoder.encode(token.getString("token"), "UTF-8");
        ws = HTTP.newWebSocket(new Request.Builder().url(url).build(), new Listener());
    }

    private final class Listener extends WebSocketListener {
        @Override public void onOpen(WebSocket w, Response r) {
            try { w.send(new JSONObject().put("setup", token.getJSONObject("setup")).toString()); } catch (Exception ignored) { }
        }
        @Override public void onMessage(WebSocket w, String text) { handle(text); }
        @Override public void onMessage(WebSocket w, okio.ByteString b) { handle(b.utf8()); }
        @Override public void onFailure(WebSocket w, Throwable t, Response r) {
            if (closed) return;
            if (!ready && urlIndex == 0) {
                urlIndex++;
                try { connect(); return; } catch (Exception ignored) { }
            }
            AgentLog.add("Realtime voice: connection failed (" + t.getMessage() + "); using the transcript only");
            closed = true;
            warmGone();
        }
        @Override public void onClosed(WebSocket w, int code, String reason) { closed = true; warmGone(); }
        @Override public void onClosing(WebSocket w, int code, String reason) { if (warmOnly) { closed = true; warmGone(); } }
    }

    private void handle(String text) {
        if (closed) return;
        try {
            JSONObject m = new JSONObject(text);
            if (m.has("setupComplete")) {
                synchronized (this) {
                    ready = true;
                    if (warmOnly) { readyAt = System.currentTimeMillis(); AgentLog.add("Realtime voice: warm connection ready"); return; }
                    AgentLog.add("Realtime voice: " + model.replace("models/", "") + " listening, ready in "
                            + (System.currentTimeMillis() - startedAt) + " ms");
                    Timing.mark("realtime voice ready");
                    ws.send("{\"realtimeInput\":{\"activityStart\":{}}}");
                    for (byte[] b : pending) send(b);
                    pending.clear();
                    if (ending) sendEnd();
                }
                return;
            }
            JSONObject tc = m.optJSONObject("toolCall");
            if (tc != null) {
                JSONArray calls = tc.optJSONArray("functionCalls");
                JSONArray responses = new JSONArray();
                for (int i = 0; calls != null && i < calls.length(); i++) {
                    JSONObject f = calls.getJSONObject(i);
                    String result = run(f.optString("name"), f.optJSONObject("args"));
                    responses.put(new JSONObject().put("id", f.optString("id")).put("name", f.optString("name"))
                            .put("response", new JSONObject().put("result", result)));
                }
                ws.send(new JSONObject().put("toolResponse", new JSONObject().put("functionResponses", responses)).toString());
                return;
            }
            JSONObject u = m.optJSONObject("usageMetadata");
            if (u != null) lastUsage = u;
        } catch (Exception e) {
            AgentLog.add("Realtime voice: odd message (" + e.getMessage() + ")");
        }
    }

    private volatile JSONObject lastUsage;

    /** Runs one head-start step. Only the first one runs; later ones are left to the agent. */
    private String run(String name, JSONObject args) {
        if (args == null) args = new JSONObject();
        final AgentService s = AgentService.get();
        if (s == null) return "Not run.";
        // At most two head-start steps: the first place, and once a sharper search (weather, then weather in Bangalore).
        // Also settings first, then the page inside it once it is named (settings, then display).
        boolean sharper = ("open_url".equals(name) && "open_url".equals(lastName))
                || ("open_settings".equals(name) && "open_settings".equals(lastName) && !"main".equals(args.optString("page", "main")));
        if (steps >= 2 || (acted && !sharper)) return "Not run: the phone is already on its way. Say wait.";
        if (s.phoneLocked()) return "Not run: the phone is locked.";
        if (duringTask) return "Not run: a task is already running on the phone. Say wait.";
        if (firstDone) return "Not run: the request was already handed over. Say wait.";
        // Only act on what the person really said: the transcript must name it (within 1.5 s), so background
        // noise or a misheard word never opens anything.
        long until = System.currentTimeMillis() + 1500;
        while (!matches(name, args, heard) && System.currentTimeMillis() < until && !closed) {
            try { Thread.sleep(100); } catch (InterruptedException ignored) { break; }
        }
        if (!matches(name, args, heard)) {
            AgentLog.add("Realtime voice: ignored " + name + " " + args + " (not in your words: \"" + heard + "\")");
            android.util.Log.i("PhoneAgent", "TEST realtime ignored " + name + " " + args);
            // It hears the audio, the transcript is only a guess at it, and a less common app name is often written
            // as a common word or a better-known app (Jan 1: Swish written as Swiggy). So the agent, which has the
            // whole app list, is told what the voice heard and judges which app they meant.
            if ("open_app".equals(name) && !args.optString("app_name").isEmpty() && noted.add(args.optString("app_name")))
                s.noteHeadStart(heardAppNote(args.optString("app_name"), heard));
            return "Not run: that doesn't match what the user said. Say wait.";
        }
        long heard = audioTotal * 1000 / (SAMPLE_RATE * 2);
        String out;
        if ("open_app".equals(name)) out = s.openApp(args.optString("app_name"));
        else if ("open_url".equals(name)) out = s.openUrl(args.optString("url"));
        else if ("open_settings".equals(name)) out = s.openSettings(args.optString("page"));
        else return "Not run: unknown tool.";
        boolean ok = out != null && (out.startsWith("Opened") || out.startsWith("OK"));
        if (ok) { acted = true; steps++; lastName = name; Timing.once("first action (" + name + " by realtime voice" + (ending ? "" : ", while you were still talking") + ")"); }
        String line = name + " " + args + (ending ? " just after you let go" : " while you were still talking")
                + ", " + (System.currentTimeMillis() - startedAt) + " ms after you started (" + heard + " ms of speech heard)";
        AgentLog.add("Realtime voice: " + line);
        android.util.Log.i("PhoneAgent", "TEST realtime " + line);
        if (ok) s.noteHeadStart("While the user was speaking, Pilot already ran " + name + " " + args + ": " + out);
        return out;
    }

    /** A warm one closed before anyone used it: the dot opens another a moment later. */
    private void warmGone() {
        if (!warmOnly) return;
        synchronized (RealtimeEars.class) { if (warm == this) warm = null; }
        Runnable lost = LiveTranscriber.warmLost;
        if (lost != null) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(lost, 1000);
    }

    /** Same audio as the transcriber. Any thread. */
    synchronized void feed(byte[] pcm, int len) {
        if (closed || ending) return;
        byte[] b = new byte[len];
        System.arraycopy(pcm, 0, b, 0, len);
        if (!ready) { if (pending.size() < 150) pending.add(b); return; }
        send(b);
    }

    private void send(byte[] b) {
        try {
            ws.send("{\"realtimeInput\":{\"audio\":{\"data\":\"" + Base64.encodeToString(b, Base64.NO_WRAP)
                    + "\",\"mimeType\":\"audio/pcm;rate=" + SAMPLE_RATE + "\"}}}");
            audioTotal += b.length;
            audioSinceTurn += b.length;
            if (steps < 2 && audioSinceTurn >= TURN_MS * SAMPLE_RATE * 2 / 1000) {
                // End a short turn so the model can answer now, then keep listening in a new one.
                audioSinceTurn = 0;
                ws.send("{\"realtimeInput\":{\"activityEnd\":{}}}");
                ws.send("{\"realtimeInput\":{\"activityStart\":{}}}");
            }
        } catch (Exception ignored) { }
    }

    private void sendEnd() {
        try { ws.send("{\"realtimeInput\":{\"activityEnd\":{}}}"); } catch (Exception ignored) { }
    }

    /** They let go: one last turn, then close a moment later. */
    synchronized void end() {
        if (closed || ending) return;
        ending = true;
        if (ready) sendEnd();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() { close(); }
        }, acted ? 200 : 2500);
    }

    synchronized void cancel() { acted = true; close(); }

    private void close() {
        if (closed && ws == null) return;
        closed = true;
        JSONObject u = lastUsage;
        if (u != null) AgentLog.add("Realtime voice: tokens " + u.optInt("promptTokenCount") + " in, "
                + u.optInt("responseTokenCount", u.optInt("candidatesTokenCount")) + " out");
        WebSocket w = ws;
        ws = null;
        if (w != null) { try { w.close(1000, "done"); } catch (Exception ignored) { } }
    }
}
