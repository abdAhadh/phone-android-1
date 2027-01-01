package app.phoneagent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Tap to talk keeps listening after a request, so it also hears people nearby, a TV or a song. When new words come
 * with a voice much quieter than the person's own, a fast AI reads them with what the person asked before and judges
 * whether they were said to Pilot. Loudness is only a hint here, never the decision: a soft or far-away voice that
 * reads like a request for Pilot still goes through.
 */
final class ForMe {
    interface Answer { void done(boolean forMe, String why); }

    private ForMe() { }

    /** Any thread; answers on a background thread. failed: the AI couldn't be asked (no network, an error). */
    static void judge(final Context c, final String words, final String before, final boolean taskRunning,
                      final Answer answer) {
        new Thread(new Runnable() {
            @Override public void run() {
                long t0 = System.currentTimeMillis();
                try {
                    String system = "You are part of Pilot, a voice assistant that uses the apps on a person's phone for them. "
                            + "The microphone stays open after the person's request, so it also picks up other people talking "
                            + "nearby, a TV, a video or a song. You get words it just heard. Their voice was much quieter at the "
                            + "microphone than the person's own voice, which often means someone else, but the person may also "
                            + "have moved the phone away or spoken softly. Judge from the words and from what the person asked "
                            + "before whether these words were said to Pilot (a request, a follow-up, a correction, an answer to "
                            + "Pilot, a stop) or are background talk not meant for it. Reply with JSON only: "
                            + "{\"for_pilot\": true or false, \"why\": \"a few words\"}.";
                    String user = "What the person asked Pilot before: \"" + before + "\"\n"
                            + (taskRunning ? "Pilot is still working on it.\n" : "Pilot has finished it and is listening.\n")
                            + "Words just heard: \"" + words + "\"";
                    JSONObject body = new JSONObject()
                            .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))))
                            .put("contents", new JSONArray().put(new JSONObject().put("role", "user")
                                    .put("parts", new JSONArray().put(new JSONObject().put("text", user)))))
                            .put("generationConfig", new JSONObject().put("maxOutputTokens", 200)
                                    .put("responseMimeType", "application/json"));
                    Route route = new Route(c);
                    Http.Result r = Http.send("POST", route.geminiUrl(Prefs.GEMINI_MODELS[0]), route.auth(), body.toString(), 5000);
                    if (r.code != 200) throw new Exception("the server answered " + r.code);
                    JSONArray parts = new JSONObject(r.body).getJSONArray("candidates").getJSONObject(0)
                            .getJSONObject("content").getJSONArray("parts");
                    StringBuilder t = new StringBuilder();
                    for (int i = 0; i < parts.length(); i++) t.append(parts.getJSONObject(i).optString("text"));
                    String json = t.toString();
                    int a = json.indexOf('{'), z = json.lastIndexOf('}');
                    if (a < 0 || z <= a) throw new Exception("no answer in the reply");
                    JSONObject o = new JSONObject(json.substring(a, z + 1));
                    boolean yes = o.optBoolean("for_pilot", false);
                    String why = o.optString("why");
                    AgentLog.add("Voice: quiet words judged " + (yes ? "meant for me" : "background") + " in "
                            + (System.currentTimeMillis() - t0) + " ms (" + why + "): " + words);
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST quiet words judged " + (yes ? "for pilot" : "background") + ": " + words);
                    answer.done(yes, why);
                } catch (Exception e) {
                    AgentLog.add("Voice: couldn't judge quiet words (" + e.getMessage() + "): " + words);
                    if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST quiet words not judged: " + e.getMessage());
                    answer.done(false, null);
                }
            }
        }, "pilot-for-me").start();
    }
}
