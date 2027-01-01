package app.phoneagent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

/**
 * Google Gemini through the generateContent REST API. The model's turns are appended exactly as
 * returned, so their thought signatures go back with them, as Gemini 3 and later require.
 * Screenshots go inside the function response, as Google recommends for Gemini 3.
 */
final class GeminiBrain implements Brain {
    /** A second copy of a step goes out on a new connection if no answer came in this time (steps take 1 to 1.5 s). */
    static final long HEDGE_MS = 3500;

    /** Used when the main model's daily limit on the server's key is used up (it has its own limit). */
    private static final String BACKUP_MODEL = "gemini-3.1-flash-lite";
    /** Pacific-time day on which the server's daily limit for the main model ran out (it resets at midnight there). */
    private static String usedUpDay = "", usedUpModel = "";

    private static String pacificDay() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("America/Los_Angeles"));
        return f.format(new java.util.Date());
    }

    private Agent agent;
    private Route route;
    private String model;
    private final String system;
    private final boolean fast;
    private final JSONArray functions = new JSONArray();
    private final JSONArray contents = new JSONArray();
    private boolean sendThinking = true;
    private int in, out, cached, requests;
    private int imageCounter = 0;
    private final java.util.List<JSONObject> extraCalls = new java.util.ArrayList<JSONObject>();

    GeminiBrain(Agent agent, Route route, String model, boolean fast, String system, JSONArray claudeTools)
            throws JSONException {
        this.agent = agent;
        this.route = route;
        this.model = model;
        if (model.equals(usedUpModel) && pacificDay().equals(usedUpDay)) this.model = BACKUP_MODEL;
        this.fast = fast;
        this.system = system;
        for (int i = 0; i < claudeTools.length(); i++) {
            JSONObject t = claudeTools.getJSONObject(i);
            functions.put(new JSONObject()
                    .put("name", t.getString("name"))
                    .put("description", t.getString("description"))
                    .put("parameters", new JSONObject(t.getJSONObject("input_schema").toString())));
        }
    }

    @Override public void start(String text, String imageB64) throws Exception {
        JSONArray parts = new JSONArray();
        parts.put(new JSONObject().put("text", text));
        if (imageB64 != null) {
            parts.put(new JSONObject().put("inlineData",
                    new JSONObject().put("mimeType", "image/jpeg").put("data", imageB64)));
        }
        contents.put(new JSONObject().put("role", "user").put("parts", parts));
    }

    @Override public Turn next() throws Exception {
        JSONObject resp = call();
        Turn t = new Turn();
        JSONArray cands = resp.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) {
            JSONObject pf = resp.optJSONObject("promptFeedback");
            if (pf != null && pf.has("blockReason")) { t.refused = true; return t; }
            return t;   // nothing came back; the loop will nudge
        }
        JSONObject cand = cands.getJSONObject(0);
        String finish = cand.optString("finishReason");
        if ("SAFETY".equals(finish) || "PROHIBITED_CONTENT".equals(finish) || "BLOCKLIST".equals(finish)
                || "SPII".equals(finish)) {
            t.refused = true;
            return t;
        }
        JSONObject content = cand.optJSONObject("content");
        if (content == null || content.optJSONArray("parts") == null) return t;
        if (!content.has("role")) content.put("role", "model");
        contents.put(content);   // exactly as returned, signatures included

        StringBuilder sb = new StringBuilder();
        JSONArray parts = content.getJSONArray("parts");
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.getJSONObject(i);
            if (p.optBoolean("thought", false)) continue;
            if (p.has("text")) sb.append(p.optString("text"));
            JSONObject fc = p.optJSONObject("functionCall");
            if (fc != null) {
                if (t.name == null) {
                    t.name = fc.optString("name");
                    t.callId = fc.has("id") ? fc.optString("id") : null;
                    JSONObject a = fc.optJSONObject("args");
                    t.args = a == null ? new JSONObject() : a;
                } else {
                    // One action per turn: a further call in the same reply is answered as not run.
                    extraCalls.add(fc);
                }
            }
        }
        t.text = sb.toString();
        t.truncated = "MAX_TOKENS".equals(finish);
        return t;
    }

    @Override public void answer(Turn t, String text, String imageB64, boolean isError) throws Exception {
        JSONArray parts = new JSONArray();
        JSONObject fr = new JSONObject().put("name", t.name);
        if (t.callId != null && !t.callId.isEmpty()) fr.put("id", t.callId);
        JSONObject response = new JSONObject();
        response.put(isError ? "error" : "result", text);
        if (imageB64 != null) {
            String nameRef = "screen" + (++imageCounter) + ".jpg";
            response.put("screenshot", new JSONObject().put("$ref", nameRef));
            fr.put("parts", new JSONArray().put(new JSONObject().put("inlineData", new JSONObject()
                    .put("displayName", nameRef).put("mimeType", "image/jpeg").put("data", imageB64))));
        }
        fr.put("response", response);
        parts.put(new JSONObject().put("functionResponse", fr));
        for (JSONObject fc : extraCalls) {
            JSONObject x = new JSONObject().put("name", fc.optString("name"))
                    .put("response", new JSONObject().put("error", "Not run: only one action per turn."));
            if (fc.has("id")) x.put("id", fc.optString("id"));
            parts.put(new JSONObject().put("functionResponse", x));
        }
        extraCalls.clear();
        contents.put(new JSONObject().put("role", "user").put("parts", parts));
    }

    @Override public void attach(Agent a, Route r) { agent = a; route = r; }

    @Override public int turns() { return contents.length(); }

    @Override public void nudge(String text, String imageB64) throws Exception { start(text, imageB64); }

    @Override public String usage() {
        return String.format(Locale.US, "Gemini: %d requests, %d tokens in (%d cached), %d out (%s)",
                requests, in, cached, out, model);
    }

    /**
     * Keeps requests small: once more than KEEP_MAX turns carry a screenshot, drops the screenshot and the
     * screen listing from all but the newest KEEP_MIN of them. Done in batches so the cached prefix stays the
     * same between steps most of the time.
     */
    private void prune() throws JSONException {
        // Every turn that carries a screen (a screenshot or a screen listing) counts, so text-only screens (banking and
        // payment apps block screenshots) are trimmed too.
        java.util.List<JSONObject> withScreen = new java.util.ArrayList<JSONObject>();
        for (int i = 0; i < contents.length(); i++) {
            JSONObject c = contents.getJSONObject(i);
            if (!"user".equals(c.optString("role")) || !(hasImage(c) || hasListing(c))) continue;
            withScreen.add(c);
        }
        if (withScreen.size() <= Brain.KEEP_MAX) return;
        for (int i = 0; i < withScreen.size() - Brain.KEEP_MIN; i++) strip(withScreen.get(i), i == 0);
    }

    /** True if a turn still holds a full screen listing. */
    private static boolean hasListing(JSONObject c) {
        String s = c.toString();
        return s.contains("The screen now:") || s.contains("The current screen:");
    }

    /** How many screenshots the next request carries (tests check that only the newest is sent). */
    private int images() {
        int n = 0;
        for (int i = 0; i < contents.length(); i++) {
            JSONArray parts = contents.optJSONObject(i) == null ? null : contents.optJSONObject(i).optJSONArray("parts");
            for (int j = 0; parts != null && j < parts.length(); j++) {
                JSONObject p = parts.optJSONObject(j);
                if (p == null) continue;
                if (p.has("inlineData")) n++;
                JSONObject fr = p.optJSONObject("functionResponse");
                if (fr != null && fr.optJSONArray("parts") != null) n += fr.optJSONArray("parts").length();
            }
        }
        return n;
    }

    private static boolean hasImage(JSONObject c) {
        JSONArray parts = c.optJSONArray("parts");
        if (parts == null) return false;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            if (p.has("inlineData")) return true;
            JSONObject fr = p.optJSONObject("functionResponse");
            if (fr != null && fr.optJSONArray("parts") != null && fr.optJSONArray("parts").length() > 0) return true;
        }
        return false;
    }

    private static void strip(JSONObject c, boolean first) throws JSONException {
        JSONArray parts = c.getJSONArray("parts");
        JSONArray kept = new JSONArray();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.getJSONObject(i);
            if (p.has("inlineData")) continue;
            if (p.has("text")) p.put("text", Brain.Old.trim(p.getString("text")));
            JSONObject fr = p.optJSONObject("functionResponse");
            if (fr != null) {
                fr.remove("parts");
                JSONObject r = fr.optJSONObject("response");
                if (r != null) {
                    r.remove("screenshot");
                    if (r.has("result")) r.put("result", Brain.Old.trim(r.getString("result")));
                    if (r.has("error")) r.put("error", Brain.Old.trim(r.getString("error")));
                }
            }
            kept.put(p);
        }
        c.put("parts", kept);
    }

    private JSONObject call() throws Exception {
        prune();
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST request carries " + images() + " screenshot(s)");
        int attempt = 0;
        long offlineSince = 0;
        boolean reauthed = false;
        while (true) {
            agent.checkStop();
            attempt++;
            JSONObject body = new JSONObject();
            body.put("systemInstruction", new JSONObject()
                    .put("parts", new JSONArray().put(new JSONObject().put("text", system))));
            body.put("contents", contents);
            body.put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", functions)));
            body.put("toolConfig", new JSONObject().put("functionCallingConfig", new JSONObject().put("mode", "ANY")));
            JSONObject gen = new JSONObject().put("maxOutputTokens", 8192);
            // While they are still talking the choice is small (wait, or open the place they named), so the AI thinks
            // least and answers sooner; once they finish it thinks as usual.
            boolean quick = fast || (agent != null && agent.speaking());
            if (sendThinking) gen.put("thinkingConfig", new JSONObject().put("thinkingLevel", quick ? "minimal" : "low"));
            body.put("generationConfig", gen);

            Http.Result r;
            try {
                Map<String, String> h = route.auth();
                String sm = Prefs.serverModel(route.ctx);   // CI only (the server ignores it from phones)
                if (!sm.isEmpty()) h.put("x-pa-model", sm);
                long t0 = System.currentTimeMillis();
                String json = body.toString();
                // The phone sends a second copy on a new connection after 3.5 s (a stalled network); the server itself
                // starts a second AI call after 4 to 7 s and gives up after 14 s (twice if the gateway falls back to Gemini).
                r = Http.sendHedged("POST", route.geminiUrl(model), h, json, 32000, true, HEDGE_MS);
                AgentLog.add("Timing: request of " + (json.length() / 1024) + " KB took " + (System.currentTimeMillis() - t0) + " ms");
            } catch (IOException e) {
                agent.checkStop();
                if (offlineSince == 0) offlineSince = System.currentTimeMillis();
                long gone = System.currentTimeMillis() - offlineSince;
                // A lift, a tunnel, a weak signal: the task waits for the connection to come back (up to a minute)
                // rather than giving up after a few quick tries.
                if (gone > OFFLINE_WAIT_MS) throw new Exception("No connection to the AI for " + (gone / 1000) + " s (" + e.getMessage() + ").");
                AgentLog.add("Network problem, retrying: " + e.getMessage());
                if (attempt <= 2) { agent.pause(attempt == 1 ? 300 : 1500, "Connection problem, retrying…"); continue; }
                agent.show("i lost the internet. i'll carry on when it's back");
                long back = waitOnline(agent, OFFLINE_WAIT_MS - gone);
                AgentLog.add(back >= 0 ? "Network: back after " + back + " ms of waiting" : "Network: still no connection");
                continue;
            }
            requests++;
            if (Prefs.dumpSteps(route.ctx)) dump(body, r);
            if (r.code == 200) {
                JSONObject resp = new JSONObject(r.body);
                JSONObject u = resp.optJSONObject("usageMetadata");
                if (u != null) {
                    in += u.optInt("promptTokenCount");
                    out += u.optInt("candidatesTokenCount") + u.optInt("thoughtsTokenCount");
                    cached += u.optInt("cachedContentTokenCount");
                }
                return resp;
            }
            Route.ServerError se = route.serverError(r);
            if (se != null) {
                if (se.retry && !reauthed) { reauthed = true; continue; }
                // The server gave up on a hung Gemini call; a fresh try usually answers at once.
                if ("upstream_timeout".equals(se.code) && attempt < 3) {
                    AgentLog.add("Gemini didn't answer in time, retrying…");
                    continue;
                }
                throw new Exception(se.message);
            }
            JSONObject err = errorObject(r.body);
            String msg = err == null ? shorten(r.body) : err.optString("message", shorten(r.body));
            String low = msg.toLowerCase(Locale.ROOT);
            String detailText = err == null ? "" : String.valueOf(err.optJSONArray("details")).toLowerCase(Locale.ROOT);

            if (r.code == 400 && sendThinking && (low.contains("thinking") || low.contains("thinkinglevel"))) {
                AgentLog.add("This model doesn't take a thinking level; retrying without it.");
                sendThinking = false;
                continue;
            }
            if (r.code == 401 || r.code == 403 || r.code == 404) {
                throw new Exception("Pilot's server refused the step (" + r.code + "): " + msg);
            }
            if (r.code == 429) {
                if ((detailText.contains("perday") || low.contains("per day") || low.contains("daily"))
                        && !BACKUP_MODEL.equals(model)) {
                    // The server's key ran out of today's requests for this model: carry on with the backup model.
                    AgentLog.add("Today's limit for " + model + " is used up; switching to " + BACKUP_MODEL + ".");
                    usedUpModel = model; usedUpDay = pacificDay();
                    model = BACKUP_MODEL;
                    continue;
                }
                if (detailText.contains("perday") || low.contains("per day") || low.contains("daily")) {
                    throw new Exception("Pilot's server has used today's limit for " + model + ". Try again tomorrow.");
                }
                if (attempt >= 6) throw new Exception("Gemini's rate limit kept blocking requests. Try again in a few minutes.");
                long waitMs = retryDelayMs(err, 15000);
                AgentLog.add("Gemini rate limit reached, waiting " + (waitMs / 1000) + " s…");
                agent.pause(waitMs, "Waiting for Gemini's rate limit (" + (waitMs / 1000) + " s)…");
                continue;
            }
            if ((r.code == 500 || r.code == 502 || r.code == 503 || r.code == 504) && attempt < 5) {
                AgentLog.add("Gemini is busy (" + r.code + "), retrying…");
                agent.pause(1000L << (attempt - 1), "Gemini is busy, retrying…");
                continue;
            }
            throw new Exception("Gemini error " + r.code + ": " + msg);
        }
    }

    private static int dumpCount = 0;
    /** Test hook: saves the request and the answer, so the same steps can be replayed against other models. */
    private void dump(JSONObject body, Http.Result r) {
        try {
            java.io.File dir = route.ctx.getExternalFilesDir("steps");
            if (dir == null) return;
            String name = String.format(Locale.ROOT, "%d-%03d.json", System.currentTimeMillis(), ++dumpCount);
            JSONObject o = new JSONObject().put("task", route.task == null ? "" : route.task)
                    .put("model", model).put("status", r.code).put("request", body);
            try { o.put("response", new JSONObject(r.body)); } catch (Exception e) { o.put("response_text", r.body); }
            java.io.FileOutputStream f = new java.io.FileOutputStream(new java.io.File(dir, name));
            f.write(o.toString().getBytes("UTF-8"));
            f.close();
        } catch (Exception e) {
            android.util.Log.i("PhoneAgent", "step dump failed: " + e);
        }
    }

    static final long OFFLINE_WAIT_MS = 60000;

    /** Waits until the phone has a working connection again (or up to maxMs); returns how long that took, or -1. */
    private long waitOnline(Agent agent, long maxMs) throws Agent.StopException {
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager) route.ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
        long t0 = System.currentTimeMillis(), end = t0 + Math.max(1000, maxMs);
        while (System.currentTimeMillis() < end) {
            agent.checkStop();
            try {
                android.net.Network n = cm == null ? null : cm.getActiveNetwork();
                android.net.NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
                if (c != null && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    // Give it a moment if it only just came back, so the next try doesn't hit a half-ready link.
                    if (System.currentTimeMillis() - t0 < 200) AgentService.sleep(1000);
                    return System.currentTimeMillis() - t0;
                }
            } catch (Exception ignored) { }
            AgentService.sleep(250);
        }
        return -1;
    }

    /** Reads google.rpc.RetryInfo's retryDelay (like "34s") if present. */
    private static long retryDelayMs(JSONObject err, long dflt) {
        if (err == null) return dflt;
        JSONArray d = err.optJSONArray("details");
        if (d == null) return dflt;
        for (int i = 0; i < d.length(); i++) {
            JSONObject o = d.optJSONObject(i);
            if (o == null) continue;
            String delay = o.optString("retryDelay", "");
            if (delay.endsWith("s")) {
                try {
                    double s = Double.parseDouble(delay.substring(0, delay.length() - 1));
                    return Math.max(2000, Math.min(90000, (long) (s * 1000) + 1000));
                } catch (NumberFormatException ignored) { }
            }
        }
        return dflt;
    }

    private static JSONObject errorObject(String body) {
        try { return new JSONObject(body).optJSONObject("error"); } catch (JSONException e) { return null; }
    }

    private static String shorten(String s) { return s.length() > 300 ? s.substring(0, 300) : s; }
}
