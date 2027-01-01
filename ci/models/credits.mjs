// Prints the AI Gateway balance through Pilot's server (test phone token).
import { BASE, register } from "./judge.mjs";
const H = await register();
const r = await fetch(BASE + "/api/v1/gateway/credits", { headers: H });
console.log(r.status, await r.text());
