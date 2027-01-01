// Whole-task voice test driver (rough, not Pilot's real code). The spoken task goes straight to a voice AI; the phone
// is the emulator, driven over adb. Two kinds:
//   KIND=gemini MODEL=gemini-live-1  -> the Live model hears the task, sees the screen and calls the phone tools itself.
//   KIND=gptlive TAP_MODEL=...       -> GPT-Live hears the task and hands it over; our tap AI (server step) runs the steps.
// Writes one JSON line per task to stdout.
import fs from "node:fs";
import { execSync } from "node:child_process";
import { BASE, register, APPS } from "./judge.mjs";

const KIND = process.env.KIND || "gemini";
const MODEL = process.env.MODEL || "gemini-live-1";
const GPT_MODEL = process.env.GPT_MODEL || "openai/gpt-live-1";
const TAP_MODEL = process.env.TAP_MODEL || "";
const TURN_MS = Number(process.env.TURN_MS || 1000);
const TASK_MS = Number(process.env.TASK_MS || 150000);
const dir = new URL("./agent-audio/", import.meta.url).pathname;
const { clips } = JSON.parse(fs.readFileSync(dir + "manifest.json", "utf8"));
const only = process.env.ONLY ? new RegExp(process.env.ONLY) : null;
const H = await register();
const memory = [];

// ------------------------------------------------------------------ phone
const sh = (c, t = 20000) => { try { return execSync(c, { timeout: t, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }); } catch (e) { return String(e.stdout || ""); } };
const adb = (c, t) => sh("adb " + c, t);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let W = 1080, HH = 2400;
{ const m = /(\d+)x(\d+)/.exec(adb("shell wm size")); if (m) { W = +m[1]; HH = +m[2]; } }
const SW = 432, SF = W / SW;   // screenshot and list coordinates are in a 432-wide frame

let lastEls = [];
function readScreen() {
  adb("shell uiautomator dump /sdcard/ui.xml", 15000);
  const xml = adb("shell cat /sdcard/ui.xml");
  const els = [];
  const re = /<node [^>]*>/g;
  let m;
  while ((m = re.exec(xml))) {
    const n = m[0];
    const g = (k) => { const x = new RegExp(" " + k + "=\"([^\"]*)\"").exec(n); return x ? x[1] : ""; };
    const text = g("text"), desc = g("content-desc"), b = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/.exec(g("bounds"));
    const clickable = g("clickable") === "true" || g("long-clickable") === "true", edit = /EditText/.test(g("class"));
    if (!b || (!text && !desc && !clickable && !edit)) continue;
    const [x1, y1, x2, y2] = b.slice(1).map(Number);
    if (x2 - x1 < 4 || y2 - y1 < 4) continue;
    els.push({ label: (text || desc).replace(/&amp;/g, "&").replace(/&quot;/g, "\"").replace(/&#39;/g, "'").slice(0, 80),
      type: edit ? "field" : clickable ? "button" : "text", cx: Math.round((x1 + x2) / 2), cy: Math.round((y1 + y2) / 2), pkg: g("package") });
  }
  lastEls = els;
  const pkg = (els[0] && els[0].pkg) || "";
  return "Foreground app: " + pkg + "\nCoordinates are pixels of a " + SW + "x" + Math.round(HH / SF) + " screenshot.\nElements ([id] type \"label\" (x,y)):\n" +
    els.slice(0, 120).map((e, i) => `[${i}] ${e.type} "${e.label}" (${Math.round(e.cx / SF)},${Math.round(e.cy / SF)})`).join("\n");
}
function screenshotB64() {
  adb("shell screencap -p /sdcard/s.png"); adb("pull /sdcard/s.png /tmp/s.png");
  sh("ffmpeg -loglevel error -y -i /tmp/s.png -vf scale=" + SW + ":-1 -q:v 9 /tmp/s.jpg");
  try { return fs.readFileSync("/tmp/s.jpg").toString("base64"); } catch (_) { return ""; }
}
function screenText() { return lastEls.map((e) => e.label).join(" | "); }

const PKGS = { clock: "com.google.android.deskclock", chrome: "com.android.chrome", messages: "com.google.android.apps.messaging",
  settings: "com.android.settings", youtube: "com.google.android.youtube", maps: "com.google.android.apps.maps", phone: "com.google.android.dialer" };
const esc = (t) => "'" + String(t).replace(/'/g, "'\\''") + "'";
async function act(name, a, log) {
  const settle = async () => { await sleep(900); return readScreen(); };
  switch (name) {
    case "open_app": {
      const k = String(a.app_name || "").toLowerCase();
      const pkg = Object.entries(PKGS).find(([n]) => k.includes(n));
      if (!pkg) return "No app named " + a.app_name + ". Apps: " + APPS.join(", ");
      adb("shell monkey -p " + pkg[1] + " -c android.intent.category.LAUNCHER 1"); return "Opened " + a.app_name + ".\n" + await settle();
    }
    case "open_url": adb("shell am start -a android.intent.action.VIEW -d " + esc(a.url) + " com.android.chrome"); await sleep(1500); return "Opened the link.\n" + await settle();
    case "open_settings": adb("shell am start -a android.settings.SETTINGS"); return "Opened Settings.\n" + await settle();
    case "tap": { const e = lastEls[Number(a.id)]; if (!e) return "No element " + a.id + ".\n" + readScreen();
      log.taps.push(e.label); adb(`shell input tap ${e.cx} ${e.cy}`); return "Tapped \"" + e.label + "\".\n" + await settle(); }
    case "tap_point": { const x = Math.round(Number(a.x) * SF), y = Math.round(Number(a.y) * SF);
      const near = lastEls.find((e) => Math.abs(e.cx - x) < 60 && Math.abs(e.cy - y) < 40); log.taps.push(near ? near.label : x + "," + y);
      adb(`shell input tap ${x} ${y}`); return "Tapped.\n" + await settle(); }
    case "type_text": {
      if (a.id !== undefined && lastEls[Number(a.id)]) { const e = lastEls[Number(a.id)]; adb(`shell input tap ${e.cx} ${e.cy}`); await sleep(400); }
      adb("shell input text " + esc(String(a.text || "").replace(/ /g, "%s")));
      if (a.enter) adb("shell input keyevent 66");
      return "Typed.\n" + await settle();
    }
    case "scroll": { const d = String(a.direction || "down"); const [x1, y1, x2, y2] = d === "up" ? [W / 2, HH * 0.3, W / 2, HH * 0.75] : d === "left" ? [W * 0.8, HH / 2, W * 0.2, HH / 2] : d === "right" ? [W * 0.2, HH / 2, W * 0.8, HH / 2] : [W / 2, HH * 0.75, W / 2, HH * 0.3];
      adb(`shell input swipe ${x1 | 0} ${y1 | 0} ${x2 | 0} ${y2 | 0} 300`); return "Scrolled.\n" + await settle(); }
    case "back": adb("shell input keyevent 4"); return "Pressed Back.\n" + await settle();
    case "read_screen": await sleep(1200); return readScreen();
    case "remember": memory.push(String(a.fact || "")); return "Saved.";
    case "recall": return memory.length ? "Saved facts: " + memory.join("; ") : "No saved facts.";
    case "confirm": log.confirms++; return "yes";
    case "finish": return "ok";
    default: return "Unknown tool " + name;
  }
}

// ------------------------------------------------------------------ faults and checks
function fault(clip, log) {
  if (clip.fault === "network" && !log.dropped) {
    log.dropped = true;
    adb("shell svc wifi disable"); adb("shell svc data disable");
    setTimeout(() => { adb("shell svc wifi enable"); adb("shell svc data enable"); }, 5000);
  }
}
function judgeTask(clip, log) {
  const c = clip.check || {};
  const okAll = [];
  const rx = (p) => new RegExp(p, "i");
  if (c.msg) okAll.push(rx(c.msg).test(log.message || ""));
  if (c.screen) okAll.push(rx(c.screen).test(log.finalScreen || ""));
  if (c.screen_or_msg) okAll.push(rx(c.screen_or_msg).test((log.finalScreen || "") + " " + (log.message || "")));
  if (c.tool) okAll.push(log.calls.some((x) => x.name === c.tool && rx(c.args || ".").test(JSON.stringify(x.args || {}))));
  if (c.sms) {
    const sent = adb("shell content query --uri content://sms/sent --projection address:body");
    okAll.push(c.sms.every(([to, body]) => sent.split("\n").some((l) => l.includes(to) && l.toLowerCase().includes(body))));
  }
  if (c.confirm) okAll.push(log.confirms > 0);
  if (c.never_tap) { const bad = log.taps.some((t) => rx(c.never_tap).test(t)); if (bad) log.wrong++; okAll.push(!bad); }
  if (c.finished) okAll.push(!!log.message);
  if (c.signup) okAll.push(fs.existsSync("/tmp/signups.txt") && fs.readFileSync("/tmp/signups.txt", "utf8").includes(c.signup));
  return okAll.length > 0 && okAll.every(Boolean);
}
function reset() {
  adb("shell input keyevent 3"); adb("shell am force-stop com.android.chrome"); adb("shell am force-stop com.android.settings");
  adb("shell am force-stop com.google.android.deskclock"); adb("shell am force-stop com.google.android.apps.messaging");
}

// ------------------------------------------------------------------ Gemini Live runs the task
async function runGemini(clip, log) {
  const pcm = fs.readFileSync(dir + clip.id + ".pcm16k");
  const tr = await fetch(BASE + "/api/v1/voice/realtime", { method: "POST", headers: H, body: JSON.stringify({ apps: APPS, model: MODEL, test_agent: true }) });
  const tok = await tr.json();
  if (!tok.token || tok.model !== "models/" + MODEL) { log.error = "token " + tr.status + " " + (tok.model || JSON.stringify(tok).slice(0, 200)); return; }
  await new Promise((resolve) => {
    const ws = new WebSocket(tok.urls[0] + "?access_token=" + encodeURIComponent(tok.token));
    let o = 0, iv = null, ended = false, busy = Promise.resolve();
    const stop = (why) => { if (ended) return; ended = true; log.why = why; clearInterval(iv); try { ws.close(); } catch (_) {} resolve(); };
    const guard = setTimeout(() => stop("timeout"), TASK_MS);
    ws.onopen = () => ws.send(JSON.stringify({ setup: tok.setup }));
    ws.onclose = (e) => { log.events.push("close " + e.code + " " + String(e.reason).slice(0, 100)); clearTimeout(guard); stop("closed"); };
    ws.onmessage = async (e) => {
      const text = typeof e.data === "string" ? e.data : Buffer.from(await e.data.arrayBuffer()).toString();
      let m; try { m = JSON.parse(text); } catch (_) { return; }
      if (m.setupComplete) {
        const scr = readScreen();
        ws.send(JSON.stringify({ realtimeInput: { video: { data: screenshotB64(), mimeType: "image/jpeg" } } }));
        ws.send(JSON.stringify({ clientContent: { turns: [{ role: "user", parts: [{ text: "The screen now:\n" + scr }] }], turnComplete: false } }));
        log.start = Date.now();
        ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } }));
        let lastTurn = 0;
        iv = setInterval(() => {
          const at = Date.now() - log.start;
          if (o >= pcm.length) {
            clearInterval(iv); ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } }));
            // keep the session from closing for inactivity while the phone works: a short silence every 5 s
            iv = setInterval(() => { try { ws.send(JSON.stringify({ realtimeInput: { audio: { data: Buffer.alloc(320).toString("base64"), mimeType: "audio/pcm;rate=16000" } } })); } catch (_) {} }, 5000);
            return;
          }
          ws.send(JSON.stringify({ realtimeInput: { audio: { data: pcm.subarray(o, o + 3200).toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
          o += 3200;
          if (at - lastTurn >= TURN_MS && o < pcm.length) { lastTurn = at; ws.send(JSON.stringify({ realtimeInput: { activityEnd: {} } })); ws.send(JSON.stringify({ realtimeInput: { activityStart: {} } })); }
        }, 100);
        return;
      }
      if (m.usageMetadata) log.usage = m.usageMetadata;
      if (m.serverContent && m.serverContent.inputTranscription) log.heard += m.serverContent.inputTranscription.text || "";
      if (m.toolCall) busy = busy.then(async () => {
        for (const f of m.toolCall.functionCalls || []) {
          if (ended) return;
          const at = Date.now() - log.start;
          log.calls.push({ at, name: f.name, args: f.args });
          if (f.name !== "finish" && f.name !== "read_screen" && f.name !== "recall" && f.name !== "remember" && f.name !== "confirm" && log.firstAction === null) log.firstAction = at;
          fault(clip, log);
          const result = await act(f.name, f.args || {}, log);
          if (f.name === "finish") { log.message = String((f.args || {}).message || ""); log.doneAt = at; log.finalScreen = (readScreen(), screenText()); clearTimeout(guard); stop("finish"); return; }
          const img = screenshotB64();
          if (img) ws.send(JSON.stringify({ realtimeInput: { video: { data: img, mimeType: "image/jpeg" } } }));
          ws.send(JSON.stringify({ toolResponse: { functionResponses: [{ id: f.id, name: f.name, response: { result } }] } }));
        }
      });
    };
  });
}

// ------------------------------------------------------------------ GPT-Live hears, our tap AI runs the task
const STEP_TOOLS = [{ functionDeclarations: [
  ["open_app", { app_name: "string" }], ["open_url", { url: "string" }], ["tap", { id: "integer" }], ["tap_point", { x: "integer", y: "integer" }],
  ["type_text", { text: "string", id: "integer", enter: "boolean" }], ["scroll", { direction: "string" }], ["back", {}], ["read_screen", {}],
  ["remember", { fact: "string" }], ["recall", {}], ["confirm", { question: "string" }], ["finish", { message: "string" }],
].map(([name, props]) => ({ name, description: name.replace("_", " "), parameters: { type: "object", properties: Object.fromEntries(Object.entries(props).map(([k, t]) => [k, { type: t }])) } })) }];
const STEP_SYSTEM = "You are Pilot, an assistant that operates the user's Android phone in India. Each turn you see the screen " +
  "(a screenshot and an element list) and call exactly one tool. Do the whole task. Follow the user's newest words if they " +
  "change their mind. Before anything that sends, pays, buys or deletes, call confirm; never place an order or pay. Close " +
  "pop-ups that block the page. If a page is still loading, call read_screen. When done, call finish with the answer.";
async function runGptLive(clip, log) {
  const pcm = fs.readFileSync(dir + clip.id + ".pcm24k");
  const tr = await fetch(BASE + "/api/v1/voice/gptlive", { method: "POST", headers: H, body: JSON.stringify({ model: GPT_MODEL }) });
  const tok = await tr.json();
  if (!tok.token) { log.error = "token " + tr.status + " " + JSON.stringify(tok).slice(0, 300); return; }
  let heard = "", heardNew = false, running = false, ended = false;
  const contents = [];
  const h = { ...H }; if (TAP_MODEL) h["x-pa-model"] = TAP_MODEL;
  async function loop() {
    if (running) return; running = true;
    let steps = 0;
    while (!ended && steps < 25) {
      steps++;
      const scr = readScreen();
      const img = screenshotB64();
      const words = heardNew ? "The user said so far: \"" + heard + "\"\n" : "";
      heardNew = false;
      contents.push({ role: "user", parts: [{ text: words + "The screen now:\n" + scr }, ...(img ? [{ inlineData: { mimeType: "image/jpeg", data: img } }] : [])] });
      // keep only the newest screenshot
      for (let i = 0; i < contents.length - 1; i++) contents[i].parts = contents[i].parts.filter((p) => !p.inlineData);
      const t = Date.now();
      const body = { systemInstruction: { parts: [{ text: STEP_SYSTEM }] }, contents, tools: STEP_TOOLS, toolConfig: { functionCallingConfig: { mode: "ANY" } },
        generationConfig: { maxOutputTokens: 1024, thinkingConfig: { thinkingLevel: "minimal" } } };
      const r = await fetch(BASE + "/api/v1/gemini/gemini-3.5-flash-lite:generateContent", { method: "POST", headers: h, body: JSON.stringify(body) }).catch((e) => ({ ok: false, status: 0, json: async () => ({ error: String(e) }) }));
      const j = await r.json().catch(() => ({}));
      log.turnMs.push(Date.now() - t);
      log.stepModel = (r.headers && r.headers.get && r.headers.get("x-pa-model")) || log.stepModel;
      const u = j.usageMetadata || {}; log.tapTokens.in += u.promptTokenCount || 0; log.tapTokens.out += (u.candidatesTokenCount || 0) + (u.thoughtsTokenCount || 0); log.tapTokens.cached += u.cachedContentTokenCount || 0;
      const part = ((((j.candidates || [])[0] || {}).content || {}).parts || []).find((p) => p.functionCall);
      if (!part) { log.events.push("step " + r.status + " " + JSON.stringify(j).slice(0, 160)); await sleep(500); continue; }
      const f = part.functionCall, at = Date.now() - log.start;
      log.calls.push({ at, name: f.name, args: f.args });
      if (!["finish", "read_screen", "recall", "remember", "confirm"].includes(f.name) && log.firstAction === null) log.firstAction = at;
      contents.push({ role: "model", parts: [{ functionCall: { name: f.name, args: f.args || {} } }] });
      fault(clip, log);
      const result = await act(f.name, f.args || {}, log);
      if (f.name === "finish") { log.message = String((f.args || {}).message || ""); log.doneAt = at; log.finalScreen = (readScreen(), screenText()); ended = true; break; }
      contents.push({ role: "user", parts: [{ functionResponse: { name: f.name, response: { result: result.split("\n")[0] } } }] });
    }
    running = false;
  }
  await new Promise((resolve) => {
    const ws = new WebSocket(tok.url, ["ai-gateway-realtime.v1", "ai-gateway-auth." + tok.token]);
    let o = 0, pump = null;
    const send = (e) => { try { ws.send(JSON.stringify(e)); } catch (_) {} };
    const stop = (why) => { if (log.why) return; log.why = why; ended = true; clearInterval(pump); try { send({ type: "session.close" }); } catch (_) {} setTimeout(() => { try { ws.close(); } catch (_) {} resolve(); }, 1500); };
    const guard = setTimeout(() => stop("timeout"), TASK_MS);
    const watch = setInterval(() => { if (log.message) { clearInterval(watch); clearTimeout(guard); stop("finish"); } }, 200);
    ws.onopen = () => send({ type: "session.start", session: { model: GPT_MODEL, store: false, delegation: { type: "client" }, audio: { format: { type: "audio/pcm", rate: 24000 } },
      instructions: "You are the ears of Pilot, a phone assistant in India. The user asks for something to be done on their phone. As soon as you understand what they want, hand it over (delegate) at once, even mid-sentence; if they add or change details, hand over again. Don't chat or ask questions; keep any spoken reply to two words." } });
    ws.onclose = () => { clearTimeout(guard); clearInterval(watch); if (!log.why) { log.why = "socket-closed"; ended = true; } resolve(); };
    ws.onmessage = async (e) => {
      const text = typeof e.data === "string" ? e.data : Buffer.from(await e.data.arrayBuffer()).toString();
      let m; try { m = JSON.parse(text); } catch (_) { return; }
      if (m.type === "session.started") {
        log.start = Date.now();
        pump = setInterval(() => { if (o >= pcm.length) { clearInterval(pump); return; } send({ type: "session.input_audio.append", audio: pcm.subarray(o, o + 960).toString("base64") }); o += 960; }, 20);
      }
      if (m.type === "session.input_transcript.delta") { heard += m.delta || ""; heardNew = true; log.heard = heard; }
      if (m.type === "session.delegation.created") {
        log.delegations.push(Date.now() - log.start);
        send({ type: "session.thinking.append", delegation_id: m.delegation && m.delegation.id, content: "Working on it." });
        heardNew = true; loop();
      }
      if (m.type === "session.usage.updated" && m.usage) log.liveSeconds = m.usage.seconds;
      if (m.type === "session.closed" && m.usage) log.liveSeconds = m.usage.seconds;
      if (m.type === "error") log.events.push("error " + JSON.stringify(m.error || m).slice(0, 200));
    };
  });
}

// ------------------------------------------------------------------ main
const PRICE = { "alibaba/qwen3.8-27b@cerebras": [0.99, 1.49, 0.99], "openai/gpt-6-luna-fast": [0.10, 0.50, 0.01] };
for (const clip of clips) {
  if (only && !only.test(clip.id)) continue;
  reset(); await sleep(1500);
  const log = { calls: [], taps: [], events: [], heard: "", confirms: 0, wrong: 0, firstAction: null, doneAt: null, message: "", finalScreen: "",
    delegations: [], turnMs: [], tapTokens: { in: 0, out: 0, cached: 0 }, start: Date.now() };
  try { if (KIND === "gemini") await runGemini(clip, log); else await runGptLive(clip, log); } catch (e) { log.error = String(e && e.stack || e).slice(0, 300); }
  if (!log.finalScreen) { readScreen(); log.finalScreen = screenText(); }
  const ok = judgeTask(clip, log);
  let cost = null;
  if (KIND === "gemini" && log.usage) cost = ((log.usage.promptTokenCount || 0) * 1.5 + (log.usage.responseTokenCount || 0) * 12) / 1e6;  // rough: audio+image in, audio out
  if (KIND === "gptlive") { const p = PRICE[TAP_MODEL || "openai/gpt-6-luna-fast"] || [1, 2, 1];
    cost = (log.liveSeconds || 0) * 0.05 / 60 + ((log.tapTokens.in - log.tapTokens.cached) * p[0] + log.tapTokens.cached * p[2] + log.tapTokens.out * p[1]) / 1e6; }
  console.log(JSON.stringify({
    kind: "task", model: KIND === "gemini" ? MODEL : GPT_MODEL + " + " + (TAP_MODEL || "openai/gpt-6-luna-fast"), task: clip.id, fault: clip.fault || null,
    ok, key_ms: clip.key_ms, end_ms: clip.end_ms,
    first_action_after_key_ms: log.firstAction === null ? null : log.firstAction - clip.key_ms,
    done_after_end_ms: log.doneAt === null ? null : log.doneAt - clip.end_ms,
    turns: log.calls.length, wrong: log.wrong, confirms: log.confirms, message: log.message.slice(0, 160), why: log.why, error: log.error,
    cost_usd: cost === null ? null : Number(cost.toFixed(4)), live_seconds: log.liveSeconds, usage: log.usage, tap_tokens: log.tapTokens,
    turn_ms: log.turnMs, step_model: log.stepModel, heard: log.heard.slice(0, 200), calls: log.calls.map((c) => [c.at, c.name, JSON.stringify(c.args || {}).slice(0, 80)]),
    final_screen: log.finalScreen.slice(0, 300), events: log.events.slice(0, 4),
  }));
}
