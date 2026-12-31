# How far the bubble's words trail the spoken words, word by word, through the whole sentence.
# Usage: trail.py <dir with mid-words.json and mid-logcat.txt>. One line per word, then "worst trail ms: N".
import json, re, sys
d = sys.argv[1]
words = json.load(open(d + '/mid-words.json'))['words']
log = open(d + '/mid-logcat.txt', errors='ignore').read().splitlines()
norm = lambda s: [w for w in re.sub(r'[^a-z0-9 ]', ' ', s.lower().replace('7:00', 'seven').replace(' 7 ', ' seven ')).split()]
said = [norm(w['word'])[0] for w in words]
t0 = None; shown = []
for l in log:
    m = re.match(r'\s*(\d+\.\d+)', l)
    if not m: continue
    t = float(m.group(1))
    if 'TEST timing listening starts' in l and t0 is None: t0 = t
    m2 = re.search(r'TEST (?:talk frame \d+ lines, \d+ of \d+ wide|bubble shows the final words): (.*)', l)
    if m2 and t0 is not None: shown.append((int((t - t0) * 1000), norm(m2.group(1))))
def covered(ws):
    # How many of the spoken words the bubble shows: where its last words sit in the sentence (it scrolls).
    if not ws or ws[0] in ('listening', 'hey') and ws[:4] == ['hey', 'how', 'can', 'i']: return 0
    best = 0
    for k in (3, 2, 1):
        tail = ws[-k:]
        if len(ws) < k: continue
        for j in range(len(said), k - 1, -1):
            if said[j - k:j] == tail: best = max(best, j); break
        if best: break
    return best
worst = 0; missing = 0
for i, w in enumerate(words):
    t = next((ts for ts, ws in shown if covered(ws) >= i + 1), None)
    lag = None if t is None else t - w['end_ms']
    if lag is None: missing += 1
    else: worst = max(worst, lag)
    print("%-10s said by %5d ms, in the bubble at %s ms, trails %s" % (w['word'], w['end_ms'], t, lag))
print("words never shown: %d" % missing)
print("worst trail ms: %d" % (worst if not missing else 99999))
