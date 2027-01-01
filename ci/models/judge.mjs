// Shared helpers for the model tests: register a test phone once, and judge a tool call against what was asked.
export const BASE = process.env.SERVER || "https://phoneagent-ruby.vercel.app";

export async function register() {
  const id = ("ci_mt" + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2)).slice(0, 30);
  const r = await fetch(BASE + "/api/v1/register", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ install_id: id }) });
  const j = await r.json();
  if (!j.token) throw new Error("register failed " + r.status + " " + JSON.stringify(j));
  return { authorization: "Bearer " + j.token, "content-type": "application/json" };
}

const norm = (s) => String(s || "").toLowerCase();
// Returns "right", "wrong" or "early" (an open_app Clock before an alarm or timer is fine, not wrong).
export function judge(call, want) {
  if (!call) return "none";
  const a = call.args || {};
  if (call.name === want.tool) {
    if (want.app) return norm(a.app_name).includes(want.app) ? "right" : "wrong";
    if (want.page) return norm(a.page).includes(want.page) ? "right" : "wrong";
    if (want.has) return want.has.some((h) => norm(decodeURIComponent(String(a.url || ""))).includes(norm(h))) ? "right" : "wrong";
    if (want.hour !== undefined) return Number(a.hour) === want.hour && Number(a.minute || 0) === want.minute ? "right" : "wrong";
    if (want.seconds !== undefined) return Number(a.seconds) === want.seconds ? "right" : "wrong";
    if (want.action) return norm(a.action).includes(want.action) ? "right" : "wrong";
    return "right";
  }
  // Opening the Clock for an alarm or timer is a harmless first step, not a wrong action.
  if ((want.tool === "set_alarm" || want.tool === "set_timer") && call.name === "open_app" && norm(a.app_name).includes("clock")) return "step";
  return "wrong";
}

export const APPS = ["Clock", "Chrome", "Messages", "Settings", "YouTube", "Maps", "Spotify", "WhatsApp", "Phone", "Camera", "Gmail"];
