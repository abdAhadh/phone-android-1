# Whole-task voice test summary: per model, tasks right, faults right, times, turns, wrong actions, cost.
import json, sys, statistics as st
rows = [json.loads(l) for l in open(sys.argv[1], encoding="utf-8") if l.strip().startswith("{")]
def med(v):
    v = [x for x in v if x is not None]
    return "%.1f s" % (st.median(v) / 1000) if v else "-"
by = {}
for r in rows: by.setdefault(r["model"], []).append(r)
print("model | 12 tasks right | 4 faults right | key word to first action | end of sentence to done | turns | wrong | cost")
for m, g in by.items():
    t = [r for r in g if not r.get("fault")]; f = [r for r in g if r.get("fault")]
    cost = sum(r.get("cost_usd") or 0 for r in g)
    print(f"{m} | {sum(r['ok'] for r in t)}/{len(t)} | {sum(r['ok'] for r in f)}/{len(f)} | {med([r.get('first_action_after_key_ms') for r in g])} | "
          f"{med([r.get('done_after_end_ms') for r in g if r['ok']])} | {sum(r.get('turns') or 0 for r in g)} | {sum(r.get('wrong') or 0 for r in g)} | ${cost:.3f}")
    for r in g: print("   ", r["task"], "OK" if r["ok"] else "FAIL", r.get("why"), (r.get("message") or r.get("error") or "")[:90])
