"""Mixes background noise into 16 kHz mono PCM: pink noise plus a quieter second voice (a cafe-like room).
Usage: noisy.py speech.pcm babble.pcm out.pcm snr_db"""
import array, math, random, sys
sp = array.array("h", open(sys.argv[1], "rb").read())
bb = array.array("h", open(sys.argv[2], "rb").read()) if sys.argv[2] != "-" else array.array("h")
snr = float(sys.argv[4])
random.seed(7)
rms = lambda a: math.sqrt(sum(x * x for x in a) / max(1, len(a)))
s_rms = rms([x for x in sp if abs(x) > 300]) or 1000.0
# pink-ish noise (filtered white noise)
b0 = b1 = b2 = 0.0
noise = []
for _ in range(len(sp)):
    w = random.uniform(-1, 1)
    b0 = 0.99765 * b0 + w * 0.0990460; b1 = 0.96300 * b1 + w * 0.2965164; b2 = 0.57000 * b2 + w * 1.0526913
    noise.append(b0 + b1 + b2 + w * 0.1848)
for i in range(len(noise)):
    if bb: noise[i] += bb[i % len(bb)] / 4000.0
n_rms = rms(noise) or 1.0
k = s_rms / (n_rms * 10 ** (snr / 20.0))
out = array.array("h", [max(-32768, min(32767, int(sp[i] + noise[i] * k))) for i in range(len(sp))])
open(sys.argv[3], "wb").write(out.tobytes())
print("mixed at", snr, "dB SNR,", round(len(out) / 16000, 2), "s")
