# Tap AI test summary: per model, tasks passed, AI turns, time per AI turn (phone side), task time.
import os, re, sys, statistics as st
root = sys.argv[1]
for d in sorted(x for x in os.listdir(root) if x.startswith("m") and os.path.isdir(os.path.join(root, x))):
    p = os.path.join(root, d)
    name = open(os.path.join(p, "model-name.txt")).read().strip() if os.path.exists(os.path.join(p, "model-name.txt")) else d
    checks = [l.rstrip("\n").split("\t") for l in open(os.path.join(p, "checks.tsv"))] if os.path.exists(os.path.join(p, "checks.tsv")) else []
    checks = [c for c in checks if len(c) > 1 and c[0].isdigit()]
    summ = [l.rstrip("\n").split("\t") for l in open(os.path.join(p, "summary.tsv"))] if os.path.exists(os.path.join(p, "summary.tsv")) else []
    turns, secs = [], []
    for s in summ:
        if len(s) > 2 and s[1].isdigit(): turns.append(int(s[1]))
        if len(s) > 2 and s[2].isdigit(): secs.append(int(s[2]))
    ms = []
    for n in os.listdir(p):
        f = os.path.join(p, n, "app-log.txt")
        if os.path.exists(f):
            ms += [int(x) for x in re.findall(r"Timing: request of \d+ KB took (\d+) ms", open(f, errors="ignore").read())]
    ms.sort()
    q = lambda v, f: v[min(len(v) - 1, int(len(v) * f))] if v else 0
    print(f"{name}: passed {sum(1 for c in checks if c[1] == 'PASS')}/{len(checks)}, AI turns {sum(turns)}, "
          f"turn median {st.median(ms) if ms else 0:.0f} ms (p90 {q(ms, .9)} ms, n={len(ms)}), task time total {sum(secs)} s")
    for c in checks: print("   ", c[0], c[1], c[2][:70] if len(c) > 2 else "")
