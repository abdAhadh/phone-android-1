"""Converts a WAV file (any rate, mono or stereo, 16-bit) to raw 16 kHz mono 16-bit PCM. Usage: wav16k.py in.wav out.pcm"""
import array, sys, wave
w = wave.open(sys.argv[1], "rb")
ch, rate, n = w.getnchannels(), w.getframerate(), w.getnframes()
a = array.array("h", w.readframes(n))
if ch > 1:
    a = array.array("h", [sum(a[i:i + ch]) // ch for i in range(0, len(a), ch)])
out = array.array("h")
step = rate / 16000.0
pos = 0.0
while pos < len(a) - 1:
    i = int(pos); f = pos - i
    out.append(int(a[i] * (1 - f) + a[i + 1] * f))
    pos += step
out.extend([0] * 4800)   # 0.3 s of silence at the end
open(sys.argv[2], "wb").write(out.tobytes())
print("pcm seconds:", round(len(out) / 16000, 2))
