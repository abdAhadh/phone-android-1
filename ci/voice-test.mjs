// Checks the server's voice path end to end, without a phone: register, get a voice token, stream a spoken
// command (made with espeak-ng) to Gemini's live transcription and print what came back, with timings.
// Also times one tiny AI step through the server. Usage: node ci/voice-test.mjs <pcm-16k-mono-file> "<expected words>"
import fs from "node:fs";
const base = process.env.SERVER || "https://phoneagent-ruby.vercel.app";
const pcm = fs.readFileSync(process.argv[2]);
const t0 = Date.now();
const ms = () => Date.now() - t0;
const id = "ci" + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2);
const reg = await fetch(base + "/api/v1/register", { method: "POST", body: JSON.stringify({ install_id: id.slice(0, 30) }) });
const { token } = await reg.json();
console.log("register", reg.status, ms() + " ms");
const H = { authorization: "Bearer " + token, "content-type": "application/json" };

let t1 = Date.now();
const step = await fetch(base + "/api/v1/gemini/gemini-3.5-flash-lite:generateContent", { method: "POST", headers: H,
  body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "Reply with the single word OK." }] }],
    generationConfig: { maxOutputTokens: 20, thinkingConfig: { thinkingLevel: "low" } } }) });
console.log("ai step", step.status, (Date.now() - t1) + " ms", (await step.text()).slice(0, 160).replace(/\s+/g, " "));

t1 = Date.now();
const tr = await fetch(base + "/api/v1/voice/token", { method: "POST", headers: H, body: JSON.stringify({ vocabulary: ["Clock", "Chrome", "YouTube"] }) });
const tok = await tr.json();
console.log("voice token", tr.status, (Date.now() - t1) + " ms", JSON.stringify({ ...tok, token: tok.token ? "(hidden)" : undefined }));
if (!tok.token) process.exit(1);

for (const url of tok.urls) {
  const start = Date.now();
  const res = await new Promise((resolve) => {
    const ws = new WebSocket(url + "?access_token=" + encodeURIComponent(tok.token));
    const out = { url: url.replace(/.*generativelanguage\./, "").slice(0, 60), events: [], finals: "", interim: "" };
    const done = (why) => { out.why = why; try { ws.close(); } catch (_) {} resolve(out); };
    ws.onopen = () => {
      out.events.push("open " + (Date.now() - start));
      const cfg = tok.config || {};
      ws.send(JSON.stringify({ setup: { model: tok.model, generationConfig: { responseModalities: ["TEXT"] },
        inputAudioTranscription: cfg.inputAudioTranscription, realtimeInputConfig: cfg.realtimeInputConfig } }));
    };
    ws.onerror = (e) => { out.events.push("error " + (e.message || e.type)); };
    ws.onclose = (e) => { out.events.push("close " + e.code + " " + e.reason); done("closed"); };
    ws.onmessage = async (e) => {
      const text = typeof e.data === "string" ? e.data : Buffer.from(await e.data.arrayBuffer()).toString();
      const m = JSON.parse(text);
      if (m.setupComplete) {
        out.events.push("setupComplete " + (Date.now() - start));
        ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } }));
        let o = 0;
        const iv = setInterval(() => {
          if (o >= pcm.length) {
            clearInterval(iv);
            ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } }));
            ws.send(JSON.stringify({ realtimeInput: { audioStreamEnd: true } }));
            out.events.push("audio sent " + (Date.now() - start));
            setTimeout(() => done("timeout after end"), 6000);
            return;
          }
          ws.send(JSON.stringify({ realtimeInput: { audio: { data: pcm.subarray(o, o + 3200).toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
          o += 3200;
        }, 100);
        return;
      }
      const sc = m.serverContent;
      if (sc && sc.interimInputTranscription) { out.interim = sc.interimInputTranscription.text; out.events.push("interim " + (Date.now() - start) + " " + JSON.stringify(out.interim)); }
      if (sc && sc.inputTranscription) { out.finals += sc.inputTranscription.text; out.events.push("final " + (Date.now() - start) + " " + JSON.stringify(sc.inputTranscription.text)); }
      if (sc && (sc.turnComplete || sc.generationComplete)) out.events.push("turn/generation complete " + (Date.now() - start));
      if (!sc && !m.setupComplete) out.events.push("other " + text.slice(0, 200));
    };
  });
  console.log(JSON.stringify(res, null, 1));
  if (res.finals || res.interim) { console.log("HEARD:", res.finals || res.interim, "| EXPECTED:", process.argv[3] || ""); break; }
}
