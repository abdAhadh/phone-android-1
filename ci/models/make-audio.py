# Makes the spoken requests for the voice model test: each request is said in two parts (up to and including the
# word that says what to do, then the rest), so we know exactly when that word ends in the audio.
# Writes audio/<id>.pcm16k, audio/<id>.pcm24k and audio/manifest.json. English requests also get a noisy copy.
# Voices: Piper (natural speech) if it installed, else espeak-ng.
import json, os, subprocess, sys, wave, random
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, os.environ.get("AUDIO_DIR", "audio"))
VOICES = os.path.join(HERE, "voices")
os.makedirs(OUT, exist_ok=True)
reqs = json.load(open(os.path.join(HERE, os.environ.get("REQS", "requests.json")), encoding="utf-8"))
PIPER = {"en": "en_US-lessac-medium", "hi": "hi_IN-pratham-medium"}
used = {}

def read_wav(path):
    with wave.open(path) as w:
        sr, ch, n = w.getframerate(), w.getnchannels(), w.getnframes()
        a = np.frombuffer(w.readframes(n), dtype=np.int16).astype(np.float32)
    if ch > 1: a = a.reshape(-1, ch).mean(axis=1)
    return a, sr

def resample(a, sr, to):
    if sr == to: return a
    n = int(round(len(a) * to / sr))
    return np.interp(np.linspace(0, len(a) - 1, n), np.arange(len(a)), a).astype(np.float32)

def piper(text, lang, path):
    model = os.path.join(VOICES, PIPER[lang] + ".onnx")
    if not os.path.exists(model): return False
    for cmd in ([sys.executable, "-m", "piper", "-m", model, "-f", path, "--", text],
                ["piper", "-m", model, "--output_file", path]):
        try:
            r = subprocess.run(cmd, input=text if cmd[0] == "piper" else None, text=True, capture_output=True, timeout=120)
            if r.returncode == 0 and os.path.exists(path) and os.path.getsize(path) > 1000: return True
        except Exception:
            pass
    return False

def synth(text, lang, path):
    if not text.strip(): return np.zeros(0, np.float32)
    if piper(text, lang, path):
        used[lang] = "piper " + PIPER[lang]
    else:
        subprocess.run(["espeak-ng", "-v", "en-us" if lang == "en" else "hi", "-s", "160", "-w", path, text], check=True)
        used[lang] = "espeak-ng"
    a, sr = read_wav(path)
    # trim leading and trailing silence so the split point is the end of the words
    thr = 0.02 * (np.abs(a).max() or 1)
    idx = np.where(np.abs(a) > thr)[0]
    a = a[idx[0]:idx[-1] + 1] if len(idx) else a
    return resample(a, sr, 16000)

babble_src = []
def noisy(a):
    if not babble_src:
        for i, t in enumerate(["the meeting moved to four o'clock on thursday", "can you pass the menu please",
                               "we were talking about the new office near the station", "two coffees and one tea"]):
            babble_src.append(synth(t, "en", os.path.join(OUT, "_b%d.wav" % i)))
    rng = random.Random(len(a))
    noise = np.zeros(len(a) + 16000, np.float32)
    for b in babble_src:
        off = rng.randint(0, 8000)
        rep = np.tile(b, int(len(noise) / max(1, len(b))) + 2)[off:off + len(noise)]
        noise += rep * 0.18
    noise += np.random.default_rng(1).normal(0, 0.02 * np.abs(a).max(), len(noise)).astype(np.float32)
    return a + noise[:len(a)]

def save(a, path, sr):
    a = resample(a, 16000, sr)
    peak = np.abs(a).max() or 1
    (a / peak * 0.8 * 32767).astype(np.int16).tofile(path)

manifest = []
lead = np.zeros(8000, np.float32)   # 0.5 s before speech, like a tap then talking
gap = np.zeros(1600, np.float32)    # 0.1 s between the two parts
for r in reqs:
    pre = synth(r["pre"], r["lang"], os.path.join(OUT, "_pre.wav"))
    post = synth(r["post"], r["lang"], os.path.join(OUT, "_post.wav"))
    tail = np.zeros(16000, np.float32)  # 1 s of quiet after the sentence
    a = np.concatenate([lead, pre] + ([gap, post] if len(post) else []) + [tail])
    key_ms = int((len(lead) + len(pre)) * 1000 / 16000)
    end_ms = int((len(a) - len(tail)) * 1000 / 16000)
    variants = [("", a)] + ([("-noisy", noisy(a))] if r["lang"] == "en" and os.environ.get("NOISY", "1") == "1" else [])
    for suffix, audio in variants:
        cid = r["id"] + suffix
        save(audio, os.path.join(OUT, cid + ".pcm16k"), 16000)
        save(audio, os.path.join(OUT, cid + ".pcm24k"), 24000)
        manifest.append({"id": cid, "lang": r["lang"], "noisy": bool(suffix), "text": (r["pre"] + " " + r["post"]).strip(),
                         "key_ms": key_ms, "end_ms": end_ms, "total_ms": int(len(audio) * 1000 / 16000), "want": r.get("want"), "check": r.get("check"), "fault": r.get("fault")})
json.dump({"voices": used, "clips": manifest}, open(os.path.join(OUT, "manifest.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print("clips", len(manifest), "voices", used)
