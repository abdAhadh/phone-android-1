"""Makes the test clips as 16 kHz mono PCM, and clips.json saying what each one says:
- every English phrase in four neural voices (Indian, US and British English),
- the same phrases in the two Indian voices with cafe noise mixed in at 8 dB (pink noise plus a second voice),
- Hindi-English mixed requests in two Hindi voices."""
import asyncio, json, os, subprocess, sys
import edge_tts
here = os.path.dirname(os.path.abspath(__file__))
VOICES = ["en-IN-NeerjaNeural", "en-IN-PrabhatNeural", "en-US-AriaNeural", "en-GB-RyanNeural"]
NOISY = ["en-IN-NeerjaNeural", "en-IN-PrabhatNeural"]
HINGLISH = ["hi-IN-SwaraNeural", "hi-IN-MadhurNeural"]
out = sys.argv[1]; os.makedirs(out, exist_ok=True)
read = lambda f: [l.strip() for l in open(os.path.join(here, f), encoding="utf-8") if l.strip()]
english, hinglish = read("phrases.txt"), read("phrases-hinglish.txt")
clips = []
def pcm(mp3, dst):
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", mp3, "-ar", "16000", "-ac", "1", "-f", "s16le", dst], check=True)
async def say(text, voice, dst):
    mp3 = dst + ".mp3"; await edge_tts.Communicate(text, voice).save(mp3); pcm(mp3, dst); os.remove(mp3)
async def main():
    for v in VOICES:
        for i, p in enumerate(english):
            f = f"{out}/{v}_{i}.pcm"; await say(p, v, f); clips.append({"file": f, "ref": p, "group": v})
    # babble for the noise: another voice reading unrelated words
    await say("so the meeting moved to thursday and nobody told the team about the new room on the fourth floor", "en-US-GuyNeural", f"{out}/babble.pcm")
    for v in NOISY:
        for i, p in enumerate(english):
            f = f"{out}/noisy-{v}_{i}.pcm"
            subprocess.run(["python3", os.path.join(here, "..", "noisy.py"), f"{out}/{v}_{i}.pcm", f"{out}/babble.pcm", f, "8"], check=True, capture_output=True)
            clips.append({"file": f, "ref": p, "group": "noisy " + v})
    for v in HINGLISH:
        for i, p in enumerate(hinglish):
            f = f"{out}/{v}_h{i}.pcm"; await say(p, v, f); clips.append({"file": f, "ref": p, "group": "hinglish " + v})
asyncio.run(main())
json.dump(clips, open(f"{out}/clips.json", "w"), ensure_ascii=False, indent=1)
print("made", len(clips), "clips")
