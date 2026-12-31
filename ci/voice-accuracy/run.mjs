// Streams each clip through Phone Agent's live transcription path (server token + Gemini live) exactly like the
// phone does, and reports word error rate per voice. Usage: node run.mjs <clip-dir>
import fs from "node:fs";
const base = process.env.SERVER || "https://phoneagent-ruby.vercel.app";
const dir = process.argv[2];
const NUM = { zero: 0, one: 1, two: 2, three: 3, four: 4, five: 5, six: 6, seven: 7, eight: 8, nine: 9, ten: 10, eleven: 11,
  twelve: 12, fifteen: 15, twenty: 20, thirty: 30, forty: 40, fortyfive: 45, fifty: 50 };
function norm(s) {
  let w = s.toLowerCase().replace(/[’']/g, "").replace(/(\d):(\d)/g, "$1 $2").replace(/[^\p{L}\p{N} ]+/gu, " ").split(/\s+/).filter(Boolean);
  w = w.map((x) => (x in NUM ? String(NUM[x]) : x === "ill" ? "i will" : x === "whats" ? "what is" : x)).join(" ").split(" ");
  const out = [];
  for (const x of w) {   // "20 5" -> "25", "6 45" stays
    const prev = out[out.length - 1];
    if (/^\d$/.test(x) && prev && /^[2-9]0$/.test(prev)) out[out.length - 1] = String(Number(prev) + Number(x)); else out.push(x);
  }
  return out;
}
function wer(ref, hyp) {
  const r = norm(ref), h = norm(hyp);
  const d = Array.from({ length: r.length + 1 }, (_, i) => [i, ...Array(h.length).fill(0)]);
  for (let j = 1; j <= h.length; j++) d[0][j] = j;
  for (let i = 1; i <= r.length; i++) for (let j = 1; j <= h.length; j++)
    d[i][j] = Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + (r[i - 1] === h[j - 1] ? 0 : 1));
  return { errors: d[r.length][h.length], words: r.length };
}
const reg = await (await fetch(base + "/api/v1/register", { method: "POST",
  body: JSON.stringify({ install_id: ("acc" + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2)).slice(0, 30) }) })).json();
const H = { authorization: "Bearer " + reg.token, "content-type": "application/json" };
const vocabulary = ["Swiggy", "WhatsApp", "Uber", "Spotify", "Chrome", "YouTube", "Clock", "Phone Agent"];

async function transcribe(pcm) {
  const tr = await fetch(base + "/api/v1/voice/token", { method: "POST", headers: H, body: JSON.stringify({ vocabulary }) });
  const tok = await tr.json();
  if (!tok.token) return { error: JSON.stringify(tok).slice(0, 300) };
  const start = Date.now();
  return await new Promise((resolve) => {
    const ws = new WebSocket(tok.urls[0] + "?access_token=" + encodeURIComponent(tok.token));
    let finals = "", interim = "", firstWords = 0, sentAt = 0, finalAt = 0, settle = null;
    const done = (why) => { try { ws.close(); } catch (_) {} resolve({ text: (finals || interim).trim(), why, firstWords, afterRelease: finalAt ? finalAt - sentAt : null, mode: tok.config?.inputAudioTranscription?.mode || "plain" }); };
    ws.onopen = () => ws.send(JSON.stringify({ setup: { model: tok.model, generationConfig: { responseModalities: ["TEXT"] },
      inputAudioTranscription: tok.config.inputAudioTranscription, realtimeInputConfig: tok.config.realtimeInputConfig } }));
    ws.onclose = (e) => done("closed " + e.code + " " + e.reason);
    ws.onmessage = async (e) => {
      const m = JSON.parse(typeof e.data === "string" ? e.data : Buffer.from(await e.data.arrayBuffer()).toString());
      if (m.setupComplete) {
        ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } }));
        let o = 0;
        const iv = setInterval(() => {
          if (o >= pcm.length) {
            clearInterval(iv); sentAt = Date.now();
            ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } }));
            ws.send(JSON.stringify({ realtimeInput: { audioStreamEnd: true } }));
            setTimeout(() => done("timeout"), 4000);
            return;
          }
          ws.send(JSON.stringify({ realtimeInput: { audio: { data: pcm.subarray(o, o + 3200).toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
          o += 3200;
        }, 100);
      }
      const sc = m.serverContent;
      if (sc?.interimInputTranscription) { interim = sc.interimInputTranscription.text; if (!firstWords) firstWords = Date.now() - start; }
      if (sc?.inputTranscription) {
        finals += (finals && !sc.inputTranscription.text.startsWith(" ") ? " " : "") + sc.inputTranscription.text;
        if (!firstWords) firstWords = Date.now() - start;
        if (sentAt) { finalAt = Date.now(); clearTimeout(settle); settle = setTimeout(() => done("final"), 350); }
      }
      if (sc && (sc.turnComplete || sc.generationComplete) && sentAt && finals) { finalAt = finalAt || Date.now(); clearTimeout(settle); settle = setTimeout(() => done("turn"), 120); }
    };
  });
}

// clips.json (from make-audio.py) says what each clip says and which group it belongs to.
const clips = JSON.parse(fs.readFileSync(dir + "/clips.json", "utf8"));
const totals = {};
for (const c of clips) {
  const t = (totals[c.group] ||= { errors: 0, words: 0, exact: 0, n: 0, release: [] });
  const r = await transcribe(fs.readFileSync(c.file));
  const s = wer(c.ref, r.text || "");
  t.errors += s.errors; t.words += s.words; t.n++; if (s.errors === 0) t.exact++; if (r.afterRelease != null) t.release.push(r.afterRelease);
  console.log(`${c.group}\t${s.errors}/${s.words}\t${JSON.stringify(c.ref)} > ${JSON.stringify(r.text || r.error || "")}\t(first words ${r.firstWords} ms, final ${r.afterRelease} ms after release, ${r.why}, ${r.mode})`);
}
console.log("\nSUMMARY (word error rate after normalising numbers and punctuation)");
for (const [v, t] of Object.entries(totals)) {
  const rel = t.release.sort((a, b) => a - b);
  console.log(`${v}\tWER ${(100 * t.errors / Math.max(1, t.words)).toFixed(1)}%\t${t.exact}/${t.n} exact\tmedian final-after-release ${rel.length ? rel[Math.floor(rel.length / 2)] : "-"} ms`);
}
