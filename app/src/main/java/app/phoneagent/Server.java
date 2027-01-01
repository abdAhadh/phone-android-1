package app.phoneagent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/** Pilot's own server, which holds the AI key. This phone only keeps a device token. */
final class Server {
    private Server() {}

    /** The address built into this copy of the app, or the one set under Advanced settings. */
    static String base(Context c) {
        String s = Prefs.serverOverride(c);
        if (s.isEmpty()) s = c.getString(R.string.server_url);
        s = s.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static boolean configured(Context c) { return base(c).startsWith("https://"); }

    static synchronized String installId(Context c) {
        String id = Prefs.installId(c);
        if (id.isEmpty()) {
            byte[] b = new byte[18];
            new SecureRandom().nextBytes(b);
            id = android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
            // The test build's phones use the server's separate test pool, so test runs never use up people's daily limit.
            if (c.getResources().getBoolean(R.bool.test_build)) id = "ci_" + id;
            Prefs.setInstallId(c, id);
        }
        return id;
    }

    /** The device token, registering with the server first if this install has none. */
    static synchronized String token(Context c) throws Exception {
        String t = Prefs.deviceToken(c);
        if (!t.isEmpty()) return t;
        if (!configured(c)) throw new Exception("This copy of Pilot has no server address yet. "
                + "Under Advanced settings, add one or use your own API key.");
        Map<String, String> h = new LinkedHashMap<String, String>();
        Http.Result r = Http.send("POST", base(c) + "/api/v1/register", h,
                new JSONObject().put("install_id", installId(c)).toString(), 30000);
        if (r.code != 200) throw new Exception(errorText(r, "Couldn't register with Pilot's server"));
        t = new JSONObject(r.body).getString("token");
        Prefs.setDeviceToken(c, t);
        return t;
    }

    /** A random id for one agent run (groups its steps in the server's traces). */
    static String newRunId() {
        byte[] b = new byte[12];
        new SecureRandom().nextBytes(b);
        return "run_" + android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
    }

    static synchronized void forgetToken(Context c) { Prefs.setDeviceToken(c, ""); }

    /** Wakes the server up (and opens the connection) in the background, so the first AI step is quicker. */
    static void warm(final Context c) {
        if (!configured(c)) return;
        new Thread("pa-warm") {
            @Override public void run() {
                try { Http.send("POST", base(c) + "/api/v1/gemini/warm", new LinkedHashMap<String, String>(), "{}", 10000); }
                catch (Exception ignored) { }
            }
        }.start();
    }

    /** A single-use token for Gemini's live transcription, made by the server. Blocking. */
    /**
     * The languages the person may speak, so transcription doesn't guess: the phone's own languages, and for India
     * Indian English and Hindi (people mix them). At most three.
     */
    static JSONArray spokenLanguages() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<String>();
        android.os.LocaleList l = android.os.LocaleList.getDefault();
        boolean india = false;
        for (int i = 0; i < l.size(); i++) {
            java.util.Locale x = l.get(i);
            if ("IN".equals(x.getCountry())) india = true;
            if (!x.getLanguage().isEmpty()) out.add(x.getCountry().isEmpty() ? x.getLanguage() : x.getLanguage() + "-" + x.getCountry());
        }
        if (india || java.util.TimeZone.getDefault().getID().equals("Asia/Kolkata") || java.util.TimeZone.getDefault().getID().equals("Asia/Calcutta")) {
            java.util.LinkedHashSet<String> in = new java.util.LinkedHashSet<String>();
            in.add("en-IN"); in.add("hi-IN"); in.addAll(out); out = in;
        }
        JSONArray a = new JSONArray();
        for (String s : out) { if (a.length() == 3) break; a.put(s); }
        return a;
    }

    static JSONObject voiceToken(Context c, JSONArray vocabulary) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("authorization", "Bearer " + token(c));
            Account.addUser(c, h);
            Http.Result r = Http.send("POST", base(c) + "/api/v1/voice/token", h,
                    new JSONObject().put("vocabulary", vocabulary == null ? new JSONArray() : vocabulary)
                            .put("languages", LiveTranscriber.skipLanguages ? new JSONArray() : spokenLanguages())
                            .put("mode", LiveTranscriber.testMode == null ? "" : LiveTranscriber.testMode).toString(), 15000);
            if (r.code == 401) { if (signinRefused(c, r)) continue; forgetToken(c); continue; }
            if (r.code != 200) throw new Exception(errorText(r, "Voice is unavailable right now"));
            return new JSONObject(r.body);
        }
        throw new Exception("The server didn't accept this install. Try again in a minute.");
    }

    /** A single-use token for the realtime voice model (Gemini Live with navigation tools). Blocking. */
    static JSONObject realtimeToken(Context c, JSONArray apps) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("authorization", "Bearer " + token(c));
            Account.addUser(c, h);
            Http.Result r = Http.send("POST", base(c) + "/api/v1/voice/realtime", h,
                    new JSONObject().put("apps", apps == null ? new JSONArray() : apps).toString(), 15000);
            if (r.code == 401) { if (signinRefused(c, r)) continue; forgetToken(c); continue; }
            if (r.code != 200) throw new Exception(errorText(r, "Realtime voice is unavailable right now"));
            return new JSONObject(r.body);
        }
        throw new Exception("The server didn't accept this install.");
    }

    /** Asks the server what it offers and how much this phone has used. Saves the model lists. Blocking. */
    static String check(Context c) {
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                Map<String, String> h = new LinkedHashMap<String, String>();
                h.put("authorization", "Bearer " + token(c));
            Account.addUser(c, h);
                Http.Result r = Http.send("GET", base(c) + "/api/v1/status", h, null, 20000);
                if (r.code == 401) { if (signinRefused(c, r)) continue; forgetToken(c); continue; }
                if (r.code != 200) return errorText(r, "The server didn't answer properly");
                JSONObject j = new JSONObject(r.body);
                JSONObject m = j.optJSONObject("models");
                Prefs.setServerModels(c, Prefs.GEMINI, list(m == null ? null : m.optJSONArray("gemini")));
                JSONObject d = j.optJSONObject("device");
                // A signed-in account: its credits (Home reads "used N of M" from this line).
                JSONObject cr = j.optJSONObject("credits");
                if (cr != null && cr.optInt("total") > 0) {
                    AgentLog.add("TEST credits: used " + (cr.optInt("total") - cr.optInt("left")) + " of " + cr.optInt("total"));
                    return "Connected. This account has used " + (cr.optInt("total") - cr.optInt("left")) + " of "
                            + cr.optInt("total") + " credits.";
                }
                if (j.optBoolean("server_busy")) return "Connected, but the server has reached today's limit. Try tomorrow.";
                if (d != null && d.optInt("request_limit") > 0) {
                    return "Connected. This phone has used " + d.optInt("requests_today") + " of "
                            + d.optInt("request_limit") + " AI steps today.";
                }
                return "Connected.";
            }
            return "The server didn't accept this install. Try again in a minute.";
        } catch (Exception e) {
            String m = e.getMessage();
            if (m != null && m.startsWith("sign in")) return m;
            return m != null && m.startsWith("This copy") ? m : "Couldn't reach Pilot's server. Check your internet connection.";
        }
    }

    /**
     * A 401 about the account, not the install: an expired sign-in gets a fresh token (true: retry). A phone with
     * no account at all throws, since retrying can't help; the person signs in from the welcome screen.
     */
    static boolean signinRefused(Context c, Http.Result r) throws Exception {
        String code = "";
        try { JSONObject e = new JSONObject(r.body).optJSONObject("error"); if (e != null) code = e.optString("code"); }
        catch (Exception ignored) { }
        if ("signin_expired".equals(code)) { Account.refresh(c); return true; }
        if ("signin_needed".equals(code)) throw new Exception(errorText(r, "sign in to keep using pilot."));
        return false;
    }

    private static String list(JSONArray a) {
        if (a == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length(); i++) { if (i > 0) sb.append(','); sb.append(a.optString(i)); }
        return sb.toString();
    }

    private static String errorText(Http.Result r, String fallback) {
        try {
            JSONObject e = new JSONObject(r.body).optJSONObject("error");
            if (e != null && e.has("message")) return e.optString("message");
        } catch (Exception ignored) { }
        return fallback + " (code " + r.code + ").";
    }
}
