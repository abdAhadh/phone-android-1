# Sums up the model test results (one JSON line per request): per model and condition, right, wrong, times.
import json, sys, statistics as st
rows = [json.loads(l) for l in open(sys.argv[1], encoding="utf-8") if l.strip().startswith("{")]
def med(v): v = [x for x in v if x is not None]; return ("%.2f s" % (st.median(v) / 1000)) if v else "-"
groups = {}
for r in rows:
    cond = "hinglish" if r.get("lang") == "hi" else ("noisy" if r.get("noisy") else "quiet")
    groups.setdefault((r["model"], cond), []).append(r)
    groups.setdefault((r["model"], "all"), []).append(r)
print("model | condition | right | wrong actions | errors | key word to right action (median) | right before sentence ends")
for (m, c), g in sorted(groups.items()):
    print(f"{m} | {c} | {sum(r['right'] for r in g)}/{len(g)} | {sum(r.get('wrong') or 0 for r in g)} | {sum(1 for r in g if r.get('error'))} | "
          f"{med([r.get('right_after_key_ms') for r in g])} | {sum(1 for r in g if r.get('right_before_end'))}/{len(g)}")
