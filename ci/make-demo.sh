#!/bin/bash
# Joins the recorded parts into one captioned video (the emulator records no sound, so captions say what was spoken).
set -u
cd ci-out/video || exit 0
command -v ffmpeg >/dev/null || sudo apt-get install -y -qq ffmpeg >/dev/null
F=/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf
rm -f list.txt
for f in $(ls *.mp4 2>/dev/null | grep -v '^seg-' | sort); do
  key="${f%.mp4}"
  cap=$(grep "^$key|" ../../ci/demo-captions.txt | cut -d'|' -f2-)
  [ -z "$cap" ] && continue
  # A part longer than a minute plays at double speed, and its caption says so.
  dur=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$f" | cut -d. -f1)
  speed=""; [ "${dur:-0}" -gt 60 ] && { speed="setpts=0.5*PTS,"; cap="$cap (shown at 2x speed)"; }
  # One drawtext per line (a text file with line breaks showed a box at each break).
  nl=$(python3 -c "import sys,textwrap; print(len(textwrap.wrap(sys.argv[1], 42)))" "$cap")
  vf="${speed}scale=540:-2,fps=30,drawbox=x=0:y=0:w=iw:h=$((28 + nl * 29)):color=black@0.75:t=fill"
  i=0
  while IFS= read -r line; do
    # One text file per line, with no line break in it (a break shows as a box).
    printf '%s' "$line" > "cap-$key-$i.txt"
    vf="$vf,drawtext=fontfile=$F:textfile=cap-$key-$i.txt:fontcolor=white:fontsize=21:x=20:y=$((16 + i * 29))"
    i=$((i+1))
  done < <(python3 -c "import sys,textwrap; print('\n'.join(textwrap.wrap(sys.argv[1], 42)))" "$cap")
  ffmpeg -loglevel error -y -i "$f" -vf "$vf" \
    -c:v libx264 -preset veryfast -crf 30 -pix_fmt yuv420p -an "seg-$key.mp4" && echo "file 'seg-$key.mp4'" >> list.txt
done
[ -f list.txt ] && ffmpeg -loglevel error -y -f concat -safe 0 -i list.txt -c copy ../pilot-demo.mp4
ls -la ../pilot-demo.mp4 2>/dev/null
