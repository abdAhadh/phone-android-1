// v0.11 step 0: the ears through the server's two-way session (/api/v1/voice/live), like a phone would use it.
// For each clip: open the session, send the apps, stream the sound at real speed (100 ms pieces) and 1.5 s of
// silence, and log every message with its time from the start of the sound.
// EARS_SILENCE_MS: the gateway's pause setting (empty = its default). EARS_LONG=1: also hold one session open with
// silence to see the time-limit warning and the close.
import fs from "node:fs";
import { BASE, register, APPS } from "./judge.mjs";
const dir = new URL("./audio/", import.meta.url).pathname;
const { clips } = JSON.parse(fs.readFileSync(dir + "manifest.json", "utf8"));
const H = await register();
const WS = BASE.replace(/^http/, "ws") + "/api/v1/voice/live?debug=1" + (process.env.EARS_MODEL ? "&model=" + encodeURIComponent(process.env.EARS_MODEL) : "");
const SIL = process.env.EARS_SILENCE_MS || "";
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function session(pcm, opts = {}) {
  return new Promise((resolve) => {
    const out = { msgs: [], calls: [], heard: [], errors: [], openMs: null, readyMs: null };
    const c0 = Date.now(); let audioStart = null, done = false;
    let ws;
    try { ws = new WebSocket(WS, { headers: { authorization: H.authorization } }); } catch (e) { out.errors.push("connect " + e.message); return resolve(out); }
    const finish = (why) => { if (done) return; done = true; out.end = why; try { ws.close(); } catch (_) {} resolve(out); };
    const guard = setTimeout(() => finish("guard"), opts.holdMs ? opts.holdMs + 30000 : 25000);
    ws.binaryType = "arraybuffer";
    ws.onopen = () => {
      out.openMs = Date.now() - c0;
      ws.send(JSON.stringify({ type: "start", apps: opts.apps || APPS.join(", "), open_app: opts.openApp || "Home screen", silence_ms: SIL || undefined, modality: process.env.EARS_MODALITY || undefined,
        notes: opts.notes || [] }));
      // the phone starts sending sound at once (it buffers from the tap); the server queues it until the gateway is ready
      audioStart = Date.now();
      let o = 0;
      const iv = setInterval(() => {
        if (done) return clearInterval(iv);
        if (o >= pcm.length) { clearInterval(iv); out.audioEndMs = Date.now() - audioStart; if (!opts.holdMs) setTimeout(() => finish("done"), 6000); return; }
        const n = opts.burst ? 3200 * opts.burst : 3200;
        if (opts.burst && (Date.now() - audioStart) < (o / 32) - 50) return;   // bursts: send a second at once, then wait
        ws.send(pcm.subarray(o, o + n)); o += n;
      }, opts.burst ? 50 : 100);
      if (opts.noteAtMs) setTimeout(() => ws.send(JSON.stringify({ type: "note", text: "The hands: opened the clock app (open_app)" })), opts.noteAtMs);
      if (opts.holdMs) setTimeout(() => finish("held"), opts.holdMs);
    };
    ws.onerror = (e) => out.errors.push("ws error " + (e && (e.message || e.type)));
    ws.onclose = (e) => { out.closeCode = e.code; clearTimeout(guard); finish("closed " + e.code); };
    ws.onmessage = (e) => {
      let m; try { m = JSON.parse(String(e.data)); } catch (_) { return; }
      const at = audioStart ? Date.now() - audioStart : null;
      out.msgs.push(at + ":" + m.type + (m.name ? "/" + m.name : "") + (m.why ? "/" + m.why : "") + (m.event ? "/" + m.event + (m.event === "custom" || m.event === "error" ? " " + String(m.body).slice(0, 160) : "") : ""));
      if (m.type === "ready") out.readyMs = at;
      if (m.type === "heard") out.heard.push({ at, text: m.text, final: m.final });
      if (m.type === "call") { out.calls.push({ at, name: m.name, args: m.args }); ws.send(JSON.stringify({ type: "result", id: m.id, output: "ok" })); }
      if (m.type === "error") out.errors.push(m.message);
    };
  });
}

const want = (w) => (w.app || w.page || (w.has && w.has[0]) || (w.hour !== undefined ? w.hour + ":" + w.minute : "") || (w.seconds ? w.seconds + "s" : "") || w.action || "");
const only = process.env.ONLY ? new RegExp(process.env.ONLY) : null;
for (const clip of clips) {
  if (only && !only.test(clip.id)) continue;
  const pcm = Buffer.concat([fs.readFileSync(dir + clip.id + ".pcm16k"), Buffer.alloc(16000 * 2 * 1.5)]);
  const r = await session(pcm);
  const req = r.calls.find((c) => c.name === "request");
  console.log(JSON.stringify({ kind: "ears-live", silence_ms: SIL || "default", modality: process.env.EARS_MODALITY || "audio", clip: clip.id, lang: clip.lang, noisy: clip.noisy, want: want(clip.want),
    key_ms: clip.key_ms, end_ms: clip.end_ms, open_ms: r.openMs, ready_ms: r.readyMs,
    request_after_end_ms: req ? req.at - clip.end_ms : null, goal: req ? req.args.goal : null, calls: r.calls, repeats: r.calls.filter((c) => c.name === "request").length - 1,
    partial_words: r.heard.filter((h) => !h.final).length, heard: r.heard.map((h) => h.at + (h.final ? "F" : "p") + ":" + h.text).slice(0, 12),
    errors: r.errors.slice(0, 5), end: r.end, msgs: r.msgs.slice(0, 30) }));
  await sleep(500);
}
// As pilot's app does it (v0.11 step 4: the gateway closed 1008 there): the emulator's app list, a package name as
// the app on screen, 2.3 s of quiet before the words; then bursts; then a note in the middle.
if (process.env.EARS_APP) {
  const appList = "Calendar, Camera, Chrome, Clock, Contacts, Drive, Files, Gmail, Google, Maps, Messages, Phone, Photos, Play Store, Settings, YouTube, YouTube Music, pilot";
  const clip = clips.find((c) => c.id === "en-clock");
  const lead = Buffer.alloc(16000 * 2 * 2.3);
  const pcm = Buffer.concat([lead, fs.readFileSync(dir + clip.id + ".pcm16k"), Buffer.alloc(16000 * 2 * 6)]);
  for (const [name, opts] of [["app-like", { apps: appList, openApp: "com.google.android.apps.nexuslauncher" }],
      ["app-burst", { apps: appList, openApp: "com.google.android.apps.nexuslauncher", burst: 10 }],
      ["app-note-quiet", { apps: appList, openApp: "Home screen", noteAtMs: 1200 }],
      ["app-note-speech", { apps: appList, openApp: "Home screen", noteAtMs: 3300 }],
      ["probe-plain", {}]]) {
    const r = await session(pcm, opts);
    console.log(JSON.stringify({ kind: "ears-app", name, calls: r.calls, errors: r.errors, end: r.end, closeCode: r.closeCode, msgs: r.msgs.filter((m) => !/heard|speech/.test(m)).slice(0, 30) }));
    await sleep(500);
  }
}
// Replay of what the app sent one session (test build dump), at the same times: does the server alone go deaf too?
if (process.env.EARS_REPLAY) {
  const rdir = new URL("./replay/", import.meta.url).pathname;
  const pcmAll = fs.readFileSync(rdir + "a.pcm");
  const rows = fs.readFileSync(rdir + "a.txt", "utf8").trim().split("\n").map((l) => l.split(" ").map(Number));
  // Variants to find what the first request's miss comes from: the mic's 50 ms pieces, or its faint noise before the words.
  const firstLoud = rows.findIndex(([ms, off, len]) => { for (let i = off; i + 1 < off + len; i += 64) if (Math.abs(pcmAll.readInt16LE(i)) > 500) return true; return false; });
  const regroup = (rs) => { const out = []; for (let i = 0; i < rs.length; i++) { const [ms, off, len] = rs[i];
      if (len === 1600 && i + 1 < rs.length && rs[i + 1][2] === 1600 && rs[i + 1][1] === off + 1600) { out.push([rs[i + 1][0], off, 3200]); i++; } else out.push(rs[i]); } return out; };
  const zeroed = Buffer.from(pcmAll); if (firstLoud > 0) zeroed.fill(0, 0, rows[firstLoud][1]);
  for (const [name, fill, rs, buf] of [["replay-filled", true, rows, pcmAll], ["replay-filled-100ms", true, regroup(rows), pcmAll],
      ["replay-filled-zeros-before", true, rows, zeroed], ["replay-filled-both", true, regroup(rows), zeroed]]) {
    const pcmUse = buf;
    const r = await new Promise((resolve) => {
      const out = { msgs: [], calls: [], errors: [] };
      const ws = new WebSocket(WS, { headers: { authorization: H.authorization } });
      ws.binaryType = "arraybuffer";
      let t0 = 0, done = false;
      const fin = (why) => { if (done) return; done = true; out.end = why; try { ws.close(); } catch (_) {} resolve(out); };
      ws.onopen = async () => {
        t0 = Date.now();
        ws.send(JSON.stringify({ type: "start", apps: "Calendar, Camera, Chrome, Clock, Contacts, Drive, Files, Gmail, Google, Maps, Messages, Phone, Photos, Play Store, Settings, YouTube, YouTube Music, pilot", open_app: "com.google.android.apps.nexuslauncher", notes: [] }));
        let lastMs = 0;
        for (const [ms, off, len] of rs) {
          if (done) break;
          if (fill) {   // keep the stream going through the gaps with quiet, 100 ms at a time
            while (ms - lastMs > 150) { await sleep(Math.max(0, t0 + lastMs + 100 - Date.now())); ws.send(Buffer.alloc(3200)); lastMs += 100; }
          }
          const wait = t0 + ms - Date.now(); if (wait > 0) await sleep(wait);
          ws.send(pcmUse.subarray(off, off + len)); lastMs = ms;
        }
        await sleep(4000); fin("done");
      };
      ws.onclose = (e) => fin("closed " + e.code);
      ws.onmessage = (e) => {
        let m; try { m = JSON.parse(String(e.data)); } catch (_) { return; }
        const at = Date.now() - t0;
        if (m.type === "call") { out.calls.push(at + " " + m.name + " " + JSON.stringify(m.args).slice(0, 80)); ws.send(JSON.stringify({ type: "result", id: m.id, output: "ok" })); }
        if (m.type === "error") out.errors.push(m.message);
        if (m.type === "ready" || (m.type === "gw" && m.event === "custom") || m.type === "speech") out.msgs.push(at + ":" + m.type + (m.body ? " " + String(m.body).slice(60, 130) : "") + (m.on !== undefined ? " " + m.on : ""));
      };
    });
    console.log(JSON.stringify({ kind: "ears-replay", name, calls: r.calls, errors: r.errors, end: r.end, msgs: r.msgs.slice(0, 30) }));
    await sleep(1000);
  }
}
// A note, then a follow-up that only makes sense with it
{
  const clip = clips.find((c) => c.id === "en-whatsapp") || clips[0];
  const pcm = Buffer.concat([fs.readFileSync(dir + clip.id + ".pcm16k"), Buffer.alloc(16000 * 2 * 1.5)]);
  const r = await session(pcm, { notes: ["Pilot is holding a send for the user's yes, id a1: WhatsApp message to Mom: \"i will be late\"."] });
  console.log(JSON.stringify({ kind: "ears-note", clip: clip.id, calls: r.calls, errors: r.errors, msgs: r.msgs.slice(0, 30) }));
}
// Two requests in one session: the second must come through after the first call's result (no close in between).
{
  const a = clips.find((c) => c.id === "en-clock"), b = clips.find((c) => c.id === "en-alarm1730");
  const pcm = Buffer.concat([fs.readFileSync(dir + a.id + ".pcm16k"), Buffer.alloc(16000 * 2 * 3), fs.readFileSync(dir + b.id + ".pcm16k"), Buffer.alloc(16000 * 2 * 2)]);
  const r = await session(pcm);
  console.log(JSON.stringify({ kind: "ears-two", calls: r.calls.map((c) => c.at + " " + c.name + " " + JSON.stringify(c.args)), errors: r.errors, end: r.end, msgs: r.msgs.filter((m) => !/heard|speech/.test(m)).slice(0, 20) }));
}
if (process.env.EARS_LONG) {
  const r = await session(Buffer.alloc(16000 * 2 * 290), { holdMs: 300000 });
  console.log(JSON.stringify({ kind: "ears-long", calls: r.calls, errors: r.errors, end: r.end, closeCode: r.closeCode, msgs: r.msgs.filter((m) => !/heard|speech/.test(m)).slice(0, 20) }));
}
