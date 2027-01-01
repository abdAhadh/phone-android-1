// What the server says to a WebSocket upgrade at /api/v1/voice/live (status and body), and the health page.
import https from "node:https";
import crypto from "node:crypto";
import { BASE, register } from "./judge.mjs";
const H = await register();
const h = await fetch(BASE + "/api/v1/health"); console.log("health", h.status, (await h.text()).slice(0, 300));
// Today's app still needs these two voice routes after they moved into one function: status codes only, no body.
for (const r of ["token", "realtime"]) { const x = await fetch(BASE + "/api/v1/voice/" + r, { method: "POST", headers: H, body: "{}" }); console.log("voice " + r + " status", x.status); }
const g = await fetch(BASE + "/api/v1/voice/live", { headers: { authorization: H.authorization } }); console.log("plain GET", g.status, (await g.text()).slice(0, 300));
await new Promise((res) => {
  const req = https.request(BASE + "/api/v1/voice/live", { headers: { authorization: H.authorization, connection: "Upgrade", upgrade: "websocket",
    "sec-websocket-version": "13", "sec-websocket-key": crypto.randomBytes(16).toString("base64") } });
  req.on("upgrade", (r) => { console.log("upgrade", r.statusCode, JSON.stringify(r.headers).slice(0, 300)); res(); });
  req.on("response", (r) => { let b = ""; r.on("data", (d) => b += d); r.on("end", () => { console.log("response", r.statusCode, JSON.stringify(r.headers).slice(0, 400), b.slice(0, 400)); res(); }); });
  req.on("error", (e) => { console.log("error", e.message); res(); });
  req.end();
});
process.exit(0);
