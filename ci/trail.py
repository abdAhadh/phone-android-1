# How far the bubble's words trail the spoken words, word by word, through the whole sentence.
# Usage: trail.py <dir with mid-words.json and mid-logcat.txt>. One line per word, then "worst trail ms: N".
import json, re, sys
d = sys.argv[1]
words = json.load(open(d + '/mid-words.json'))['words']
log = open(d + '/mid-logcat.txt', errors='ignore').read().splitlines()
norm = lambda s: [w for w in re.sub(r'[^a-z0-9 ]', ' ', s.lower().replace('7:00', 'seven').replace(' 7 ', ' seven ')).split()]
said = [norm(w['word'])[0] for w in words]
t0 = None; shown = []; came = []
for l in log:
    m = re.match(r'\s*(\d+\.\d+)', l)
    if not m: continue
    t = float(m.group(1))
    if 'TEST timing listening starts' in l and t0 is None: t0 = t
    m2 = re.search(r'TEST (?:talk frame \d+ lines, \d+ of \d+ wide|bubble shows the final words): (.*)', l)
    if m2 and t0 is not None: shown.append((int((t - t0) * 1000), norm(m2.group(1))))
    m3 = re.search(r'TEST words arrive: (.*)', l)
    if m3 and t0 is not None: came.append((int((t - t0) * 1000), norm(m3.group(1))))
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
def covered_all(ws):
    # Gemini's text is the whole sentence so far, from its first word.
    n = 0
    for j, w in enumerate(ws):
        if j < len(said) and said[j] == w: n = j + 1
        else: break
    return max(n, covered(ws))
worst = 0; missing = 0; worst_g = 0; worst_b = 0
for i, w in enumerate(words):
    t = next((ts for ts, ws in shown if covered(ws) >= i + 1), None)
    g = next((ts for ts, ws in came if covered_all(ws) >= i + 1), None)
    lag = None if t is None else t - w['end_ms']
    if lag is None: missing += 1
    else: worst = max(worst, lag)
    gl = None if g is None else g - w['end_ms']
    bl = None if (g is None or t is None) else t - g
    if gl is not None: worst_g = max(worst_g, gl)
    if bl is not None: worst_b = max(worst_b, bl)
    print("%-10s said by %5d ms, from Gemini at %s ms (+%s), in the bubble at %s ms (+%s after Gemini), trails %s" % (w['word'], w['end_ms'], g, gl, t, bl, lag))
print("words never shown: %d" % missing)
if came: print("worst Gemini delay ms: %d" % worst_g); print("worst bubble delay after Gemini ms: %d" % worst_b)
print("worst trail ms: %d" % (worst if not missing else 99999))
