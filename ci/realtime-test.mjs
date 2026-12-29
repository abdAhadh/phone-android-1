// Checks realtime voice without a phone: stream a spoken request (espeak-ng) at real speed to the Live model the
// server picks, in short turns, and print when it calls a tool compared with how much of the audio it had heard.
// Usage: node ci/realtime-test.mjs <pcm-16k-mono-file>
import fs from "node:fs";
const base = process.env.SERVER || "https://phoneagent-ruby.vercel.app";
const pcm = fs.readFileSync(process.argv[2]);
const audioMs = Math.round(pcm.length / 32);
const id = "ci" + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2);
const reg = await fetch(base + "/api/v1/register", { method: "POST", body: JSON.stringify({ install_id: id.slice(0, 30) }) });
const { token } = await reg.json();
const H = { authorization: "Bearer " + token, "content-type": "application/json" };
let t1 = Date.now();
const tr = await fetch(base + "/api/v1/voice/realtime", { method: "POST", headers: H, body: JSON.stringify({ apps: ["Clock", "Chrome", "Messages", "Settings", "YouTube", "Maps", "Spotify"] }) });
const tok = await tr.json();
console.log("realtime token", tr.status, (Date.now() - t1) + " ms", JSON.stringify({ model: tok.model, modality: tok.modality, tried: tok.tried, error: tok.error }));
if (!tok.token) process.exit(1);
const TURN_MS = Number(process.env.TURN_MS || 1000);
for (const url of tok.urls) {
  const res = await new Promise((resolve) => {
    const ws = new WebSocket(url + "?access_token=" + encodeURIComponent(tok.token));
    const out = { events: [], calls: [], usage: null };
    let audioStart = 0, sent = 0;
    const done = (why) => { out.why = why; try { ws.close(); } catch (_) {} resolve(out); };
    const at = () => (audioStart ? Date.now() - audioStart : 0);
    ws.onopen = () => ws.send(JSON.stringify({ setup: tok.setup }));
    ws.onerror = (e) => out.events.push("error " + (e.message || e.type));
    ws.onclose = (e) => { out.events.push("close " + e.code + " " + e.reason); done("closed"); };
    ws.onmessage = async (e) => {
      const text = typeof e.data === "string" ? e.data : Buffer.from(await e.data.arrayBuffer()).toString();
      const m = JSON.parse(text);
      if (m.setupComplete) {
        audioStart = Date.now();
        ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } }));
        let o = 0, lastTurn = 0;
        const iv = setInterval(() => {
          if (o >= pcm.length) {
            clearInterval(iv);
            ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } }));
            out.events.push("audio done " + at());
            setTimeout(() => done("end"), 5000);
            return;
          }
          ws.send(JSON.stringify({ realtimeInput: { audio: { data: pcm.subarray(o, o + 3200).toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
          o += 3200; sent = o;
          if (at() - lastTurn >= TURN_MS && o < pcm.length) {
            lastTurn = at();
            ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } }));
            ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } }));
            out.events.push("turn " + at());
          }
        }, 100);
        return;
      }
      if (m.toolCall) {
        for (const f of m.toolCall.functionCalls || []) {
          out.calls.push({ at: at(), heard_ms: Math.round(sent / 32), of_ms: audioMs, name: f.name, args: f.args });
          ws.send(JSON.stringify({ toolResponse: { functionResponses: [{ id: f.id, name: f.name, response: { result: "Opened." } }] } }));
        }
      }
      if (m.usageMetadata) out.usage = m.usageMetadata;
      if (m.serverContent && m.serverContent.modelTurn) out.audioParts = (out.audioParts || 0) + (m.serverContent.modelTurn.parts || []).filter((p) => p.inlineData).length;
      if (m.serverContent && m.serverContent.turnComplete) out.events.push("turnComplete " + at());
      const sc = m.serverContent;
      if (sc && sc.modelTurn) for (const p of sc.modelTurn.parts || []) if (p.text) out.events.push("text " + at() + " " + JSON.stringify(p.text.slice(0, 60)));
      if (!sc && !m.toolCall && !m.usageMetadata && !m.setupComplete) out.events.push("other " + text.slice(0, 200));
    };
  });
  console.log(JSON.stringify(res, null, 1));
  if (res.calls.length || res.events.some((x) => x.startsWith("text"))) break;
}
