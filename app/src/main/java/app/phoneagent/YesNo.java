package app.phoneagent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * When the ears aren't there: the person's spoken answer to a held step ("send it", "haan bhej do", "no wait") is
 * read by a fast AI together with the step, instead of a list of yes and no words. Anything unclear, or no answer
 * from the AI, is a no: the step isn't run and Pilot says so.
 */
final class YesNo {
    private YesNo() { }

    static boolean yes(Context c, String question, String said) {
        try {
            String system = "You read a person's spoken answer to a question from their phone assistant, in any language. Reply "
                    + "with JSON only: {\"yes\": true or false}. true only if they clearly agreed to exactly what was asked; "
                    + "false for no, not now, a change, a question back, or anything unclear.";
            String user = "The assistant asked: \"" + question + "\"\nThey said: \"" + said + "\"";
            JSONObject body = new JSONObject()
                    .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))))
                    .put("contents", new JSONArray().put(new JSONObject().put("role", "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", user)))))
                    .put("generationConfig", new JSONObject().put("maxOutputTokens", 50).put("responseMimeType", "application/json"));
            Route route = new Route(c);
            Http.Result r = Http.send("POST", route.geminiUrl(Prefs.GEMINI_MODELS[0]), route.auth(), body.toString(), 5000);
            if (r.code != 200) throw new Exception("the server answered " + r.code);
            JSONArray parts = new JSONObject(r.body).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts");
            StringBuilder t = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) t.append(parts.getJSONObject(i).optString("text"));
            String j = t.toString();
            int a = j.indexOf('{'), z = j.lastIndexOf('}');
            boolean yes = a >= 0 && z > a && new JSONObject(j.substring(a, z + 1)).optBoolean("yes", false);
            AgentLog.add("You answered the Allow step by voice: \"" + said + "\", read as " + (yes ? "yes" : "no"));
            return yes;
        } catch (Exception e) {
            AgentLog.add("Couldn't read your answer (" + e.getMessage() + "), so I didn't do it");
            return false;
        }
    }
}
