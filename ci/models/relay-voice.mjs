// Voice "ears" test through the server's relay, on the AI Gateway (server's own sign-in, no API key):
//   RELAY_MODEL=openai/gpt-live-1   -> GPT-Live hears; on each hand-over our step AI picks one action.
//   RELAY_MODEL=google/gemini-live-1 -> Gemini Live on the gateway hears the whole sentence and calls the tools.
// Times are the server's (from where the audio starts, as the gateway sees it) plus, for GPT-Live, the step time.
import fs from "node:fs";
import { BASE, register, judge, APPS } from "./judge.mjs";
import { realtimeInstruction } from "./instruction.mjs";
const dir = new URL("./audio/", import.meta.url).pathname;
const { clips } = JSON.parse(fs.readFileSync(dir + "manifest.json", "utf8"));
const MODEL = process.env.RELAY_MODEL || "openai/gpt-live-1";
const TAP_MODEL = process.env.TAP_MODEL || "";
const only = process.env.ONLY ? new RegExp(process.env.ONLY) : null;
const live = /gpt-live/.test(MODEL);
const H = await register();
const NOTE = " You may also set an alarm (set_alarm), start a timer (set_timer) or control music (media) yourself, but only once the user has said the whole time or length, exactly as they said it; for these, don't open the Clock app first.";
const TOOLS = [
  ["open_app", "Open an installed app by its name.", { app_name: "string" }],
  ["open_url", "Open a web or app link (search, maps, YouTube, flights, sms:NUMBER).", { url: "string" }],
  ["open_settings", "Open a settings page: main, wifi, bluetooth, display, dark_theme, sound, battery, apps, notifications, location, about.", { page: "string" }],
  ["set_alarm", "Set an alarm, only once the user has said the whole time. hour is 0-23.", { hour: "integer", minute: "integer" }],
  ["set_timer", "Start a timer, only once the user has said the whole length.", { seconds: "integer" }],
  ["media", "Play, pause or skip the music that is playing.", { action: "string" }],
];
const schema = (p) => ({ type: "object", properties: Object.fromEntries(Object.entries(p).map(([k, t]) => [k, { type: t }])), required: Object.keys(p) });

async function ourStep(heard) {
  const t = Date.now(); const h = { ...H }; if (TAP_MODEL) h["x-pa-model"] = TAP_MODEL;
  const body = { systemInstruction: { parts: [{ text: "You are Pilot, a phone assistant in India. Below is what the user said so far. Call exactly one tool that starts or does what they asked; set alarms and timers only once the whole time is said. Web search https://www.google.com/search?q=WORDS, YouTube https://www.youtube.com/results?search_query=WORDS. Installed apps: " + APPS.join(", ") }] },
    contents: [{ role: "user", parts: [{ text: "The user said: \"" + heard + "\"" }] }],
    tools: [{ functionDeclarations: TOOLS.map(([name, description, p]) => ({ name, description, parameters: schema(p) })) }],
    toolConfig: { functionCallingConfig: { mode: "ANY" } }, generationConfig: { maxOutputTokens: 512, thinkingConfig: { thinkingLevel: "minimal" } } };
  const r = await fetch(BASE + "/api/v1/gemini/gemini-3.5-flash-lite:generateContent", { method: "POST", headers: h, body: JSON.stringify(body) });
  const j = await r.json().catch(() => ({}));
  const fc = ((((j.candidates || [])[0] || {}).content || {}).parts || []).find((p) => p.functionCall);
  return { ms: Date.now() - t, call: fc && { name: fc.functionCall.name, args: fc.functionCall.args } };
}

async function one(clip) {
  const rate = live ? 24000 : 16000;
  // A real microphone keeps sending after the user stops; 1.5 s of silence lets the gateway's voice detection end the turn.
  const pcm = Buffer.concat([fs.readFileSync(dir + clip.id + (live ? ".pcm24k" : ".pcm16k")), Buffer.alloc(rate * 2 * 1.5)]);
  const before = live
    ? [{ type: "session.start", session: { model: MODEL, store: false, delegation: { type: "client" }, audio: { format: { type: "audio/pcm", rate: 24000 } },
        instructions: "You are the ears of Pilot, a phone assistant in India. The user asks for something to be done on their phone. As soon as you understand what they want done, hand it over (delegate) at once, even mid-sentence; if they add or change details, hand over again. Don't chat or ask questions; keep any spoken reply to two words." } }]
    : [{ type: "session-update", config: { instructions: realtimeInstruction(APPS.join(", ")) + NOTE, outputModalities: ["audio"],
        inputAudioFormat: { type: "audio/pcm", rate: 16000 }, inputAudioTranscription: {}, turnDetection: { type: "disabled" },
        tools: TOOLS.map(([name, description, p]) => ({ type: "function", name, description, parameters: schema(p) })) } }];
  let after = live ? [] : [{ type: "input-audio-commit" }, { type: "response-create" }];
  const V = process.env.VARIANT || "vad";
  if (!live && V !== "full") {
    const cfg = before[0].config;
    if (V === "vad") { cfg.turnDetection = { type: "server-vad" }; after = []; }
    if (V === "notools") { delete cfg.tools; delete cfg.turnDetection; after = []; }
    if (V === "min") { before[0].config = { instructions: cfg.instructions }; after = []; }
    if (V === "silence") { cfg.turnDetection = { type: "server-vad" }; after = []; }
  }
  const body = { model: MODEL, audio: pcm.toString("base64"), chunk_bytes: live ? 960 : 3200, chunk_ms: live ? 20 : 100, hold_ms: live ? 4000 : 5000, before, after };
  const c0 = Date.now();
  const r = await fetch(BASE + "/api/v1/voice/relay", { method: "POST", headers: H, body: JSON.stringify(body) });
  if (!r.ok) return { error: "relay " + r.status + " " + (await r.text()).slice(0, 300) };
  const out = { types: [], calls: [], heard: "", events: [], steps: [], lag: null, delegations: [] };
  const pending = [];
  let buf = "", clientAudioStart = null;
  const dec = new TextDecoder();
  for await (const chunk of r.body) {
    buf += dec.decode(chunk, { stream: true });
    let i;
    while ((i = buf.indexOf("\n")) >= 0) {
      const lineTxt = buf.slice(0, i); buf = buf.slice(i + 1);
      let L; try { L = JSON.parse(lineTxt); } catch (_) { continue; }
      if (L.type === "relay-audio-start") clientAudioStart = Date.now();
      if (L.type === "relay-error" || L.type === "relay-close" || L.type === "relay-end") out.events.push(L.t + " " + L.type + " " + (L.code || "") + " " + (L.reason || L.message || L.why || ""));
      if (L.type !== "event") continue;
      const e = L.event, ty = e.type;
      if (out.types.length < 40 && !/delta$/.test(ty)) out.types.push(L.t + ":" + ty);
      if (clientAudioStart !== null && out.lag === null && L.t > 0) out.lag = (Date.now() - clientAudioStart) - L.t;   // stream delay estimate
      if (ty === "session.input_transcript.delta") out.heard += e.delta || "";
      if (ty === "input-transcription-completed") out.heard += e.transcript || "";
      if (ty === "transcript-fragment" && e.speaker === "user") out.heard += e.delta || "";
      if (ty === "error" || ty === "session.error") out.events.push("error " + JSON.stringify(e).slice(0, 200));
      if (ty === "function-call-arguments-done") { let a = {}; try { a = JSON.parse(e.arguments || "{}"); } catch (_) {} out.calls.push({ at: L.t, name: e.name, args: a }); }
      if (ty === "session.delegation.created" || ty === "delegation-created") {
        out.delegations.push(L.t);
        const at = L.t, heard = out.heard;
        pending.push(ourStep(heard).then((s) => { out.steps.push({ at, ms: s.ms, heard }); if (s.call && s.call.name !== "wait") out.calls.push({ at: at + s.ms, name: s.call.name, args: s.call.args }); }));
      }
      if (ty === "session.closed" || ty === "session-closed") out.seconds = e.usage && e.usage.seconds;
    }
  }
  await Promise.all(pending);
  out.wall = Date.now() - c0;
  return out;
}

for (const clip of clips) {
  if (only && !only.test(clip.id)) continue;
  let r; try { r = await one(clip); } catch (e) { r = { error: String(e && e.message || e) }; }
  const calls = (r.calls || []).sort((a, b) => a.at - b.at).map((c) => ({ ...c, verdict: judge(c, clip.want) }));
  const firstRight = calls.find((c) => c.verdict === "right");
  console.log(JSON.stringify({ kind: "ears", model: MODEL + (live ? " + " + (TAP_MODEL || "luna-fast") : "") + " (gateway relay)", clip: clip.id, lang: clip.lang, noisy: clip.noisy, want: clip.want,
    key_ms: clip.key_ms, end_ms: clip.end_ms, error: r.error,
    first_delegation_after_key_ms: r.delegations && r.delegations.length ? r.delegations[0] - clip.key_ms : null,
    right_after_key_ms: firstRight ? firstRight.at - clip.key_ms : null, right_after_end_ms: firstRight ? firstRight.at - clip.end_ms : null,
    right_before_end: firstRight ? firstRight.at < clip.end_ms : false, right: !!firstRight, wrong: calls.filter((c) => c.verdict === "wrong").length,
    relay_lag_ms: r.lag, seconds: r.seconds, steps: r.steps, calls, variant: process.env.VARIANT || "vad", types: r.types, heard: (r.heard || "").slice(0, 200), events: (r.events || []).slice(0, 5) }));
  await new Promise((res) => setTimeout(res, 600));
}
