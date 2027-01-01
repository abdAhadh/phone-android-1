"""Speaks a sentence word by word with espeak-ng into 16 kHz PCM, so each word's time is known exactly.

Usage: speech-timeline.py "<sentence>" <lead ms> <out.pcm> <out.json> [pause after word N] [pause ms]
The file starts at the tap: <lead ms> of silence, then the words (70 ms apart), with an optional longer pause.
out.json lists each word with its start and end in ms after the tap, and the end of the sentence.
"""
import array, json, subprocess, sys, tempfile, wave, os

def pcm16k(path):
    w = wave.open(path, "rb")
    ch, rate, n = w.getnchannels(), w.getframerate(), w.getnframes()
    a = array.array("h", w.readframes(n))
    if ch > 1:
        a = array.array("h", [sum(a[i:i + ch]) // ch for i in range(0, len(a), ch)])
    out = array.array("h"); step = rate / 16000.0; pos = 0.0
    while pos < len(a) - 1:
        i = int(pos); f = pos - i
        out.append(int(a[i] * (1 - f) + a[i + 1] * f)); pos += step
    # trim the silence espeak leaves around a word
    lo, hi = 0, len(out)
    while lo < hi and abs(out[lo]) < 300: lo += 1
    while hi > lo and abs(out[hi - 1]) < 300: hi -= 1
    return out[lo:hi]

sentence, lead, out_pcm, out_json = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
pause_after = int(sys.argv[5]) if len(sys.argv) > 5 else -1
pause_ms = int(sys.argv[6]) if len(sys.argv) > 6 else 0
pcm = array.array("h", [0] * (16 * lead))
words = []
tmp = tempfile.mkdtemp()
for k, word in enumerate(sentence.split()):
    wav = os.path.join(tmp, "w%d.wav" % k)
    subprocess.run(["espeak-ng", "-v", "en-us", "-s", "165", "-w", wav, word], check=True)
    seg = pcm16k(wav)
    start = len(pcm) // 16
    pcm.extend(seg)
    words.append({"word": word, "start_ms": start, "end_ms": len(pcm) // 16})
    gap = pause_ms if k == pause_after else 70
    pcm.extend([0] * (16 * gap))
pcm.extend([0] * 4800)
open(out_pcm, "wb").write(pcm.tobytes())
json.dump({"sentence": sentence, "lead_ms": lead, "words": words, "end_ms": words[-1]["end_ms"]}, open(out_json, "w"))
print("words:", len(words), "sentence ends at", words[-1]["end_ms"], "ms after the tap")
