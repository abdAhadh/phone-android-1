package app.phoneagent;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** Where AI requests go: Pilot's server, which holds the key (there is never a key on the phone). */
final class Route {
    // Sent with each AI request through the server, so it can group a run's steps in Langfuse.
    volatile String runId = "", task = "", sessionId = "";
    volatile int step = 0;
    final Context ctx;

    Route(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    String geminiUrl(String model) { return Server.base(ctx) + "/api/v1/gemini/" + model + ":generateContent"; }

    /** Headers that prove who is calling. Registers with the server on first use. */
    Map<String, String> auth() throws Exception {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("authorization", "Bearer " + Server.token(ctx));
        Account.addUser(ctx, h);
        if (!runId.isEmpty()) {
            h.put("x-pa-run", runId);
            if (!sessionId.isEmpty()) h.put("x-pa-session", sessionId);
            h.put("x-pa-step", String.valueOf(step));
            String t = task.length() > 400 ? task.substring(0, 400) : task;
            try { h.put("x-pa-task", java.net.URLEncoder.encode(t, "UTF-8").replace("+", "%20")); }
            catch (java.io.UnsupportedEncodingException ignored) { }
            h.put("x-pa-app", BuildInfo.VERSION);
        }
        return h;
    }

    /**
     * Checks a reply for an error that Pilot's server wrote itself. Returns null if the error came from
     * the AI provider (or there is none). For an expired device token it signs out, so the caller can retry.
     */
    ServerError serverError(Http.Result r) {
        if (r.code < 400) return null;
        try {
            JSONObject e = new JSONObject(r.body).optJSONObject("error");
            if (e == null || !"phoneagent".equals(e.optString("type"))) return null;
            ServerError s = new ServerError();
            s.code = e.optString("code");
            s.message = e.optString("message", "Pilot's server refused the request.");
            if ("bad_token".equals(s.code)) { Server.forgetToken(ctx); s.retry = true; }
            if ("signin_expired".equals(s.code)) { Account.refresh(ctx); s.retry = true; }
            return s;
        } catch (JSONException ex) {
            return null;
        }
    }

    static final class ServerError {
        String code, message;
        boolean retry;
    }
}
