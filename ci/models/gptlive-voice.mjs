// Voice "ears" test for GPT-Live (AI Gateway, client delegation). GPT-Live doesn't act itself: when it hands work
// over (session.delegation.created), this script asks our own AI (Luna Fast, or TAP_MODEL) on the server for one tool
// call from what GPT-Live heard so far, the way Pilot would. It times the whole path from the key word to that action.
// Usage: GPT_MODEL=openai/gpt-live-1 node ci/models/gptlive-voice.mjs > results/gptlive.jsonl
import fs from "node:fs";
import { BASE, register, judge, APPS } from "./judge.mjs";
const dir = new URL("./audio/", import.meta.url).pathname;
const { clips } = JSON.parse(fs.readFileSync(dir + "manifest.json", "utf8"));
const GPT_MODEL = process.env.GPT_MODEL || "openai/gpt-live-1";
const TAP_MODEL = process.env.TAP_MODEL || "";
const only = process.env.ONLY ? new RegExp(process.env.ONLY) : null;
const H = await register();

const TOOLS = [{ functionDeclarations: [
  { name: "open_app", description: "Open an installed app by its name.", parameters: { type: "object", properties: { app_name: { type: "string" } }, required: ["app_name"] } },
  { name: "open_url", description: "Open a web or app link (search, maps, YouTube).", parameters: { type: "object", properties: { url: { type: "string" } }, required: ["url"] } },
  { name: "open_settings", description: "Open a settings page: main, wifi, bluetooth, display, dark_theme, sound, battery, apps, notifications, location, about.", parameters: { type: "object", properties: { page: { type: "string" } }, required: ["page"] } },
  { name: "set_alarm", description: "Set an alarm. hour is 0-23.", parameters: { type: "object", properties: { hour: { type: "integer" }, minute: { type: "integer" } }, required: ["hour", "minute"] } },
  { name: "set_timer", description: "Start a timer.", parameters: { type: "object", properties: { seconds: { type: "integer" } }, required: ["seconds"] } },
  { name: "media", description: "Play, pause or skip music.", parameters: { type: "object", properties: { action: { type: "string" } }, required: ["action"] } },
  { name: "wait", description: "The request isn't clear yet.", parameters: { type: "object", properties: {} } },
]}];
const SYSTEM = "You are Pilot, a phone assistant in India. The user is speaking a request; below is what they said so far. " +
  "Call exactly one tool that starts or does what they asked. Set alarms and timers only once the whole time is said. " +
  "Web search https://www.google.com/search?q=WORDS, YouTube https://www.youtube.com/results?search_query=WORDS. Installed apps: " + APPS.join(", ");

async function ourStep(heard) {
  const t = Date.now();
  const h = { ...H }; if (TAP_MODEL) h["x-pa-model"] = TAP_MODEL;
  const body = { systemInstruction: { parts: [{ text: SYSTEM }] }, contents: [{ role: "user", parts: [{ text: "The user said: \"" + heard + "\"" }] }],
    tools: TOOLS, toolConfig: { functionCallingConfig: { mode: "ANY" } }, generationConfig: { maxOutputTokens: 512, thinkingConfig: { thinkingLevel: "minimal" } } };
  const r = await fetch(BASE + "/api/v1/gemini/gemini-3.5-flash-lite:generateContent", { method: "POST", headers: h, body: JSON.stringify(body) });
  const j = await r.json().catch(() => ({}));
  const parts = (((j.candidates || [])[0] || {}).content || {}).parts || [];
  const fc = (parts.find((p) => p.functionCall) || {}).functionCall || null;
  return { ms: Date.now() - t, status: r.status, model: r.headers.get("x-pa-model"), call: fc && { name: fc.name, args: fc.args } };
}

async function one(clip) {
  const pcm = fs.readFileSync(dir + clip.id + ".pcm24k");
  const t0 = Date.now();
  const tr = await fetch(BASE + "/api/v1/voice/gptlive", { method: "POST", headers: H, body: JSON.stringify({ model: GPT_MODEL }) });
  const tok = await tr.json();
  const tokenMs = Date.now() - t0;
  if (!tok.token) return { error: "token " + tr.status + " " + JSON.stringify(tok).slice(0, 400) };
  return await new Promise((resolve) => {
    const ws = new WebSocket(tok.url || "wss://ai-gateway.vercel.sh/v1/live/sessions", ["ai-gateway-realtime.v1", "ai-gateway-auth." + tok.token]);
    const out = { tokenMs, heard: "", heardAt: [], delegations: [], steps: [], calls: [], events: [], seconds: null };
    let start = 0, o = 0, pump = null, finished = false, closing = false;
    const at = () => (start ? Date.now() - start : -1);
    const send = (e) => { try { ws.send(JSON.stringify(e)); } catch (_) {} };
    const done = (why) => { if (finished) return; finished = true; out.why = why; clearInterval(pump); try { ws.close(); } catch (_) {} resolve(out); };
    const guard = setTimeout(() => done("timeout"), 45000);
    const close = () => { if (closing) return; closing = true; send({ type: "session.close" }); setTimeout(() => done("closed-wait"), 5000); };
    ws.onopen = () => send({ type: "session.start", session: { model: GPT_MODEL, store: false, delegation: { type: "client" },
      audio: { format: { type: "audio/pcm", rate: 24000 } },
      instructions: "You are the ears of Pilot, a phone assistant in India. The user speaks a request to do something on their phone. " +
        "As soon as you understand what they want done, hand it over (delegate) at once, even mid-sentence; if they add details, hand over again. " +
        "Don't chat, don't ask questions, keep any spoken reply to two words." } });
    ws.onerror = (e) => out.events.push("error " + (e.message || e.type));
    ws.onclose = (e) => { out.events.push("close " + e.code); clearTimeout(guard); done("socket-closed"); };
    ws.onmessage = async (e) => {
      const text = typeof e.data === "string" ? e.data : Buffer.from(await e.data.arrayBuffer()).toString();
      let m; try { m = JSON.parse(text); } catch (_) { return; }
      if (m.type === "session.started") {
        start = Date.now();
        pump = setInterval(() => {
          if (o >= pcm.length) { clearInterval(pump); setTimeout(close, 4000); return; }
          send({ type: "session.input_audio.append", audio: pcm.subarray(o, o + 960).toString("base64") });
          o += 960;
        }, 20);
        return;
      }
      if (m.type === "session.input_transcript.delta") { out.heard += m.delta || ""; out.heardAt.push([at(), out.heard.length]); }
      if (m.type === "session.delegation.created") {
        const d = at(); out.delegations.push(d);
        const heard = out.heard;
        send({ type: "session.commentary.append", delegation_id: m.delegation && m.delegation.id, content: "Done." });
        const s = await ourStep(heard).catch((err) => ({ error: String(err) }));
        out.steps.push({ delegated_at: d, heard, ...s });
        if (s.call) out.calls.push({ at: d + s.ms, name: s.call.name, args: s.call.args });
      }
      if (m.type === "session.usage.updated" && m.usage) out.seconds = m.usage.seconds;
      if (m.type === "session.closed") { if (m.usage) out.seconds = m.usage.seconds; clearTimeout(guard); done("end"); }
      if (m.type === "error") out.events.push("error " + JSON.stringify(m.error || m).slice(0, 300));
    };
  });
}

for (const clip of clips) {
  if (only && !only.test(clip.id)) continue;
  let r;
  try { r = await one(clip); } catch (e) { r = { error: String(e && e.message || e) }; }
  const calls = (r.calls || []).map((c) => ({ ...c, verdict: judge(c, clip.want) })).filter((c) => c.name !== "wait");
  const firstRight = calls.find((c) => c.verdict === "right");
  console.log(JSON.stringify({
    kind: "ears", model: GPT_MODEL + " + " + (TAP_MODEL || "luna-fast"), clip: clip.id, lang: clip.lang, noisy: clip.noisy, want: clip.want,
    key_ms: clip.key_ms, end_ms: clip.end_ms, token_ms: r.tokenMs, error: r.error, why: r.why,
    first_delegation_after_key_ms: r.delegations && r.delegations.length ? r.delegations[0] - clip.key_ms : null,
    first_action_after_key_ms: calls.length ? calls[0].at - clip.key_ms : null,
    right_after_key_ms: firstRight ? firstRight.at - clip.key_ms : null,
    right_before_end: firstRight ? firstRight.at < clip.end_ms : false,
    right: !!firstRight, wrong: calls.filter((c) => c.verdict === "wrong").length,
    seconds: r.seconds, calls, steps: (r.steps || []).map((s) => ({ at: s.delegated_at, ms: s.ms, model: s.model, status: s.status, heard: s.heard })),
    heard: r.heard, events: (r.events || []).slice(0, 4),
  }));
  await new Promise((res) => setTimeout(res, 800));
}
