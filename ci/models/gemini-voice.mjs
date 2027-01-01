// Voice "ears" test for Gemini Live models: stream each spoken request at real speed to the model, through the
// server's test-phone token (same setup Pilot uses, plus test-only alarm/timer/music tools), and time its tool calls.
// Usage: MODELS=gemini-3.1-flash-live-preview,gemini-live-1 node ci/models/gemini-voice.mjs > results/gemini.jsonl
import fs from "node:fs";
import { BASE, register, judge, APPS } from "./judge.mjs";
const dir = new URL("./audio/", import.meta.url).pathname;
const { clips } = JSON.parse(fs.readFileSync(dir + "manifest.json", "utf8"));
const models = (process.env.MODELS || "gemini-3.1-flash-live-preview").split(",");
const TURN_MS = Number(process.env.TURN_MS || 1000);
const only = process.env.ONLY ? new RegExp(process.env.ONLY) : null;
const H = await register();

async function one(model, clip, tryNo = 1, earlier = []) {
  const pcm = fs.readFileSync(dir + clip.id + ".pcm16k");
  const t0 = Date.now();
  const tr = await fetch(BASE + "/api/v1/voice/realtime", { method: "POST", headers: H, body: JSON.stringify({ apps: APPS, model, test_tools: true }) });
  const tok = await tr.json();
  const tokenMs = Date.now() - t0;
  if (!tok.token) return { error: "token " + tr.status + " " + JSON.stringify(tok).slice(0, 300) };
  if (tok.model !== "models/" + model) return { error: "server gave " + tok.model };
  for (const url of tok.urls.slice(0, 1)) {
    const res = await new Promise((resolve) => {
      const ws = new WebSocket(url + "?access_token=" + encodeURIComponent(tok.token));
      const out = { calls: [], heard: "", events: [] };
      let start = 0, o = 0, iv = null, finished = false;
      const at = () => (start ? Date.now() - start : -1);
      const done = (why) => { if (finished) return; finished = true; out.why = why; clearInterval(iv); try { ws.close(); } catch (_) {} resolve(out); };
      const guard = setTimeout(() => done("timeout"), 40000);
      ws.onopen = () => ws.send(JSON.stringify({ setup: tok.setup }));
      ws.onerror = (e) => out.events.push("error " + (e.message || e.type));
      ws.onclose = (e) => { out.events.push("close " + e.code + " " + String(e.reason).slice(0, 120)); clearTimeout(guard); done("closed"); };
      ws.onmessage = async (e) => {
        const text = typeof e.data === "string" ? e.data : Buffer.from(await e.data.arrayBuffer()).toString();
        let m; try { m = JSON.parse(text); } catch (_) { return; }
        if (m.setupComplete) {
          start = Date.now();
          ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } }));
          let lastTurn = 0;
          iv = setInterval(() => {
            if (o >= pcm.length) {
              clearInterval(iv);
              ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } }));
              setTimeout(() => { clearTimeout(guard); done("end"); }, 5000);
              return;
            }
            ws.send(JSON.stringify({ realtimeInput: { audio: { data: pcm.subarray(o, o + 3200).toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
            o += 3200;
            if (at() - lastTurn >= TURN_MS && o < pcm.length) {
              lastTurn = at();
              ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } }));
              ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } }));
            }
          }, 100);
          return;
        }
        if (m.toolCall) for (const f of m.toolCall.functionCalls || []) {
          out.calls.push({ at: at(), name: f.name, args: f.args });
          ws.send(JSON.stringify({ toolResponse: { functionResponses: [{ id: f.id, name: f.name, response: { result: "Done." } }] } }));
        }
        const sc = m.serverContent;
        if (sc && sc.inputTranscription && sc.inputTranscription.text) out.heard += sc.inputTranscription.text;
      };
    });
    res.events = earlier.concat(res.events);
    if (res.calls.length || res.why === "end" || tryNo >= 2) return { tokenMs, tries: tryNo, ...res };
    // The socket closed early: one more try with a fresh token (a token works once).
    return one(model, clip, tryNo + 1, res.events.concat(["retry after " + res.why]));
  }
}

for (const model of models) for (const clip of clips) {
  if (only && !only.test(clip.id)) continue;
  let r;
  try { r = await one(model, clip); } catch (e) { r = { error: String(e && e.message || e) }; }
  const calls = (r.calls || []).map((c) => ({ ...c, verdict: judge(c, clip.want) }));
  const firstRight = calls.find((c) => c.verdict === "right");
  const rec = {
    kind: "ears", model, clip: clip.id, lang: clip.lang, noisy: clip.noisy, want: clip.want,
    key_ms: clip.key_ms, end_ms: clip.end_ms, token_ms: r.tokenMs, error: r.error, why: r.why,
    first_action_after_key_ms: calls.length ? calls[0].at - clip.key_ms : null,
    right_after_key_ms: firstRight ? firstRight.at - clip.key_ms : null,
    right_before_end: firstRight ? firstRight.at < clip.end_ms : false,
    right: !!firstRight, wrong: calls.filter((c) => c.verdict === "wrong").length,
    calls, heard: r.heard, tries: r.tries, events: (r.events || []).slice(0, 6),
  };
  console.log(JSON.stringify(rec));
  await new Promise((res) => setTimeout(res, 800));
}
