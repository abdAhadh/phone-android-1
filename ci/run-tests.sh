#!/bin/bash
# Installs Phone Agent on the emulator, turns on its accessibility service and runs each task in ci/tasks.txt.
# Output for each task goes to ci-out/<n>/: logcat lines, the app's log, and screenshots every few seconds.
set -u
OUT="${OUT:-$PWD/ci-out}"; mkdir -p "$OUT"
A="adb"
adb() { timeout 120 adb "$@" </dev/null; }   # no adb call may hang the run
$A wait-for-device
# A live copy of the phone's log, kept on the runner, so a phone that stops answering still leaves its last lines.
command adb logcat -v time </dev/null > "$OUT/live-logcat.txt" 2>&1 &
LOGPID=$!
# If the emulator goes away, stop the run at once (instead of every step waiting out its time) so results are saved.
MAINPID=$$
( while sleep 20; do timeout 20 adb shell true </dev/null >/dev/null 2>&1 || { sleep 10; timeout 20 adb shell true </dev/null >/dev/null 2>&1 || {
    echo "EMULATOR NOT ANSWERING at $(date -u +%T)" | tee "$OUT/emulator-gone.txt"; tail -400 "$OUT/live-logcat.txt" > "$OUT/last-logcat.txt" 2>/dev/null
    kill -TERM $MAINPID; pkill -9 -f qemu-system 2>/dev/null; exit; }; }; done ) </dev/null >/dev/null 2>&1 &
WATCHPID=$!
# Nothing started here may outlive the run: a process left holding the output keeps the CI step open until its time runs out.
trap 'kill $LOGPID $WATCHPID 2>/dev/null; pkill -f "screenrecord" 2>/dev/null; pkill -f "http.server 8765" 2>/dev/null' EXIT
$A shell getprop ro.build.version.release > "$OUT/android-version.txt"
$A shell pm list packages > "$OUT/packages.txt"
$A shell wm size > "$OUT/screen.txt"
# Run as a phone in India, like the beta phones, so dates, °C and ₹ are checked the way real users see them.
$A shell service call alarm 3 s16 Asia/Kolkata >/dev/null 2>&1 || true
$A shell setprop persist.sys.timezone Asia/Kolkata >/dev/null 2>&1 || true
echo "timezone: $($A shell getprop persist.sys.timezone)" >> "$OUT/screen.txt"
# Update check: the published version goes on first, and this build must install over it (same signing key).
if [ -f ci/previous.apk ]; then
  $A install -g ci/previous.apk > "$OUT/install-previous.txt" 2>&1
  echo "previous: $(cat "$OUT/install-previous.txt" | tail -1)" | tee "$OUT/upgrade.txt"
fi
# The emulator starts with animations off; pilot's welcome and face are animations, so they go back on (window and
# screen changes stay off, to keep the run quick). ANIM=0 keeps them off, to check the "remove animations" stills.
$A shell settings put global animator_duration_scale "${ANIM:-1}"
$A install -r -g "${APK:-ci/PhoneAgent.apk}" 2>&1 | tee "$OUT/install.txt"
[ -f ci/previous.apk ] && { grep -q Success "$OUT/install.txt" && echo "update over the published version: PASS" || echo "update over the published version: FAIL"; } | tee -a "$OUT/upgrade.txt"
$A shell appops set app.phoneagent SYSTEM_ALERT_WINDOW allow || true
# A pretend shop on the runner for the "stop before payment" test, reachable from the phone as localhost:8765.
( cd ci/shop 2>/dev/null && exec python3 -m http.server 8765 </dev/null >/dev/null 2>&1 ) & $A reverse tcp:8765 tcp:8765 >/dev/null 2>&1 || true

# ---- Setup tour: walk the new setup screens like a person would, with a screenshot of each.
T="$OUT/tour"; mkdir -p "$T"
shot() {
  # The emulator's System UI sometimes stalls under load and shows "isn't responding"; that dialog isn't the app's.
  if $A shell dumpsys window | grep -q "Application Not Responding"; then tap_text "Wait"; sleep 1; fi
  $A exec-out screencap -p > "$T/$1.png" 2>/dev/null
  echo "$1 $($A shell dumpsys window | grep -m1 mCurrentFocus)" >> "$T/resumed.txt"
  echo "tour: $1"
}
tap_text() {   # taps the first on-screen element whose text or description contains $1
  # The emulator's System UI sometimes stalls under load and covers the screen with "isn't responding": choose Wait.
  if [ "$1" != "Wait" ] && $A shell dumpsys window | grep -q "Application Not Responding"; then tap_text "Wait"; sleep 1; fi
  dumpmsg=$($A shell uiautomator dump /sdcard/ui.xml 2>&1 | tail -1)
  $A exec-out cat /sdcard/ui.xml > /tmp/ui.xml 2>/dev/null
  xy=$(python3 - "$1" <<'PY'
import re, sys
want = sys.argv[1].lower()
xml = open("/tmp/ui.xml", encoding="utf-8", errors="ignore").read()
nodes = []
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = ((re.search(r' text="([^"]*)"', n) or [None, ""])[1] + " " + (re.search(r'content-desc="([^"]*)"', n) or [None, ""])[1]).strip().lower()
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if b: nodes.append((t, b))
# A button whose own text is exactly the label beats a sentence that mentions it.
hit = next((b for t, b in nodes if t == want), None) or next((b for t, b in nodes if want in t), None)
if hit:
    x1, y1, x2, y2 = map(int, hit.groups()); print((x1 + x2) // 2, (y1 + y2) // 2)
PY
)
  if [ -n "$xy" ]; then echo "tap '$1' at $xy"; $A shell input tap $xy; else echo "tap '$1': not found ($dumpmsg)"; fi
}
# Where the dot is now (the app logs its centre on request), as "x,y".
dot_at() {
  $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd where >/dev/null; sleep 0.4
  $A logcat -d -s PhoneAgent:I | grep "TEST dot at" | tail -1 | sed 's/.* at //'
}
# Taps the dot like a finger; if the emulator's injected tap doesn't reach the overlay, the test command does the same.
tap_dot() {
  local at cx cy W H
  at=$(dot_at)
  read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /'); cx=${at%,*}; cy=${at#*,}; [ -z "$at" ] && { cx=$((W-40)); cy=$((H*62/100)); }
  local before; before=$($A logcat -d -s PhoneAgent:I | grep -c "dot touched")
  $A shell input tap $cx $cy; sleep 0.8
  if [ "$($A logcat -d -s PhoneAgent:I | grep -c "dot touched")" -le "$before" ]; then
    echo "tap_dot: injected tap missed the dot, using the test command"
    $A shell log -t PhoneAgent -p i "TEST injected tap missed the dot"
    $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd tapdot >/dev/null; sleep 0.5
  else echo "tap_dot: tapped the dot at $cx,$cy"; fi
}
# RECORD=1: a screen video of each part (no sound on the emulator), for the demo.
V="$OUT/video"; [ -n "${RECORD:-}" ] && mkdir -p "$V"
rec_start() { [ -n "${RECORD:-}" ] || return 0; command adb shell screenrecord --bit-rate 3000000 --size 540x1200 --time-limit 175 "/sdcard/rec-$1.mp4" >/dev/null 2>&1 & RECPID=$!; RECNAME=$1; sleep 1; }
rec_stop() { [ -n "${RECORD:-}" ] || return 0; sleep 1; $A shell pkill -INT screenrecord >/dev/null 2>&1; wait $RECPID 2>/dev/null; sleep 2; $A pull "/sdcard/rec-$RECNAME.mp4" "$V/$RECNAME.mp4" >/dev/null 2>&1; $A shell rm -f "/sdcard/rec-$RECNAME.mp4"; }
if [ -n "${SKIP_TOUR:-}" ]; then
  $A shell settings put secure enabled_accessibility_services app.phoneagent/app.phoneagent.AgentService
  $A shell settings put secure accessibility_enabled 1
  $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 6
  # No tasks without an account: these runs skip welcome, so the test account signs in by command.
  $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd signin >/dev/null; sleep 5
  $A shell input keyevent KEYCODE_HOME; sleep 2
else
$A shell pm revoke app.phoneagent android.permission.RECORD_AUDIO || true
rec_start 00-setup
# v0.9 welcome: the intro plays once (13 s), then the lens loop; frames along the way, buttons from 12.9 s.
$A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 1; shot 01a-welcome-pop
sleep 3; shot 01b-welcome-cab; sleep 2.5; shot 01c-welcome-chat; sleep 2.5; shot 01d-welcome-music; sleep 3; shot 01e-welcome-any-app
sleep 5; shot 01-welcome; sleep 4; shot 01f-welcome-loop
# What the welcome costs: Android's frame timing for pilot since it opened, and what's using the CPU now.
$A shell dumpsys gfxinfo app.phoneagent > "$T/welcome-gfxinfo.txt" 2>&1; $A shell top -b -n 1 -m 12 > "$T/welcome-top.txt" 2>&1
# The settled welcome on a shorter screen (1080 x 1920), then back to the normal size.
$A shell wm size 1080x1920; sleep 18; shot 01s-welcome-short-screen; $A shell wm size reset; sleep 18
# Google sign-in can't finish here (no google account, and the CI key isn't registered), but it must not crash and
# must point to email: tap it, look, close google's sheet if one shows.
tap_text "continue with google"; sleep 6; shot 01g-google-tapped
$A logcat -d -s PhoneAgent:I | grep -E "Sign in failed|TEST signed in" | tail -2
$A shell input keyevent KEYCODE_BACK; sleep 2
# Back on pilot's welcome either way: if google showed nothing, BACK left the app, so open it again.
$A shell dumpsys window | grep -m1 mCurrentFocus | grep -q "app.phoneagent" || { $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 3; }
# If the welcome started over (google's sheet closing can recreate it), wait for its buttons to come in again.
[ "${ANIM:-1}" != 0 ] && sleep 15
sleep 2; shot 01h-after-google
tap_text "continue with email"; sleep 7; shot 02a-restricted-settings
# Step 1 on Android 13 and up: restricted settings (an adb install isn't restricted, so "already allowed" goes on).
tap_text "already allowed"; sleep 3; shot 02-screen-access
tap_text "Open settings"; sleep 9; shot 03-android-settings
$A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 2
$A shell settings put secure enabled_accessibility_services app.phoneagent/app.phoneagent.AgentService
$A shell settings put secure accessibility_enabled 1
sleep 1; shot 04-access-on
# v0.10.4: the shortcut step comes next (one press brings pilot back after a payment app). Set as the person would on
# pilot's page; the step sees it and moves on to the microphone by itself.
sleep 3; shot 04b-shortcut-step
$A shell settings put secure accessibility_shortcut_target_service app.phoneagent/app.phoneagent.AgentService
$A shell settings put secure accessibility_shortcut_dialog_shown 1
sleep 3; shot 05-microphone
tap_text "Allow microphone"; sleep 3; shot 06-mic-dialog
tap_text "While using the app"; sleep 2
# If the system dialog didn't take the tap, grant it the way the dialog would, and come back to the app.
$A shell pm grant app.phoneagent android.permission.RECORD_AUDIO 2>/dev/null || true
$A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 4; shot 07-after-mic
$A logcat -d -s PhoneAgent:I | grep -E "Side button|TEST setup" | tail -6
# v0.8: the mic step goes home by itself once the mic is allowed (no "finish setup" page).
sleep 2; shot 08-home
# The dot says hi and asks about the side button (no answer here: the @sidebutton test answers it).
$A shell input keyevent KEYCODE_HOME; sleep 3; shot 08b-dot-says-hi; sleep 14; shot 08c-dot-question-stays
$A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 3
tap_text "Settings"; sleep 2; shot 09-settings
$A shell input keyevent KEYCODE_BACK; sleep 1
$A shell input keyevent KEYCODE_HOME; sleep 3; shot 10-dot-on-home-screen
sleep 4; rec_stop
$A logcat -d -s PhoneAgent:I > "$T/app-log.txt"
# If the tour couldn't sign in (the welcome check above then fails), the tasks still run: sign in by command.
grep -q "TEST signed in" "$T/app-log.txt" || { echo "tour: not signed in, signing in by command"; $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd signin >/dev/null; sleep 5; }
fi
sleep 2
# Model comparison runs: which gateway model the server should use, and save every AI step for replays.
if [ -n "${MODEL:-}" ] || [ -n "${DUMP:-}" ]; then
  [ -n "${MODEL:-}" ] && $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd servermodel --es value "$MODEL" >/dev/null
  $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dump --es state on >/dev/null
  echo "model: ${MODEL:-the default}" > "$OUT/model.txt"
fi
if [ -n "${MULTI:-}" ]; then $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd multi --es state "$MULTI" >/dev/null; echo "multi: $MULTI" >> "$OUT/model.txt"; fi
if [ -n "${VISION:-}" ]; then $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd vision --es value "$VISION" >/dev/null; echo "vision: $VISION" >> "$OUT/model.txt"; fi
$A shell settings get secure enabled_accessibility_services > "$OUT/a11y.txt"
$A shell dumpsys accessibility | grep -i phoneagent | head -5 >> "$OUT/a11y.txt"
# Optional per-run settings for the app (e.g. auto-answer the confirm prompt).
$A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd confirm --es answer "${CONFIRM:-deny}" >/dev/null
# Skip Chrome's first-run screens (a real phone shows them once; the app asks before accepting them).
$A shell 'echo "_ --disable-fre --no-default-browser-check --no-first-run" > /data/local/tmp/chrome-command-line'
$A shell am set-debug-app --persistent com.android.chrome >/dev/null 2>&1 || true

# Pass or fail for one task: every " && " part of its check must hold on its app log ("!x": x must not show).
check_task() {
  local log=$1 exp=$2 res=$3 c why=""
  [ "$res" = TIMEOUT ] && why="timeout; "
  while [ -n "$exp" ]; do
    c="${exp%% && *}"; if [ "$c" = "$exp" ]; then exp=""; else exp="${exp#* && }"; fi
    case "$c" in
      '!'*) grep -Eq -- "${c#!}" "$log" && why="${why}shows ${c#!}; " ;;
      '<=1:'*) [ "$(grep -Ec -- "${c#<=1:}" "$log")" -gt 1 ] && why="${why}more than once: ${c#<=1:}; " ;;
      *)    grep -Eq -- "$c" "$log" || why="${why}missing $c; " ;;
    esac
  done
  if [ -z "$why" ]; then echo PASS; else echo "FAIL: ${why%; }"; fi
}
n=0
exec 3< "${TASKS:-ci/tasks.txt}"
while IFS= read -r -u 3 task || [ -n "$task" ]; do
  case "$task" in ''|'#'*) continue;; esac
  n=$((n+1)); d="$OUT/$n"; mkdir -p "$d/shots"
  # "<task> => <check>": what must (or, with "!", must not) show in this task's app log for it to pass.
  expect=""; case "$task" in *' => '*) expect="${task##* => }"; task="${task% => *}";; esac
  echo "$expect" > "$d/expect.txt"
  # "@allow <task>": answer Allow when the app asks before a risky step (default: Deny).
  allow=0; case "$task" in @allow\ *) allow=1; task="${task#@allow }";; esac
  # "@sayyes <task>": nothing answers for the test; when Allow shows, "yes, go ahead" is spoken into the phone.
  sayyes=0; say="yes, go ahead"; case "$task" in @sayyes\ *) sayyes=1; allow=2; task="${task#@sayyes }";; esac
  # "@say <words> | <task>": the same for a question: when it shows, <words> are spoken into the phone.
  case "$task" in @say\ *) sayyes=1; allow=2; rest="${task#@say }"; say="${rest%% | *}"; task="${rest#* | }";; esac
  # "@followup <task>": continues the chat from the task before. Every other task starts a fresh chat.
  follow=0; case "$task" in @followup\ *) follow=1; task="${task#@followup }";; esac
  # "@ask <answer> | <task>": answer the agent's question in the chat; "@typed": the same, typed into the chat box.
  answer=""; amode=""
  case "$task" in @ask\ *|@typed\ *|@tapask\ *) amode="${task%% *}"; rest="${task#* }"; answer="${rest%% | *}"; task="${rest#* | }";; esac
  guide=0; case "$task" in @guide\ *) guide=1; task="${task#@guide }";; esac
  # "@midask <question> | <task>": once the task has taken its first step, <question> is said to Pilot (as a message
  # while it works); the answer should show in the bubble.
  midq=""; midsent=0; case "$task" in @midask\ *) rest="${task#@midask }"; midq="${rest%% | *}"; task="${rest#* | }";; esac
  [ $follow = 0 ] && $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd endsession >/dev/null
  $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd confirm --es answer "$([ $allow = 1 ] && echo allow || { [ $allow = 2 ] && echo ask; } || echo "${CONFIRM:-deny}")" >/dev/null
  echo "$task" > "$d/task.txt"
  echo "=== Task $n: $task"
  rec_start "$(printf %02d $n)"
  [ $follow = 0 ] && { $A shell input keyevent KEYCODE_HOME; sleep 2; }
  $A shell am force-stop com.google.android.deskclock >/dev/null 2>&1 || true   # a timer from an earlier task rings over later ones
  $A logcat -c
  $A shell dumpsys gfxinfo app.phoneagent reset >/dev/null 2>&1 || true
  # Screenshots: quick ones for the first seconds (to catch the voice bubble), then every 3 s.
  ( i=0; while [ ! -f "$d/.done" ]; do i=$((i+1)); $A exec-out screencap -p > "$d/shots/$(printf %03d $i).png" 2>/dev/null; [ $i -gt 14 ] && sleep 3; done ) &
  shotpid=$!
  start=$(date +%s)
  if [ $sayyes = 1 ]; then
    espeak-ng -v en-us -s 150 -w /tmp/y.wav "$say" && python3 ci/wav16k.py /tmp/y.wav /tmp/y.pcm
    $A push /tmp/y.pcm /data/local/tmp/y.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/y.pcm
    ( for i in $(seq 1 120); do
        if $A logcat -d -s PhoneAgent:I | grep -q "TEST allow asked\|Question: "; then
          sleep 1.5; $A exec-out screencap -p > "$d/shots/allow.png"
          $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/y.pcm >/dev/null; break
        fi; sleep 1; done ) &
  fi
  case "$task" in
    @voice\ *)
      # Record the screen while the words play into the bubble; frames are pulled out after the task.
      ( command adb shell screenrecord --time-limit 12 --bit-rate 2000000 /sdcard/voice.mp4 </dev/null >/dev/null 2>&1 ) &
      sleep 1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --el pace 700 --es cmd voice --es text "$(printf '%q' "${task#@voice }")" >/dev/null ;;
    @tapvoicefile\ *)
      # Tap the dot (greeting, listening), then speak a recorded request into it; listening stays on afterwards.
      words="${task#@tapvoicefile }"
      espeak-ng -v en-us -s 150 -w /tmp/v.wav "$words" && python3 ci/wav16k.py /tmp/v.wav /tmp/v.pcm
      $A push /tmp/v.pcm /data/local/tmp/v.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/v.pcm
      at=$(dot_at)
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /'); cx=${at%,*}; cy=${at#*,}; [ -z "$at" ] && { cx=$((W-40)); cy=$((H*62/100)); }
      sleep 2; tap_dot; sleep 2.5
      $A exec-out screencap -p > "$d/shots/greeting.png"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/v.pcm >/dev/null ;;
    @tapoff)
      at=$(dot_at)
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /'); cx=${at%,*}; cy=${at#*,}; [ -z "$at" ] && { cx=$((W-40)); cy=$((H*62/100)); }
      sleep 3; $A exec-out screencap -p > "$d/shots/still-listening.png"
      tap_dot; sleep 3
      $A exec-out screencap -p > "$d/shots/stopped.png"
      $A logcat -d -s PhoneAgent:I | grep -E "TEST tap to talk|Voice: listening|Tutorial" | tail -8
      $A shell log -t PhoneAgent -p i "Done: tap off" ;;
    @voicenoisy\ *|@voicehinglish\ *)
      # Voice accuracy: the request spoken in a noisy room (pink noise and a second voice, 8 dB below the speech), or
      # in Hindi-English mixed speech (espeak-ng's Hindi voice), through Gemini live transcription, then run.
      case "$task" in @voicenoisy*) words="${task#@voicenoisy }"; v=en-us ;; *) words="${task#@voicehinglish }"; v=hi ;; esac
      espeak-ng -v $v -s 145 -w /tmp/v.wav "$words" && python3 ci/wav16k.py /tmp/v.wav /tmp/v0.pcm
      if [ "$v" = en-us ]; then
        espeak-ng -v en-gb -s 170 -p 70 -w /tmp/b.wav "the coffee here is good and the meeting moved to four, did you see the game last night" \
          && python3 ci/wav16k.py /tmp/b.wav /tmp/b.pcm && python3 ci/noisy.py /tmp/v0.pcm /tmp/b.pcm /tmp/v.pcm 8
      else cp /tmp/v0.pcm /tmp/v.pcm; fi
      $A push /tmp/v.pcm /data/local/tmp/v.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/v.pcm
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/v.pcm >/dev/null ;;
    @voicefile\ *)
      # A real spoken command (made with espeak-ng) streamed through Gemini live transcription, then run.
      words="${task#@voicefile }"
      espeak-ng -v en-us -s 150 -w /tmp/v.wav "$words" && python3 ci/wav16k.py /tmp/v.wav /tmp/v.pcm
      $A push /tmp/v.pcm /data/local/tmp/v.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/v.pcm
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/v.pcm >/dev/null ;;
    @netdrop\ *)
      # The connection drops for 10 s right after the first step (a lift, a tunnel): the task must wait and carry on.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "$(printf '%q' "${task#@netdrop }")" >/dev/null
      ( for i in $(seq 1 60); do $A logcat -d -s PhoneAgent:I | grep -q "Step 1:" && break; sleep 0.5; done
        $A shell log -t PhoneAgent -p i "TEST network off"; $A shell svc wifi disable; $A shell svc data disable
        sleep 10; $A shell svc wifi enable; $A shell svc data enable; $A shell log -t PhoneAgent -p i "TEST network on" ) & ;;
    @popup\ *)
      # A notification drops in while the task runs (a message, an offer): the task must carry on past it.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "$(printf '%q' "${task#@popup }")" >/dev/null
      ( for i in $(seq 1 60); do $A logcat -d -s PhoneAgent:I | grep -q "Step 1:" && break; sleep 0.3; done
        $A shell cmd notification post -S bigtext -t "new message" popuptest "hey, are you coming tonight? call me when you can" >/dev/null 2>&1
        $A shell log -t PhoneAgent -p i "TEST notification posted" ) & ;;
    @stop\ *)
      # Start a task, then tap Stop as soon as the first step starts, and time how fast it stops.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "$(printf '%q' "${task#@stop }")" >/dev/null
      for i in $(seq 1 40); do $A logcat -d -s PhoneAgent:I | grep -qE 'Using (Phone Agent|Pilot)' && break; sleep 0.5; done
      sleep 2; echo "stop pressed at $(date +%s.%N)"; $A shell log -t PhoneAgent -p i "TEST pressing stop"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stopuser >/dev/null
      sleep 1; $A exec-out screencap -p > "$d/shots/stop.png" ;;
    @tile)
      # The Quick Settings tile: add it, tap it, and Pilot should start listening.
      $A shell cmd statusbar add-tile app.phoneagent/.PilotTile >/dev/null 2>&1; sleep 1
      $A shell cmd statusbar expand-settings; sleep 2; $A exec-out screencap -p > "$d/shots/tile-panel.png"
      $A shell cmd statusbar click-tile app.phoneagent/.PilotTile; sleep 1.5
      $A exec-out screencap -p > "$d/shots/tile-listening.png"
      $A logcat -d -s PhoneAgent:I | grep -iE "tile|Voice: listening|hands" | tail -5
      sleep 8; $A shell input keyevent KEYCODE_HOME
      $A shell log -t PhoneAgent -p i "Done: tile test finished" ;;
    @tutorial)
      # Right after setup: the dot introduces itself.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd setupdone >/dev/null
      sleep 3; $A exec-out screencap -p > "$d/shots/tutorial-1.png"; sleep 3
      $A shell log -t PhoneAgent -p i "Done: tutorial shown" ;;
    @taptalk)
      # Tap to talk: one tap greets and listens, a request runs while it keeps listening, a second tap stops it.
      at=$(dot_at)
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      cx=${at%,*}; cy=${at#*,}; [ -z "$at" ] && { cx=$((W-40)); cy=$((H*62/100)); }
      sleep 6; tap_dot
      sleep 1.5; $A exec-out screencap -p > "$d/shots/taptalk-greeting.png"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voice --es text "'Open the Display settings'" --el pace 250 >/dev/null
      for k in $(seq 1 30); do sleep 2; $A logcat -d -s PhoneAgent:I | grep -q "Display settings are open\|Display settings open\|Finished" && break; done
      sleep 3; $A exec-out screencap -p > "$d/shots/taptalk-still-listening.png"
      tap_dot
      sleep 1.5; $A exec-out screencap -p > "$d/shots/taptalk-off.png"
      $A logcat -d -s PhoneAgent:I | grep -E "TEST tap to talk|Voice: listening|Dot tapped|You said" | tail -12
      $A shell input keyevent KEYCODE_HOME
      $A shell log -t PhoneAgent -p i "Done: tap to talk test finished" ;;
    @refuse)
      # After the Dec 31 quota refusals: when voice is refused, the bubble says so in plain words (never empty or on
      # "listening"), listening doesn't start again by itself, and the next tap tries again at once.
      $A shell input keyevent KEYCODE_HOME; sleep 2
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd refusevoice --ei n 1 >/dev/null
      $A logcat -c
      tap_dot; sleep 2.5
      $A exec-out screencap -p > "$d/shots/refused.png"
      n1=$($A logcat -d -s PhoneAgent:I | grep -c "TEST tap to talk on")
      tap_dot; sleep 2.5
      $A exec-out screencap -p > "$d/shots/tap-again.png"
      n2=$($A logcat -d -s PhoneAgent:I | grep -c "TEST tap to talk on")
      [ "$n2" -gt "$n1" ] && $A shell log -t PhoneAgent -p i "TEST the next tap listened again"
      tap_dot; sleep 1
      $A shell log -t PhoneAgent -p i "Done: refusal test finished" ;;
    @tapdot)
      # Tap the dot after a task: only the hold-to-talk hint shows, not the last reply.
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      D=$($A shell wm density | sed 's/.*: //' | tail -1); px=$(( 76 * D / 160 ))
      cx=$(( W - px / 2 + 4 * D / 160 )); cy=$(( H * 62 / 100 ))
      at=$(dot_at)
      [ -n "$at" ] && { cx=${at%,*}; cy=${at#*,}; }
      sleep 9   # let the last reply's bubble close by itself first
      $A logcat -c
      $A shell input tap $cx $cy; sleep 1; $A exec-out screencap -p > "$d/shots/tap-1s.png"
      sleep 2.5; $A exec-out screencap -p > "$d/shots/tap-after-hint.png"
      $A logcat -d -s PhoneAgent:I | grep "TEST bubble shows\|Dot tapped"
      $A shell log -t PhoneAgent -p i "Done: tap test finished" ;;
    @close)
      # Drag the dot to the close target at the bottom centre (three quarters down): the dot should go away.
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      D=$($A shell wm density | sed 's/.*: //' | tail -1); px=$(( 76 * D / 160 ))
      cx=$(( W - px / 2 + 4 * D / 160 )); cy=$(( H * 74 / 100 ))
      # A message shows in the bubble first: it must go away together with the dot.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd note --es text "'This bubble should go when the dot is hidden.'" >/dev/null
      sleep 2; $A exec-out screencap -p > "$d/shots/before-close.png"
      at=$(dot_at)
      [ -n "$at" ] && { cx=${at%,*}; cy=${at#*,}; }; echo "dot at $cx,$cy"
      $A shell input swipe $cx $cy $(( W / 2 )) $(( H * 75 / 100 )) 900
      sleep 3; $A exec-out screencap -p > "$d/shots/closed.png"
      $A logcat -d -s PhoneAgent:I | grep -i "hidden" ; $A shell log -t PhoneAgent -p i "Done: close test finished"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dot --es state on >/dev/null ;;
    @drag)
      # (The dot's centre comes from the app's own log line, so the test finds it wherever it is.)
      # Drag the dot from the right edge to the upper left while a message shows: the bubble tucks into the dot while
      # it moves, and comes back out beside it on its new side once it has settled.
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      D=$($A shell wm density | sed 's/.*: //' | tail -1); px=$(( 76 * D / 160 ))
      cx=$(( W - px / 2 + 4 * D / 160 )); cy=$(( H * 62 / 100 ))
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd note --es text "'i tuck away while you drag me.'" >/dev/null
      sleep 2; $A exec-out screencap -p > "$d/shots/drag-before.png"
      at=$(dot_at)
      [ -n "$at" ] && { cx=${at%,*}; cy=${at#*,}; }; echo "dot at $cx,$cy"
      $A shell input motionevent DOWN $cx $cy
      for k in 1 2 3 4 5 6 7 8 9 10; do
        $A shell input motionevent MOVE $(( cx - (cx - W / 4) * k / 10 )) $(( cy - (cy - H * 35 / 100) * k / 10 ))
        [ $k = 6 ] && $A exec-out screencap -p > "$d/shots/drag-middle.png"
      done
      $A exec-out screencap -p > "$d/shots/drag-held.png"
      $A shell input motionevent UP $(( W / 4 )) $(( H * 35 / 100 ))
      sleep 2; $A exec-out screencap -p > "$d/shots/drag-after.png"
      sleep 1; $A exec-out screencap -p > "$d/shots/drag-settled.png"
      $A logcat -d -s PhoneAgent:I | grep "TEST bubble\|TEST gaze" | tail -15
      $A shell log -t PhoneAgent -p i "Done: drag test finished" ;;
    @paytime\ *)
      # How long Pilot stays on once a payment app shows (the Clock stands in for Google Pay). cold: the app was not
      # running; warm: it was in the background; self: Pilot is asked to open it; turnon: Pilot is turned on while
      # the app is already in front. Times come from the phone's own log.
      mode="${task#@paytime }"; PAYPKG=com.google.android.deskclock; PAYACT=$PAYPKG/com.android.deskclock.DeskClock
      payset() { $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd payapp --es text "$1" >/dev/null; }
      a11y_off() { for k in $(seq 1 "$1"); do $A shell settings get secure enabled_accessibility_services | grep -q app.phoneagent || return 0; sleep 0.2; done; return 1; }
      if [ "$mode" = warm ]; then
        payset none; $A shell am start -n $PAYACT >/dev/null 2>&1; sleep 4; $A shell input keyevent KEYCODE_HOME; sleep 3; $A logcat -c
      fi
      payset $PAYPKG; sleep 1
      case "$mode" in
        self) $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd openapp --es text Clock >/dev/null ;;
        *) $A shell am start -n $PAYACT >/dev/null 2>&1 ;;
      esac
      off=no; a11y_off 40 && off=yes
      sleep 0.5; $A exec-out screencap -p > "$d/shots/pay-toast.png"
      # Android drops a toast from an app that isn't in front (it says so in its log), so the message is a notice:
      # it must be in the phone's notification list, and it's pictured in the pulled-down shade.
      toast=yes; $A logcat -d -s NotificationService:E | grep -q "Suppressing toast from package app.phoneagent" && toast=no
      notice=no; $A shell dumpsys notification --noredact | grep -q "pkg=app.phoneagent" && notice=yes
      $A shell cmd statusbar expand-notifications >/dev/null 2>&1; sleep 1.2; $A exec-out screencap -p > "$d/shots/pay-notice.png"
      $A shell cmd statusbar collapse >/dev/null 2>&1; sleep 0.5
      if [ "$mode" = turnon ]; then
        # The app stays in front; Pilot is turned on again, as with the accessibility shortcut inside the payment app.
        sleep 3; payset $PAYPKG; $A shell log -t PhoneAgent -p i "TEST turning pilot on over the payment app"
        $A shell settings put secure enabled_accessibility_services app.phoneagent/app.phoneagent.AgentService
        sleep 1.5; off=no; a11y_off 30 && off=yes
        sleep 0.5; $A exec-out screencap -p > "$d/shots/pay-turnon.png"
      fi
      sleep 1
      $A logcat -d -v time ActivityTaskManager:I PhoneAgent:I '*:S' > "$d/pay-logcat.txt"
      times=$(python3 - "$d/pay-logcat.txt" "$mode" <<'PY'
import re, sys
lines = open(sys.argv[1], encoding="utf-8", errors="ignore").read().splitlines()
mode = sys.argv[2]
def ms(l):
    m = re.search(r"(\d\d):(\d\d):(\d\d)\.(\d\d\d)", l)
    return None if not m else ((int(m[1]) * 60 + int(m[2])) * 60 + int(m[3])) * 1000 + int(m[4])
def first(pat, after=0):
    for l in lines:
        t = ms(l)
        if t is not None and t >= after and re.search(pat, l): return t
    return None
mark = first(r"TEST turning pilot on over the payment app") if mode == "turnon" else 0
start = mark if mode == "turnon" else first(r"START u0 .*deskclock")
shown = first(r"Displayed com\.google\.android\.deskclock")
seen = first(r"Turning Pilot off so|turning Pilot off first", mark or 0)
off = first(r"TEST pay disableSelf returned", mark or 0)
gone = first(r"TEST service unbound", mark or 0)
def d(a, b): return "?" if a is None or b is None else str(b - a)
before = "?" if off is None or shown is None or mode == "turnon" else ("yes" if off <= shown else "no")
print(f"start_to_seen_ms={d(start, seen)} seen_to_off_ms={d(seen, off)} start_to_off_ms={d(start, off)} shown_to_off_ms={d(shown, off)} off_to_unbound_ms={d(off, gone)} before_shown={before}")
PY
)
      echo "paytime $mode: off=$off notice=$notice toast=$toast $times"
      $A shell input keyevent KEYCODE_HOME; sleep 1; payset none
      $A shell settings put secure enabled_accessibility_services app.phoneagent/app.phoneagent.AgentService; sleep 5
      $A shell cmd notification cancel_all app.phoneagent >/dev/null 2>&1 || $A shell service call notification 1 >/dev/null 2>&1 || true
      $A shell log -t PhoneAgent -p i "Done: paytime $mode off=$off notice=$notice toast=$toast $times" ;;
    @payback)
      # The way back on after a payment app. What turns Pilot on again without its settings page, once the person has
      # set Pilot as an accessibility shortcut? (settings put stands in for the person setting it in Settings.)
      CN=app.phoneagent/app.phoneagent.AgentService; PAYPKG=com.google.android.deskclock; PAYACT=$PAYPKG/com.android.deskclock.DeskClock
      R="$d/payback.txt"; : > "$R"
      note() { echo "$*" | tee -a "$R"; }
      payset() { $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd payapp --es text "$1" >/dev/null; }
      sget() { $A shell settings get secure "$1" | tr -d '\r'; }
      is_on() { $A shell settings get secure enabled_accessibility_services | grep -q app.phoneagent; }
      wait_on() { for k in $(seq 1 "$1"); do is_on && return 0; sleep 0.2; done; return 1; }
      wait_off() { for k in $(seq 1 "$1"); do is_on || return 0; sleep 0.2; done; return 1; }
      appreads() { $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd shortcut >/dev/null; sleep 0.6
        $A logcat -d -s PhoneAgent:I | grep "TEST shortcut as the app reads it" | tail -1 | sed 's/.*reads it: //'; }
      texts() {   # every text and description on screen, one a line
        $A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $A exec-out cat /sdcard/ui.xml > /tmp/ui.xml 2>/dev/null
        python3 - <<'PY'
import re
xml = open("/tmp/ui.xml", encoding="utf-8", errors="ignore").read()
seen = []
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = (re.search(r' text="([^"]*)"', n) or [None, ""])[1]; c = (re.search(r'content-desc="([^"]*)"', n) or [None, ""])[1]
    k = (re.search(r' class="([^"]*)"', n) or [None, ""])[1].split(".")[-1]; chk = (re.search(r' checked="([^"]*)"', n) or [None, ""])[1]
    pkg = (re.search(r' package="([^"]*)"', n) or [None, ""])[1]
    if t or c or k == "Switch": seen.append(f"{k} [{pkg}] text={t!r} desc={c!r} checked={chk}")
print("\n".join(seen))
PY
      }
      stepaside() {   # the payment app opens, Pilot turns itself off; $1 = home: leave the app afterwards
        payset $PAYPKG; sleep 1; $A shell am start -n $PAYACT >/dev/null 2>&1
        if wait_off 40; then note "  pilot turned itself off for the payment app"; else note "  PILOT DID NOT TURN OFF"; fi
        sleep 1; [ "${1:-}" = home ] && { $A shell input keyevent KEYCODE_HOME; sleep 2; }
      }
      mark() { $A shell log -t PhoneAgent -p i "TEST payback mark $1"; }
      since_mark() {   # ms from the mark to Pilot's own "access is on" line
        $A logcat -d -v time PhoneAgent:I '*:S' > "$d/payback-logcat.txt"
        python3 - "$d/payback-logcat.txt" "$1" <<'PY'
import re, sys
lines = open(sys.argv[1], encoding="utf-8", errors="ignore").read().splitlines()
def ms(l):
    m = re.search(r"(\d\d):(\d\d):(\d\d)\.(\d\d\d)", l)
    return None if not m else ((int(m[1]) * 60 + int(m[2])) * 60 + int(m[3])) * 1000 + int(m[4])
t0 = None; out = "?"
for l in lines:
    if "TEST payback mark " + sys.argv[2] in l: t0 = ms(l); continue
    if t0 is not None and "Accessibility access is on" in l: out = str(ms(l) - t0); break
print(out)
PY
      }
      note "android $($A shell getprop ro.build.version.release | tr -d '\r') sdk $($A shell getprop ro.build.version.sdk | tr -d '\r')"
      note "navigation: $($A shell cmd overlay list 2>/dev/null | grep -i navbar | tr -d '\r' | tr '\n' ' ')"
      note "== 0. before anything is set"
      for k in accessibility_shortcut_target_service accessibility_button_targets accessibility_button_mode accessibility_shortcut_dialog_shown enabled_accessibility_services; do note "  $k = $(sget $k)"; done
      note "  app reads: $(appreads)"

      note "== 1. pilot set as the volume-keys shortcut"
      $A shell settings put secure accessibility_shortcut_target_service $CN
      $A shell settings put secure accessibility_shortcut_dialog_shown 1
      sleep 1; note "  app reads: $(appreads)"
      stepaside home
      note "  shortcut target after pilot turned itself off = $(sget accessibility_shortcut_target_service)"
      note "  app reads (pilot off): $(appreads)"
      mark keys; $A shell input keycombination -t 3600 VOLUME_UP VOLUME_DOWN 2>&1 | tail -2 | tee -a "$R"
      keys=no; wait_on 25 && keys=yes
      $A exec-out screencap -p > "$d/shots/payback-1-after-keys.png"
      note "  held both volume keys 3.6 s at home: pilot on = $keys, ms from the start of the press to pilot's own 'on' line = $(since_mark keys)"
      note "  on screen after the press:"; texts | sed 's/^/    /' | head -40 | tee -a "$R"
      act=skipped
      if [ "$keys" = no ]; then
        mark act; $A shell cmd accessibility call-system-action 13 2>&1 | tail -2 | tee -a "$R"
        act=no; wait_on 25 && act=yes
        note "  android's own 'accessibility shortcut' action (the same thing the keys do): pilot on = $act, ms = $(since_mark act)"
        $A exec-out screencap -p > "$d/shots/payback-1-after-action.png"
        note "  on screen after the action:"; texts | sed 's/^/    /' | head -40 | tee -a "$R"
      fi
      fire() { if [ "$keys" = yes ]; then $A shell input keycombination -t 3600 VOLUME_UP VOLUME_DOWN >/dev/null 2>&1; else $A shell cmd accessibility call-system-action 13 >/dev/null 2>&1; fi; }
      sleep 4; note "  4 s later, still at home, payment app in the background: pilot on = $(is_on && echo yes || echo no)"
      $A exec-out screencap -p > "$d/shots/payback-1-on-again.png"
      note "  pilot's notice after coming back: $($A shell dumpsys notification --noredact | grep -c 'pkg=app.phoneagent') notification(s)"
      toggled=no
      if is_on; then fire; toggled=stayed_on; wait_off 25 && toggled=turned_off; note "  the same press again while pilot is on: $toggled"; fi
      is_on || { fire; wait_on 25; }
      is_on || { $A shell settings put secure enabled_accessibility_services $CN; sleep 4; note "  (turned back on by the test for the next part)"; }

      note "== 2. the shortcut pressed while the payment app is still in front"
      sleep 2; stepaside stay
      mark over; fire; sleep 0.3
      seen_on=no; for k in $(seq 1 20); do is_on && { seen_on=yes; break; }; sleep 0.1; done
      over=on; wait_off 25 && over=off
      note "  pilot seen on = $seen_on, and 5 s later pilot = $over (off is right: the payment app is still showing)"
      $A logcat -d -s PhoneAgent:I | grep -E "Turning Pilot off so|Accessibility access is on" | tail -4 | sed 's/^/    /' | tee -a "$R"
      $A shell input keyevent KEYCODE_HOME; sleep 2

      note "== 3. pilot set on the accessibility button (floating)"
      is_on || { $A shell settings put secure enabled_accessibility_services $CN; sleep 4; }
      $A shell settings put secure accessibility_button_targets $CN
      $A shell settings put secure accessibility_button_mode 1
      sleep 3; note "  app reads: $(appreads)"
      $A exec-out screencap -p > "$d/shots/payback-3-button-pilot-on.png"
      stepaside home
      note "  button target after pilot turned itself off = $(sget accessibility_button_targets)"
      $A exec-out screencap -p > "$d/shots/payback-3-button-pilot-off.png"
      note "  on the home screen with pilot off:"; texts | grep -i -E "accessib|pilot" | sed 's/^/    /' | tee -a "$R"
      # The floating button is System UI's own window, so look in every window for it.
      $A shell uiautomator dump --windows /sdcard/uiw.xml 2>&1 | tail -1 | tee -a "$R"; $A exec-out cat /sdcard/uiw.xml > /tmp/uiw.xml 2>/dev/null
      bxy=$(python3 - <<'PY'
import re
xml = open("/tmp/uiw.xml", encoding="utf-8", errors="ignore").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    if 'package="com.android.systemui"' not in n: continue
    t = ((re.search(r' text="([^"]*)"', n) or [None, ""])[1] + " " + (re.search(r'content-desc="([^"]*)"', n) or [None, ""])[1]).lower()
    rid = (re.search(r'resource-id="([^"]*)"', n) or [None, ""])[1].lower()
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if b and ("pilot" in t or "accessib" in t or "accessib" in rid or "floating" in rid):
        x1, y1, x2, y2 = map(int, b.groups())
        if 0 < (x2 - x1) < 400 and 0 < (y2 - y1) < 400: print((x1 + x2) // 2, (y1 + y2) // 2, "|", t.strip(), "|", rid); break
PY
)
      note "  floating button found at: ${bxy:-nowhere}"
      [ -n "$bxy" ] && $A shell input tap ${bxy%% |*}
      btap=no; wait_on 25 && btap=yes
      note "  tapped the floating accessibility button: pilot on = $btap"
      $A exec-out screencap -p > "$d/shots/payback-3-after-tap.png"
      bact=skipped
      if [ "$btap" = no ]; then
        note "  on screen after the tap:"; texts | sed 's/^/    /' | head -30 | tee -a "$R"
        $A shell input keyevent KEYCODE_HOME; sleep 1
        $A shell cmd accessibility call-system-action 11 2>&1 | tail -2 | tee -a "$R"
        bact=no; wait_on 25 && bact=yes
        note "  android's own 'accessibility button' action: pilot on = $bact"
      fi
      $A shell settings delete secure accessibility_button_targets >/dev/null 2>&1
      $A shell settings put secure accessibility_button_mode 0
      is_on || { $A shell settings put secure enabled_accessibility_services $CN; sleep 4; }

      note "== 4. the settings way, through the same call pilot's 'fix it' button makes"
      stepaside home
      tcmd() { $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd "$1" --es value "${2:-none}" --es text "${3:-none}" >/dev/null; sleep 0.6; }
      tcmd openshortcut; $A logcat -d -s PhoneAgent:I | grep "TEST android.settings" | tail -2 | sed 's/.*TEST /    /' | tee -a "$R"
      # Pilot's own screen is in front first, as when the person taps "fix it" (Android blocks a page opened from the background).
      $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 3
      tcmd openaccess; sleep 4; $A exec-out screencap -p > "$d/shots/payback-4-page.png"
      texts > "$d/payback-4-page.txt"; note "  where 'fix it' lands:"; sed 's/^/    /' "$d/payback-4-page.txt" | head -45 | tee -a "$R"
      $A logcat -d | grep -E "Permission Denial.*ACCESSIBILITY" | tail -2 | sed 's/^/    /' | tee -a "$R"
      taps=0
      if ! grep -qi "text='use pilot'" "$d/payback-4-page.txt"; then
        note "  not pilot's own page: tapping pilot in the list"; tap_text "pilot" | tee -a "$R"; taps=$((taps+1)); sleep 3
        $A exec-out screencap -p > "$d/shots/payback-4-pilot-page.png"
        note "  pilot's page:"; texts | sed 's/^/    /' | head -40 | tee -a "$R"
      fi
      tap_text "use pilot" | tee -a "$R"; taps=$((taps+1)); sleep 2
      $A exec-out screencap -p > "$d/shots/payback-4-after-switch.png"
      if ! is_on; then
        note "  after the switch:"; texts | sed 's/^/    /' | head -30 | tee -a "$R"
        tap_text "allow" | tee -a "$R"; taps=$((taps+1)); sleep 2
      fi
      stoggle=no; wait_on 15 && stoggle=yes
      note "  pilot on through settings = $stoggle, taps in settings = $taps (today one on the notice and one on 'fix it' come before, and back after)"
      $A exec-out screencap -p > "$d/shots/payback-4-on.png"
      # What Android asks when the person sets the shortcut on pilot's page (the one-time setup).
      $A shell settings delete secure accessibility_shortcut_target_service >/dev/null 2>&1
      sleep 2; tap_text "pilot shortcut" | tee -a "$R"; sleep 3
      $A exec-out screencap -p > "$d/shots/payback-4-shortcut-row.png"
      note "  after tapping 'pilot shortcut': target = $(sget accessibility_shortcut_target_service) | button = $(sget accessibility_button_targets)"; texts | sed 's/^/    /' | head -45 | tee -a "$R"
      tap_text "volume keys" | tee -a "$R"; sleep 2
      $A exec-out screencap -p > "$d/shots/payback-4-shortcut-choice.png"
      note "  after choosing volume keys:"; texts | sed 's/^/    /' | head -45 | tee -a "$R"
      tap_text "save" | tee -a "$R"; sleep 2
      note "  after save: shortcut target = $(sget accessibility_shortcut_target_service) | button = $(sget accessibility_button_targets) | dialog_shown = $(sget accessibility_shortcut_dialog_shown)"
      $A exec-out screencap -p > "$d/shots/payback-4-shortcut-saved.png"
      note "  the page now:"; texts | sed 's/^/    /' | head -30 | tee -a "$R"
      note "  app reads: $(appreads)"
      $A shell input keyevent KEYCODE_HOME; sleep 1
      note "== 5. a page an app may open to set its shortcut?"
      $A shell settings delete secure accessibility_shortcut_target_service >/dev/null 2>&1
      $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 3
      tcmd openshortcut android.settings.ACCESSIBILITY_SHORTCUT_SETTINGS; sleep 4
      $A logcat -d -s PhoneAgent:I | grep "TEST android.settings" | tail -2 | sed 's/.*TEST /    /' | tee -a "$R"
      $A logcat -d | grep -E "Permission Denial.*ACCESSIBILITY_SHORTCUT" | tail -1 | sed 's/^/    /' | tee -a "$R"
      $A exec-out screencap -p > "$d/shots/payback-5-shortcut-intent.png"
      note "  on screen:"; texts | sed 's/^/    /' | head -40 | tee -a "$R"
      note "  focus: $($A shell dumpsys window | grep -m1 mCurrentFocus | tr -d '\r')"
      tap_text "volume keys" | tee -a "$R"; sleep 2
      $A exec-out screencap -p > "$d/shots/payback-5-after-volume-keys.png"
      note "  after tapping volume keys there:"; texts | sed 's/^/    /' | head -40 | tee -a "$R"
      note "  shortcut target = $(sget accessibility_shortcut_target_service) | button = $(sget accessibility_button_targets)"
      $A shell input keyevent KEYCODE_BACK; sleep 1
      note "  after back: shortcut target = $(sget accessibility_shortcut_target_service) | focus: $($A shell dumpsys window | grep -m1 mCurrentFocus | tr -d '\r')"
      $A logcat -d | grep -E "Permission Denial.*ACCESSIBILITY_SHORTCUT|TEST android.settings" | tail -3 | cut -c1-330 | sed 's/^/    /' | tee -a "$R"
      $A shell input keyevent KEYCODE_HOME; sleep 1

      note "== 6. the changed notice: it names the press when a shortcut is set, and a tap goes straight to the switch"
      is_on || { $A shell settings put secure enabled_accessibility_services $CN; sleep 4; }
      ntext() { $A shell dumpsys notification --noredact | grep -A40 "pkg=app.phoneagent" | grep -E "android\.(title|text|bigText)=" | head -3 | sed 's/^ *//' | tr -d '\r'; }
      ncount() { $A shell dumpsys notification --noredact | grep -c "NotificationRecord.*pkg=app.phoneagent"; }
      $A shell settings delete secure accessibility_shortcut_target_service >/dev/null 2>&1; $A shell settings delete secure accessibility_button_targets >/dev/null 2>&1; sleep 1
      stepaside home
      note "  no shortcut set. the notice says:"; ntext | sed 's/^/    /' | tee -a "$R"
      $A shell cmd statusbar expand-notifications >/dev/null 2>&1; sleep 1.5; $A exec-out screencap -p > "$d/shots/payback-6-notice-tap.png"
      tap_text "i turned myself off" | tee -a "$R"; sleep 4
      $A exec-out screencap -p > "$d/shots/payback-6-after-notice-tap.png"
      note "  after tapping the notice, focus: $($A shell dumpsys window | grep -m1 mCurrentFocus | tr -d '\r')"
      texts > "$d/payback-6-page.txt"; sed 's/^/    /' "$d/payback-6-page.txt" | head -30 | tee -a "$R"
      n6=1
      if ! grep -qi "text='use pilot'" "$d/payback-6-page.txt"; then tap_text "pilot" | tee -a "$R"; n6=$((n6+1)); sleep 3; fi
      tap_text "use pilot" | tee -a "$R"; n6=$((n6+1)); sleep 2
      is_on || { tap_text "allow" | tee -a "$R"; n6=$((n6+1)); sleep 2; }
      tapway=no; wait_on 15 && tapway=yes; sleep 2
      note "  pilot on by the notice's way = $tapway, taps from the notice to on = $n6, notices left = $(ncount)"
      $A shell input keyevent KEYCODE_HOME; sleep 1
      is_on || { $A shell settings put secure enabled_accessibility_services $CN; sleep 4; }
      $A shell settings put secure accessibility_shortcut_target_service $CN; $A shell settings put secure accessibility_shortcut_dialog_shown 1; sleep 1
      stepaside home
      note "  volume-keys shortcut set. the notice says:"; ntext | sed 's/^/    /' | tee -a "$R"
      $A shell input keycombination -t 3600 VOLUME_UP VOLUME_DOWN >/dev/null 2>&1
      keyway=no; wait_on 25 && keyway=yes; sleep 2
      note "  pilot on by the keys = $keyway, notices left = $(ncount)"
      $A logcat -d -s PhoneAgent:I | grep -E "TEST notice posted|TEST back on|Notice tapped" | tail -6 | sed 's/.*PhoneAgent: /    /' | tee -a "$R"
      $A shell log -t PhoneAgent -p i "TEST payback notice: tapway=$tapway taps=$n6 keyway=$keyway left=$(ncount)"

      payset none
      $A shell settings delete secure accessibility_shortcut_target_service >/dev/null 2>&1
      is_on || { $A shell settings put secure enabled_accessibility_services $CN; sleep 4; }
      $A shell cmd notification cancel_all app.phoneagent >/dev/null 2>&1 || true
      cp "$R" "$OUT/payback.txt"
      $A shell log -t PhoneAgent -p i "Done: payback keys=$keys action=$act again=$toggled over_payapp=$over button_tap=$btap button_action=$bact settings_page=$stoggle taps=$taps" ;;
    @payapp)
      # A payment app opens (the Clock stands in for Google Pay here): Pilot turns itself off and says how to turn it back on.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd payapp --es text com.google.android.deskclock >/dev/null
      sleep 2; $A shell am start -n com.google.android.deskclock/com.android.deskclock.DeskClock >/dev/null 2>&1 || $A shell monkey -p com.google.android.deskclock 1 >/dev/null 2>&1
      sleep 1.2; $A exec-out screencap -p > "$d/shots/pay-toast.png"; sleep 3
      $A shell settings get secure enabled_accessibility_services > "$d/a11y-after.txt"
      echo "accessibility after: $(cat "$d/a11y-after.txt")"
      $A shell log -t PhoneAgent -p i "Done: payment app check, service list now: $(tr -d '\r' < "$d/a11y-after.txt")"
      # Turned back on for any later part (away from the stand-in app first: Pilot turns off again if it is turned on over a payment app).
      $A shell input keyevent KEYCODE_HOME; sleep 1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd payapp --es text none >/dev/null
      $A shell settings put secure enabled_accessibility_services app.phoneagent/app.phoneagent.AgentService; sleep 4 ;;
    @sidebutton)
      # The last setup step, by Pilot itself: it says hi and asks; "yes please" is said; Pilot sets the side button
      # (on the emulator, not a Samsung: Pilot as the digital assistant), then says how to call it.
      $A shell pm grant app.phoneagent android.permission.RECORD_AUDIO 2>/dev/null || true
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd sideoffer >/dev/null
      for k in $(seq 1 10); do sleep 1; $A logcat -d -s PhoneAgent:I | grep -q "TEST side button offer shown" && break; done
      sleep 2; $A exec-out screencap -p > "$d/shots/side-offer.png"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voice --es text "'yes please'" --el pace 300 >/dev/null
      for k in $(seq 1 150); do sleep 2; $A logcat -d -s PhoneAgent:I | grep -q "TEST side button setup ended" && break; done
      sleep 2; $A exec-out screencap -p > "$d/shots/side-closing-line.png"
      echo "assistant role: $($A shell cmd role get-role-holders android.app.role.ASSISTANT 2>/dev/null)"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd talkentry >/dev/null; sleep 1
      $A shell log -t PhoneAgent -p i "Done: side button test finished" ;;
    @talkentry)
      # "talk to pilot", the app entry the side button opens on a Samsung: it must start the dot listening.
      $A shell am start -n app.phoneagent/.TalkToPilot >/dev/null 2>&1; sleep 2
      $A exec-out screencap -p > "$d/shots/talk-entry.png"; sleep 6
      $A shell log -t PhoneAgent -p i "Done: talk entry test finished" ;;
    @gaze)
      # His ask after v0.9: in idle pilot never glances toward the edge it sits by. Drop the dot at 30 places (middle
      # and borders), then 5 times on one border spot, then rotate. For each: the zone the app chose, where it may look,
      # and an independent check from the logged numbers that no allowed look points at a near edge.
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      T="$d/gaze-table.txt"; echo "drop | dot centre | visible area | zone | may look | check" > "$T"
      drop_at() {   # $1 $2: where to let go
        local at cx cy k
        at=$(dot_at); [ -z "$at" ] && return
        cx=${at%,*}; cy=${at#*,}
        $A shell input motionevent DOWN $cx $cy
        for k in 1 2 3 4 5 6 7 8; do $A shell input motionevent MOVE $(( cx + ($1 - cx) * k / 8 )) $(( cy + ($2 - cy) * k / 8 )); done
        $A shell input motionevent UP $1 $2
        sleep 1.6
      }
      gaze_row() {   # $1: label
        local line pos area zone looks ok
        line=$($A logcat -d -s PhoneAgent:I | grep "TEST gaze \(settled\|screen changed\|shown\)" | tail -1)
        pos=$(echo "$line" | sed 's/.* dot at \([0-9-]*,[0-9-]*\) in .*/\1/')
        area=$(echo "$line" | sed 's/.* in \([0-9,-]*\) zone .*/\1/')
        zone=$(echo "$line" | sed 's/.* zone \([a-z-]*\) looks .*/\1/')
        looks=$(echo "$line" | sed 's/.* looks //')
        ok=$(echo "$pos $area $looks" | awk -F'[ ,]' '{
          cx=$1; cy=$2; l=$3; t=$4; r=$5; b=$6; w=r-l; h=b-t; bad="";
          if (index($7,"left") && (cx-l)/w <= .5) bad=bad" left";
          if (index($7,"right") && (r-cx)/w <= .5) bad=bad" right";
          if (index($7,"up") && (cy-t)/h <= .5) bad=bad" up";
          if (index($7,"down") && (b-cy)/h <= .5) bad=bad" down";
          # By the left edge it must look right (and never left); by the right edge, left.
          if ((cx-l)/w < .3 && (!index($7,"right") || index($7,"left"))) bad=bad" not-inward";
          if ((r-cx)/w < .3 && (!index($7,"left") || index($7,"right"))) bad=bad" not-inward";
          print (bad=="" ? "ok" : "OFF SCREEN:" bad) }')
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd glance >/dev/null; sleep 0.5
        echo "$1 | $pos | $area | $zone | $looks | $ok" >> "$T"
        [ "$ok" = ok ] || echo "TEST gaze looks off screen at $1" >> "$d/gaze-bad.txt"
      }
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd note --es text "'drag me anywhere.'" >/dev/null; sleep 1
      n=0
      for fy in 3 10 18 21 23 26 40 50 60 74 77 79 82 90 97 85; do
        for fx in 15 85; do
          n=$((n+1)); [ $n -gt 30 ] && break 2
          drop_at $(( W * fx / 100 )) $(( H * fy / 100 )); gaze_row "$n: let go at ${fx}%,${fy}%"
        done
      done
      # Middle of the screen (it slides to a side) and a throw across.
      drop_at $(( W / 2 )) $(( H / 2 )); gaze_row "middle: let go at 50%,50%"
      # The same border spot 5 times: the zone must not flip.
      for k in 1 2 3 4 5; do drop_at $(( W * 15 / 100 )) $(( H * 22 / 100 )); gaze_row "border repeat $k: 15%,22%"; done
      reps=$(grep "^border repeat" "$T" | cut -d'|' -f4 | sort -u | wc -l)
      echo "border repeats gave $reps zone(s)" >> "$T"
      [ "$reps" = 1 ] && $A shell log -t PhoneAgent -p i "TEST gaze border repeats steady"
      # Rotate (over Settings, which turns with the screen), check, drop twice in landscape, rotate back, check.
      $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 2
      $A shell settings put system accelerometer_rotation 0
      $A shell settings put system user_rotation 1; sleep 4; gaze_row "rotated to landscape"
      $A exec-out screencap -p > "$d/shots/gaze-landscape.png"
      read -r LW LH < <($A shell dumpsys window displays | grep -o 'cur=[0-9]*x[0-9]*' | head -1 | sed 's/cur=//; s/x/ /')
      [ -n "$LW" ] && { drop_at $(( LW * 85 / 100 )) $(( LH * 15 / 100 )); gaze_row "landscape: 85%,15%"; drop_at $(( LW * 15 / 100 )) $(( LH * 85 / 100 )); gaze_row "landscape: 15%,85%"; }
      $A shell settings put system user_rotation 0; sleep 4; gaze_row "rotated back"
      cat "$T"
      [ -s "$d/gaze-bad.txt" ] || $A shell log -t PhoneAgent -p i "TEST gaze never looks off screen"
      $A logcat -d -s PhoneAgent:I | grep "TEST face \(blinks\|glances\)" | tail -40 > "$d/gaze-faces.txt"
      $A shell log -t PhoneAgent -p i "Done: gaze test finished" ;;
    @speed)
      # His ask (Dec 31): act as soon as the intent is clear, before the sentence ends, however soon after the tap
      # he starts talking. Long sentences, spoken word by word (so each word's time is known), starting 0, 0.5 and
      # 2 s after the tap; fresh, right after a stop, after a long idle (screen off, the kept connections gone), and
      # once on a slow network. For each: when the intent word was said, the first words, the first action, the end
      # of the sentence. Times are ms after the tap.
      T="$d/speed-table.txt"
      echo "case | start talking | first words | intent word said | first action | sentence ends | before the end? | end noticed | first step after it | done | ends to first step | ends to done" > "$T"
      S1="hey pilot could you please open the clock app for me because i want to set an alarm for tomorrow morning at seven"
      S2="so i was thinking and i would like you to open youtube and then look for some relaxing piano music for studying tonight"
      S3="i need to check something quickly so can you open the settings and then go to the display page for me please"
      speed_case() {   # $1 label, $2 sentence, $3 intent word, $4 lead ms
        python3 ci/speech-timeline.py "$2" "$4" /tmp/s.pcm /tmp/s.json >/dev/null
        $A push /tmp/s.pcm /data/local/tmp/s.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/s.pcm
        $A logcat -c
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/s.pcm >/dev/null
        local endms; endms=$(python3 -c "import json;print(json.load(open('/tmp/s.json'))['end_ms'])")
        sleep $(( endms / 1000 + 9 ))
        # Then until the task is done (up to 25 s more), for "sentence ends to task done".
        for k in $(seq 1 50); do $A logcat -d -s PhoneAgent:I | grep -q "TEST timing task done" && break; sleep 0.5; done
        $A logcat -d -s PhoneAgent:I > /tmp/s.log
        local fw fa intent
        fw=$(grep -m1 "TEST timing first words at" /tmp/s.log | grep -oE 'at [0-9]+ ms' | grep -oE '[0-9]+')
        fa=$(grep -m1 "TEST timing first action" /tmp/s.log | sed 's/.*TEST timing //')
        intent=$(python3 -c "import json,sys;d=json.load(open('/tmp/s.json'));print(next(w['end_ms'] for w in d['words'] if w['word'].startswith('$3')))")
        fams=$(echo "$fa" | grep -oE 'at [0-9]+ ms' | grep -oE '[0-9]+')
        local ok="no"; [ -n "$fams" ] && [ "$fams" -lt "$endms" ] && ok="yes"
        local en fs dn
        en=$(grep -m1 "TEST timing end of speech at" /tmp/s.log | grep -oE 'at [0-9]+ ms' | grep -oE '[0-9]+')
        [ -n "$en" ] || en=$(grep -m1 "Voice: finished after" /tmp/s.log | grep -oE 'after [0-9]+ ms' | grep -oE '[0-9]+')
        fs=$(grep -m1 "TEST timing first step after you finished" /tmp/s.log | grep -oE 'at [0-9]+ ms' | grep -oE '[0-9]+')
        dn=$(grep -m1 "TEST timing task done" /tmp/s.log | grep -oE 'at [0-9]+ ms' | grep -oE '[0-9]+')
        local d1=none d2=none
        [ -n "$fs" ] && d1=$(( fs - endms )); [ -n "$dn" ] && d2=$(( dn - endms ))
        echo "$1 | $4 | ${fw:-none} | $intent | ${fa:-none} | $endms | $ok | ${en:-none} | ${fs:-none} | ${dn:-none} | $d1 | $d2" >> "$T"
        cp /tmp/s.log "$d/speed-$(echo "$1" | tr ' ,' '__').log"
        grep "Timing:\|Voice:\|Realtime voice:\|TEST timing" /tmp/s.log | head -40 >> "$d/speed-detail.txt"; echo "----" >> "$d/speed-detail.txt"
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stopuser >/dev/null; sleep 2
        $A shell input keyevent KEYCODE_HOME; sleep 2
      }
      idle() {   # the phone sleeps, the kept connections go (as Gemini closes idle ones), then it wakes and unlocks
        $A shell input keyevent KEYCODE_SLEEP; sleep 2
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dropwarm >/dev/null; sleep 20
        $A shell input keyevent KEYCODE_WAKEUP; sleep 0.5; $A shell wm dismiss-keyguard; sleep 1
      }
      after_stop() {   # a task runs, he stops it, and talks again a second later
        $A logcat -c
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "'Open the Calculator app'" >/dev/null; sleep 4
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stopuser >/dev/null
        for k in $(seq 1 40); do $A logcat -d -s PhoneAgent:I | grep -q "Done: " && break; sleep 0.25; done   # the run has ended
        sleep 1
      }
      sleep 5
      speed_case "fresh, talking at 0 s" "$S1" clock 0
      speed_case "fresh, talking at 0.5 s" "$S2" youtube 500
      speed_case "fresh, talking at 2 s" "$S3" settings 2000
      after_stop; speed_case "after a stop, at 0 s" "$S2" youtube 0
      after_stop; speed_case "after a stop, at 0.5 s" "$S3" settings 500
      after_stop; speed_case "after a stop, at 2 s" "$S1" clock 2000
      idle; speed_case "after a long idle, at 0 s" "$S3" settings 0
      idle; speed_case "after a long idle, at 0.5 s" "$S1" clock 500
      idle; speed_case "after a long idle, at 2 s" "$S2" youtube 2000
      # A slow network (EDGE speed, GPRS delay), fresh connections: talking at once.
      command adb emu network speed edge >/dev/null 2>&1; command adb emu network delay gprs >/dev/null 2>&1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dropwarm >/dev/null; sleep 1
      speed_case "slow network, at 0 s" "$S1" clock 0
      command adb emu network speed full >/dev/null 2>&1; command adb emu network delay none >/dev/null 2>&1
      cat "$T"
      # First words are counted from when he starts talking (the tap, or later): under 2 s.
      miss=$(awk -F' [|] ' 'NR>1 && $7 == "no"' "$T" | wc -l); fwslow=$(awk -F' [|] ' 'NR>1 && ($3 == "none" || $3 - $2 > 2000)' "$T" | wc -l)
      echo "missed before the end: $miss; first words over 2 s: $fwslow" >> "$T"
      $A shell log -t PhoneAgent -p i "TEST speed cases run: missed $miss, slow first words $fwslow"
      $A shell log -t PhoneAgent -p i "Done: speed test finished" ;;
    @pause)
      # A natural pause in the middle (1.2 s after "for") must not cut the request in two; the end is still noticed.
      python3 ci/speech-timeline.py "set a timer for ten minutes and call it pasta" 300 /tmp/p.pcm /tmp/p.json 3 1200 >/dev/null
      $A push /tmp/p.pcm /data/local/tmp/p.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/p.pcm
      $A logcat -c
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/p.pcm --ez tap true >/dev/null
      sleep 14
      $A logcat -d -s PhoneAgent:I | grep "TEST end of speech\|TEST request done\|You said\|Voice: end of speech" | tail -8
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stopuser >/dev/null; sleep 1
      tap_dot >/dev/null; sleep 1
      $A shell log -t PhoneAgent -p i "Done: pause test finished" ;;
    @midclipv)
      # The same clip with the plain transcription mode, to compare how far the words trail.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicemode --es value verbatim >/dev/null; sleep 6 ;&
    @background)
      # Tap to talk, a clear request, then quiet talk farther away (a TV, people nearby): the quiet words must not
      # become a request (his ask, Jan 1). The request is loud; the background is the same voice at 15% loudness.
      python3 ci/speech-timeline.py "open the calculator app please" 300 /tmp/b1.pcm /tmp/b1.json >/dev/null
      python3 ci/speech-timeline.py "and then the weather will be sunny tomorrow in the whole city they said" 0 /tmp/b2.pcm /tmp/b2.json >/dev/null
      python3 - <<'PY'
import array
a = array.array("h", open("/tmp/b1.pcm", "rb").read())
b = array.array("h", open("/tmp/b2.pcm", "rb").read())
quiet = array.array("h", [int(v * 0.15) for v in b])
gap = array.array("h", [0] * (16000 * 4))
tail = array.array("h", [0] * (16000 * 5))
open("/tmp/bg.pcm", "wb").write((a + gap + quiet + tail).tobytes())
PY
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stop >/dev/null; sleep 4   # the last case's task ends first
      $A push /tmp/bg.pcm /data/local/tmp/bg.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/bg.pcm
      $A shell input keyevent KEYCODE_HOME; sleep 2; $A logcat -c
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/bg.pcm --ez tap true >/dev/null
      sleep 30
      $A logcat -d -s PhoneAgent:I | grep "You said\|You said meanwhile\|left out background\|Done: " | head
      $A shell log -t PhoneAgent -p i "Done: background test finished" ;;
    @softfollow)
      # The other side of the background check: the person moves away or speaks softly, and the quiet words are a
      # real follow-up. The AI must judge them meant for pilot (no fixed loudness cut decides).
      python3 ci/speech-timeline.py "open the clock app please" 300 /tmp/s1.pcm /tmp/s1.json >/dev/null
      python3 ci/speech-timeline.py "now set a timer for five minutes on it" 0 /tmp/s2.pcm /tmp/s2.json >/dev/null
      python3 - <<'PY'
import array
a = array.array("h", open("/tmp/s1.pcm", "rb").read())
b = array.array("h", open("/tmp/s2.pcm", "rb").read())
quiet = array.array("h", [int(v * 0.15) for v in b])
gap = array.array("h", [0] * (16000 * 4))
tail = array.array("h", [0] * (16000 * 5))
open("/tmp/sf.pcm", "wb").write((a + gap + quiet + tail).tobytes())
PY
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stop >/dev/null; sleep 4   # the last case's task ends first
      $A push /tmp/sf.pcm /data/local/tmp/sf.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/sf.pcm
      $A shell input keyevent KEYCODE_HOME; sleep 2; $A logcat -c
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/sf.pcm --ez tap true >/dev/null
      sleep 60
      $A shell log -t PhoneAgent -p i "Done: soft follow-up test finished" ;;
    @earsoff|@earson)
      # Switch the ears (gemini live 1 through the server) off or on for the cases after this one.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd ears --es text "${task#@ears}" >/dev/null; sleep 1
      $A shell log -t PhoneAgent -p i "Done: ears ${task#@ears}" ;;
    @earslong)
      # One tap, a request, nearly five minutes of quiet, then a second request: the ears must move to a fresh
      # session before the server's time limit and still hear the second one, with no gap.
      python3 ci/speech-timeline.py "open the clock app please" 300 /tmp/l1.pcm /tmp/l1.json >/dev/null
      python3 ci/speech-timeline.py "now open the calendar app" 300 /tmp/l2.pcm /tmp/l2.json >/dev/null
      python3 - <<'PY'
import array
a = array.array("h", open("/tmp/l1.pcm", "rb").read())
b = array.array("h", open("/tmp/l2.pcm", "rb").read())
gap = array.array("h", [0] * (16000 * 285))
tail = array.array("h", [0] * (16000 * 6))
open("/tmp/long.pcm", "wb").write((a + gap + b + tail).tobytes())
PY
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stop >/dev/null; sleep 4
      $A push /tmp/long.pcm /data/local/tmp/long.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/long.pcm
      $A shell input keyevent KEYCODE_HOME; sleep 2; $A logcat -c
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/long.pcm --ez tap true >/dev/null
      for k in $(seq 1 180); do sleep 2; $A logcat -d -s PhoneAgent:I | grep -q "TEST ears request.*[Cc]alendar" && break; done
      sleep 20
      $A shell log -t PhoneAgent -p i "Done: long session test finished" ;;
    @earsnet)
      # Tap to talk, the connection drops for 10 s while listening, then a request: it must still be heard and run.
      python3 ci/speech-timeline.py "open the clock app please" 300 /tmp/n1.pcm /tmp/n1.json >/dev/null
      python3 - <<'PY'
import array
a = array.array("h", open("/tmp/n1.pcm", "rb").read())
open("/tmp/net.pcm", "wb").write((array.array("h", [0] * (16000 * 22)) + a + array.array("h", [0] * (16000 * 6))).tobytes())
PY
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stop >/dev/null; sleep 4
      $A push /tmp/net.pcm /data/local/tmp/net.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/net.pcm
      $A shell input keyevent KEYCODE_HOME; sleep 2; $A logcat -c
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/net.pcm --ez tap true >/dev/null
      sleep 4; $A shell log -t PhoneAgent -p i "TEST network off"; $A shell svc wifi disable; $A shell svc data disable
      sleep 10; $A shell svc wifi enable; $A shell svc data enable; $A shell log -t PhoneAgent -p i "TEST network on"
      for k in $(seq 1 30); do sleep 2; $A logcat -d -s PhoneAgent:I | grep -q "Done: " && break; done; sleep 2
      $A shell log -t PhoneAgent -p i "Done: network test finished" ;;
    @earsheard*)
      # The voice heard one app, the words name another. Case "@earsheard calendar": words say calculator (not
      # installed), the voice heard Calendar: Calendar must not open. Case "@earsheard clock": words say "cloak",
      # the voice heard Clock: Clock opens.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stop >/dev/null; sleep 4   # the last case's task ends first
      $A shell input keyevent KEYCODE_HOME; sleep 2; $A logcat -c
      if [ "${task#*calendar}" != "$task" ]; then w="Open the calculator app please"; ap=Calendar; else w="Open the cloak app please"; ap=Clock; fi
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd earsheard --es task "'$w'" --es app $ap >/dev/null
      for k in $(seq 1 30); do $A logcat -d -s PhoneAgent:I | grep -q "Done: " && break; sleep 2; done; sleep 2
      $A shell log -t PhoneAgent -p i "Done: ears test finished" ;;
    @screenon)
      # The phone must not lock while pilot listens or works, and must lock as usual once it's done (his ask, Jan 1).
      # A 15 s screen timeout; a task that runs about 30 s; the screen is checked at 20 s, then 25 s after the end.
      old=$($A shell settings get system screen_off_timeout | tr -d '\r')
      $A shell settings put system screen_off_timeout 15000
      oldstay=$($A shell settings get global stay_on_while_plugged_in | tr -d '\r')
      $A shell settings put global stay_on_while_plugged_in 0   # the test phone is kept awake while plugged in
      $A shell input keyevent KEYCODE_WAKEUP; $A shell input keyevent KEYCODE_HOME; sleep 2; $A logcat -c
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "'Open YouTube, search for piano music for studying, and tell me the titles of the first three videos'" >/dev/null
      sleep 20
      w1=$($A shell dumpsys power | grep -m1 "mWakefulness=" | tr -d '\r ')
      echo "during the task: $w1"
      $A shell log -t PhoneAgent -p i "TEST screen during the task: $w1"
      for i in $(seq 1 60); do $A logcat -d -s PhoneAgent:I | grep -q "Done: " && break; sleep 1; done
      sleep 25
      w2=$($A shell dumpsys power | grep -m1 "mWakefulness=" | tr -d '\r ')
      echo "25 s after the end: $w2"
      $A shell log -t PhoneAgent -p i "TEST screen after the task: $w2"
      # A stopped task lets go too.
      $A shell input keyevent KEYCODE_WAKEUP; sleep 1; $A shell wm dismiss-keyguard; sleep 1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "'Open Chrome and search for the weather in Bangalore'" >/dev/null
      sleep 5; $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stopuser >/dev/null
      sleep 25
      w3=$($A shell dumpsys power | grep -m1 "mWakefulness=" | tr -d '\r ')
      $A shell log -t PhoneAgent -p i "TEST screen after a stop: $w3"
      # Listening (tap to talk, nothing said) holds the screen too; a second tap lets go.
      $A shell input keyevent KEYCODE_WAKEUP; sleep 1; $A shell wm dismiss-keyguard; sleep 1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd tapdot >/dev/null
      sleep 20
      w4=$($A shell dumpsys power | grep -m1 "mWakefulness=" | tr -d '\r ')
      $A shell log -t PhoneAgent -p i "TEST screen while listening: $w4"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd tapdot >/dev/null
      sleep 25
      w5=$($A shell dumpsys power | grep -m1 "mWakefulness=" | tr -d '\r ')
      $A shell log -t PhoneAgent -p i "TEST screen after listening: $w5"
      $A shell settings put system screen_off_timeout "${old:-600000}"
      $A shell settings put global stay_on_while_plugged_in "${oldstay:-0}"
      $A shell input keyevent KEYCODE_WAKEUP; sleep 1; $A shell wm dismiss-keyguard
      $A shell log -t PhoneAgent -p i "Done: screen test finished" ;;
    @launch)
      # The ball appears with a happy move (his ask, Jan 1). It is hidden and shown again, filmed.
      $A shell input keyevent KEYCODE_HOME; sleep 2; $A logcat -c
      ( command adb shell 'exec screenrecord --bit-rate 4000000 --size 540x1200 --time-limit 8 /sdcard/launch.mp4' >/dev/null 2>&1 ) &
      LPID=$!; sleep 1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dot --es state off >/dev/null; sleep 1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dot --es state on >/dev/null
      wait $LPID 2>/dev/null; sleep 1
      $A pull /sdcard/launch.mp4 "$d/launch.mp4" >/dev/null 2>&1
      $A logcat -d -s PhoneAgent:I | grep "TEST face" | head
      $A shell log -t PhoneAgent -p i "Done: launch test finished" ;;
    @midclip)
      # The clip he asked for: Pilot acting before the sentence ends. A screen recording with the device time of its
      # start, the spoken words' times, and the app's own timing lines (epoch times), so the words can be drawn in.
      python3 ci/speech-timeline.py "hey pilot could you please open the clock app for me because i want to set an alarm for tomorrow morning at seven" 300 /tmp/m.pcm "$d/mid-words.json" >/dev/null
      $A push /tmp/m.pcm /data/local/tmp/m.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/m.pcm
      $A shell input keyevent KEYCODE_HOME; sleep 2
      $A logcat -c
      ( command adb shell 'date +%s.%N > /data/local/tmp/t0; exec screenrecord --bit-rate 4000000 --size 540x1200 --time-limit 75 /sdcard/mid.mp4' >/dev/null 2>&1 ) &
      MIDPID=$!; sleep 2
      # A tap (the greeting shows first), then the request runs to the end: the alarm is set for 7:00.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/m.pcm --ez tap true >/dev/null
      for i in $(seq 1 50); do sleep 1; $A logcat -d -s PhoneAgent:I | grep -q "Done: " && break; done
      sleep 4
      $A shell pkill -INT screenrecord >/dev/null 2>&1
      wait $MIDPID 2>/dev/null; sleep 2
      $A pull /sdcard/mid.mp4 "$d/mid.mp4" >/dev/null 2>&1; $A pull /data/local/tmp/t0 "$d/mid-t0.txt" >/dev/null 2>&1
      $A logcat -d -v epoch -s PhoneAgent:I > "$d/mid-logcat.txt"
      grep "TEST timing" "$d/mid-logcat.txt" | head -20
      python3 ci/trail.py "$d" > "$d/trail.txt" 2>&1; tail -1 "$d/trail.txt"
      $A shell log -t PhoneAgent -p i "Done: mid-sentence clip recorded" ;;
    @slowdrag|@slowdrag2|@slowdrag3)
      # For the clip he asked for: run with ANIM=8 (every animation 8 times slower) and RECORD=1; the recording,
      # sped up 8 times, shows the motion at about 60 frames a second. The finger and the voice go 8 times slower too.
      # Each drag: lift, drag across, let go, then the bubble grows back out of the ball and stays a while.
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      slow_drag() {   # $1 $2: where to let go
        local at cx cy k
        at=$(dot_at); cx=${at%,*}; cy=${at#*,}
        $A shell log -t PhoneAgent -p i "TEST slowmo drag to $1,$2"
        $A shell input motionevent DOWN $cx $cy; sleep 3
        for k in $(seq 1 20); do $A shell input motionevent MOVE $(( cx + ($1 - cx) * k / 20 )) $(( cy + ($2 - cy) * k / 20 )); sleep 0.15; done
        $A shell input motionevent UP $1 $2
        sleep 26   # the ball settles, the bubble grows back (8 times slower), and stays about 2 s
      }
      case "$task" in
        @slowdrag)
          # A note on the right side, dragged to the left; then the greeting, dragged back to the right.
          $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 3
          $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd note --es text "'i tuck away while you drag me.'" >/dev/null; sleep 8
          slow_drag $(( W / 4 )) $(( H * 35 / 100 ))
          tap_dot; sleep 10
          slow_drag $(( W * 3 / 4 )) $(( H * 55 / 100 )) ;;
        @slowdrag2)
          # During a request: the words stay in the bubble while the task runs, and come back after a drag.
          $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voice --es text "'open the clock and then show me the timer tab'" --el pace 1500 >/dev/null; sleep 9
          slow_drag $(( W / 4 )) $(( H * 45 / 100 ))
          sleep 10
          # A reply, dragged back to the right.
          $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd note --es text "'the clock is open.'" >/dev/null; sleep 6
          slow_drag $(( W * 3 / 4 )) $(( H * 40 / 100 )) ;;
        @slowdrag3)
          # A long sentence while it listens, then a tap to stop.
          $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voice --es text "'and then set a timer for ten minutes so i remember to take the bread out of the oven'" --el pace 1600 >/dev/null; sleep 34
          tap_dot; sleep 22 ;;
      esac
      $A logcat -d -s PhoneAgent:I | grep "TEST slowmo\|TEST bubble\|TEST talk frame" | tail -60
      $A shell log -t PhoneAgent -p i "Done: slow motion recorded" ;;
    @slowwelcome)
      # The welcome page from the start, 8 times slower (ANIM=8, RECORD=1). Last task: it clears the app's data.
      $A shell pm clear app.phoneagent >/dev/null; sleep 2
      $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 125
      $A exec-out screencap -p > "$d/shots/welcome-end.png"
      $A shell log -t PhoneAgent -p i "Done: slow welcome recorded" ;;
    @dotlook)
      # His ask after v0.9: just the ball, no circle around it, in every state, on light and dark screens.
      $A shell am start -a android.settings.SETTINGS >/dev/null; sleep 2
      for mode in no yes; do
        $A shell cmd uimode night $mode >/dev/null; sleep 3
        for look in idle listening working; do
          $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd facelook --es text $look >/dev/null; sleep 1.5
          $A exec-out screencap -p > "$d/shots/dot-$look-$( [ $mode = yes ] && echo dark || echo light ).png"
        done
      done
      $A shell cmd uimode night no >/dev/null
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd facelook --es text idle >/dev/null
      $A shell log -t PhoneAgent -p i "Done: dot look shots taken" ;;
    @facecost)
      # pilot's face: a picture of each look, a short clip, and what it costs another app while it scrolls.
      # Settings is scrolled with the dot off, resting, listening and working; Android's own frame timing for Settings,
      # the dot's own frames, and the CPU used by Pilot.
      $A shell am start -W -a android.settings.SETTINGS >/dev/null 2>&1; sleep 3
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      for look in off idle listening working; do
        if [ "$look" = off ]; then $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dot --es state off >/dev/null
        else $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd dot --es state on >/dev/null; sleep 2
             $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd facelook --es text $look >/dev/null; fi
        sleep 3; $A exec-out screencap -p > "$d/shots/face-$look.png"
        $A shell dumpsys gfxinfo com.android.settings reset >/dev/null 2>&1; $A shell dumpsys gfxinfo app.phoneagent reset >/dev/null 2>&1
        c0=$($A shell cat /proc/$($A shell pidof app.phoneagent | tr -d '\r')/stat 2>/dev/null | awk '{print $14+$15}')
        for i in 1 2 3 4 5 6; do $A shell input swipe $((W/2)) $((H*3/4)) $((W/2)) $((H/4)) 300; sleep .5; $A shell input swipe $((W/2)) $((H/4)) $((W/2)) $((H*3/4)) 300; sleep .5; done
        c1=$($A shell cat /proc/$($A shell pidof app.phoneagent | tr -d '\r')/stat 2>/dev/null | awk '{print $14+$15}')
        g=$($A shell dumpsys gfxinfo com.android.settings 2>/dev/null)
        tot=$(echo "$g" | grep -m1 'Total frames rendered' | grep -o '[0-9]*$'); jk=$(echo "$g" | grep -m1 'Janky frames' | grep -oE ': [0-9]+' | grep -o '[0-9]*'); p90=$(echo "$g" | grep -m1 '90th percentile' | grep -o '[0-9]*ms')
        own=$($A shell dumpsys gfxinfo app.phoneagent 2>/dev/null | grep -m1 'Total frames rendered' | grep -o '[0-9]*$')
        echo "TEST facecost $look: settings $tot frames, $jk janky, 90th $p90; pilot drew ${own:-0} frames; pilot cpu $(( (${c1:-0} - ${c0:-0}) * 10 )) ms in 12 s"
        $A shell log -t PhoneAgent -p i "TEST facecost $look: settings ${tot:-0} frames, ${jk:-0} janky, 90th ${p90:-?}, pilot drew ${own:-0} frames, pilot cpu $(( (${c1:-0} - ${c0:-0}) * 10 )) ms"
      done
      # A clip of the dot: listening, working, done, resting.
      $A shell am start -W -n app.phoneagent/.MainActivity >/dev/null 2>&1; $A shell input keyevent KEYCODE_HOME; sleep 2
      ( command adb shell screenrecord --time-limit 22 --size 720x1600 /sdcard/face.mp4 </dev/null >/dev/null 2>&1 ) &
      sleep 1
      for look in listening working done idle; do $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd facelook --es text $look >/dev/null; sleep 5; done
      sleep 2; $A pull /sdcard/face.mp4 "$d/face.mp4" >/dev/null 2>&1 || true
      command -v ffmpeg >/dev/null && [ -f "$d/face.mp4" ] && ffmpeg -loglevel error -i "$d/face.mp4" -vf fps=6,scale=360:-1 -q:v 4 "$d/shots/f%03d.jpg" || true
      $A shell log -t PhoneAgent -p i "Done: face cost test finished" ;;
    @frames\ *)
      # One tap-to-talk session with transcripts as the live transcriber sends them (revised as it goes), "|" a pause.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voiceframes --es text "$(printf '%q' "${task#@frames }")" --el pace 350 >/dev/null
      for k in $(seq 1 90); do sleep 2; $A logcat -d -s PhoneAgent:I | grep -q " Done: " && break; done
      sleep 2 ;;
    @assist)
      # The side button: the dot should start listening without a hold (the emulator has no mic, so it hears nothing).
      # With the side button on, as after its setup (the tour leaves the side question unanswered, so it's off there).
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd sideon >/dev/null
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd assist >/dev/null
      sleep 2; $A exec-out screencap -p > "$d/shots/assist.png"; sleep 7
      $A logcat -d -s PhoneAgent:I | grep -iE "voice|side button" ; $A shell log -t PhoneAgent -p i "Done: assist test finished" ;;
    @lockassist\ *)
      # The side button on a locked phone (PIN 1111): Pilot should listen over the lock screen, take the request,
      # show the unlock prompt when the task needs the phone, and carry on once it's unlocked.
      words="${task#@lockassist }"
      espeak-ng -v en-us -s 150 -w /tmp/v.wav "$words" && python3 ci/wav16k.py /tmp/v.wav /tmp/v.pcm
      $A push /tmp/v.pcm /data/local/tmp/v.pcm >/dev/null && $A shell chmod 644 /data/local/tmp/v.pcm
      $A shell cmd role add-role-holder android.app.role.ASSISTANT app.phoneagent >/dev/null 2>&1 || true
      $A shell locksettings set-pin 1111 >/dev/null 2>&1 || true
      $A shell input keyevent KEYCODE_SLEEP; sleep 2; $A shell input keyevent KEYCODE_WAKEUP; sleep 2
      echo "locked: $($A shell dumpsys window | grep -m1 -E 'mDreamingLockscreen|isStatusBarKeyguard|mShowingLockscreen|KeyguardShowing' )"
      $A shell am start -a android.intent.action.ASSIST >/dev/null 2>&1
      sleep 1; $A exec-out screencap -p > "$d/shots/lock-listening.png"
      # The emulator has no microphone, so the spoken request comes from a file through the same transcriber.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd engine --es value gemini >/dev/null
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd voicefile --es path /data/local/tmp/v.pcm >/dev/null
      for i in $(seq 1 60); do $A logcat -d -s PhoneAgent:I | grep -q 'Waiting for the phone to be unlocked' && break; sleep 1; done
      sleep 2; $A exec-out screencap -p > "$d/shots/lock-unlock-prompt.png"
      $A shell input text 1111; $A shell input keyevent KEYCODE_ENTER
      sleep 2; $A shell locksettings clear --old 1111 >/dev/null 2>&1 || true ;;
    @screens)
      # The app's own screens after real use: home (usage left, what Pilot knows) and settings.
      $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 4; shot 11-home-after-tasks
      sleep 12; shot 12-home-what-i-know
      $A logcat -d -s PhoneAgent:I | grep "Memory summary" | tail -3
      tap_text "Settings"; sleep 2; shot 13-settings
      $A shell input keyevent KEYCODE_BACK; sleep 1; $A shell input keyevent KEYCODE_HOME; sleep 1
      $A shell log -t PhoneAgent -p i "Done: app screens captured" ;;
    @memhome)
      # What Pilot knows, on the home screen: notes as the agent keeps them, summed up in short points.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd memwrite --es file user.md --es text "'- Mom is saved as Ammi in contacts | - Prefers aisle seats on flights | - Works from home on Fridays | - Usual cab: Uber Go'" >/dev/null
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd memwrite --es file swiggy --es text "'- Usual order: masala dosa | - Search box is at the top of the home tab'" >/dev/null
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd setupdone >/dev/null
      # A fresh activity, so it opens on home now that setup is done (the one from the start of the run is still on setup).
      sleep 1; $A shell am start -n app.phoneagent/.MainActivity -f 0x10008000 >/dev/null
      for k in $(seq 1 30); do sleep 1; $A logcat -d -s PhoneAgent:I | grep -q "Memory summary:" && break; done
      sleep 2; $A exec-out screencap -p > "$d/shots/home-what-i-know.png"
      $A shell input keyevent KEYCODE_HOME
      $A shell log -t PhoneAgent -p i "Done: home memory test finished" ;;
    @sideoff)
      # Settings: turning the side button off takes "talk to pilot" away, and the side button no longer calls Pilot.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd setupdone >/dev/null
      $A shell am start -n app.phoneagent/.MainActivity -f 0x10008000 >/dev/null; sleep 3
      tap_text "Settings"; sleep 2; $A exec-out screencap -p > "$d/shots/settings-on.png"
      tap_text "side button"; sleep 2; $A exec-out screencap -p > "$d/shots/settings-off.png"
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd talkentry >/dev/null; sleep 1
      $A shell input keyevent KEYCODE_BACK; $A shell input keyevent KEYCODE_HOME; sleep 1
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd assist >/dev/null; sleep 4
      $A shell log -t PhoneAgent -p i "Done: side button off test finished" ;;
    @openapp)
      # Names people say ("Google Chrome") should open the app labelled "Chrome".
      for appn in "Google Chrome" "Google Clock" "Google Messages" "Settings"; do
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd openapp --es text "'$appn'" >/dev/null; sleep 3
        $A shell input keyevent KEYCODE_HOME; sleep 1
      done
      $A shell log -t PhoneAgent -p i "Done: open_app names checked" ;;
    @memdump)
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd memdump >/dev/null
      sleep 2; $A shell log -t PhoneAgent -p i "Done: memory dumped" ;;
    @selftap)
      # Pilot's own tap lands where its dot is: the dot must not take it (it would stop a task); the app gets it.
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd selftap >/dev/null; sleep 8
      $A shell log -t PhoneAgent -p i "Done: self tap checked" ;;
    @dragtalk)
      # Tap to talk, drag the dot while it listens (listening carries on), then hold it in place: holding only
      # lifts the dot to drag, it never starts listening again or stops it.
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      sleep 3; tap_dot; sleep 2
      at=$(dot_at); cx=${at%,*}; cy=${at#*,}; [ -z "$at" ] && { cx=$((W-40)); cy=$((H*62/100)); }
      $A shell input swipe $cx $cy $cx $((cy - H / 8)) 600; sleep 2
      mark=$($A logcat -d -s PhoneAgent:I | grep -c "Voice: listening")
      at=$(dot_at); [ -n "$at" ] && { cx=${at%,*}; cy=${at#*,}; }
      $A shell input swipe $cx $cy $cx $cy 1500; sleep 2
      if [ "$($A logcat -d -s PhoneAgent:I | grep -c "Voice: listening")" -eq "$mark" ] && ! $A logcat -d -s PhoneAgent:I | grep -q "tap to talk off"; then
        $A shell log -t PhoneAgent -p i "TEST hold only drags, listening carried on"
      else $A shell log -t PhoneAgent -p i "TEST hold changed listening"; fi
      tap_dot; sleep 3; $A shell log -t PhoneAgent -p i "Done: drag during tap to talk checked" ;;
    @hold\ *)
      # Press and hold the voice dot for real (the emulator has no microphone, so this tests the touch and the recognizer).
      read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
      D=$($A shell wm density | sed 's/.*: //' | tail -1); px=$(( 76 * D / 160 ))
      cx=$(( W - px / 2 + 4 * D / 160 )); cy=$(( H * 62 / 100 ))
      echo "Holding the dot at $cx,$cy for ${task#@hold } ms"
      $A shell input swipe $cx $cy $cx $cy "${task#@hold }"
      sleep 6; $A logcat -d -s PhoneAgent:I | grep -iE "voice|said|didn" ; $A shell log -t PhoneAgent -p i "Done: hold test finished" ;;
    *)
      [ $guide = 1 ] && $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd guide --es state on >/dev/null
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "$(printf '%q' "$task")" >/dev/null ;;
  esac
  result=""; answered=0; taps=0
  while :; do
    sleep 2
    log=$($A logcat -d -s PhoneAgent:I)
    line=$(echo "$log" | grep -m1 ' Done: ' || true)
    if [ -n "$line" ]; then result="${line#*Done: }"; break; fi
    if [ -n "$midq" ] && [ $midsent = 0 ] && echo "$log" | grep -q ' Step 1:'; then
      $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd reply --es text "$(printf '%q' "$midq")" >/dev/null
      midsent=1; echo "said during the task: $midq"
    fi
    # Answer the agent's question once it shows in the chat.
    if [ -n "$answer" ] && [ $answered = 0 ] && echo "$log" | grep -q ' Question: '; then
      sleep 2; $A exec-out screencap -p > "$d/shots/question.png"
      if [ "$amode" = "@tapask" ]; then
        # Tap the dot while the question shows: it should listen for the answer, not stop the task.
        tap_dot; sleep 2
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd reply --es text "$(printf '%q' "$answer")" >/dev/null
      elif [ "$amode" = "@typed" ]; then
        $A shell input tap $(echo "$log" | grep 'TEST chat input at' | tail -1 | sed 's/.*input at //') 2>/dev/null || true
        sleep 1; $A shell input text "$(echo "$answer" | sed 's/ /%s/g')"; sleep 1; $A exec-out screencap -p > "$d/shots/typed.png"
        $A shell input keyevent KEYCODE_ENTER
      else
        $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd reply --es text "$(printf '%q' "$answer")" >/dev/null
      fi
      answered=1; echo "answered: $answer ($amode)"
    fi
    # Guide mode: tap where the agent points, like a person following the circle.
    if [ $guide = 1 ]; then
      g=$(echo "$log" | grep -c 'GUIDE_AT' || true)
      if [ "$g" -gt "$taps" ]; then
        taps=$g; sleep 1.5; $A exec-out screencap -p > "$d/shots/guide-$taps.png"
        if [ $taps = 1 ]; then
          # Scroll a little first, like a person looking around: Pilot should keep the circle on its target, with no new AI call.
          read -r W H < <($A shell wm size | sed 's/.*: //; s/x/ /')
          $A shell input swipe $((W/2)) $((H*6/10)) $((W/2)) $((H*5/10)) 400; sleep 2.5
          $A exec-out screencap -p > "$d/shots/guide-1-after-scroll.png"
          log=$($A logcat -d -s PhoneAgent:I)
        fi
        xy=$(echo "$log" | grep -E 'GUIDE_(AT|MOVED)' | tail -1 | sed -E 's/.*GUIDE_(AT|MOVED) //'); echo "guide: tapping $xy"; $A shell input tap $xy
      fi
    fi
    if [ $(( $(date +%s) - start )) -gt 420 ]; then
      result="TIMEOUT"; $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd stop >/dev/null; sleep 8; break
    fi
  done
  [ $guide = 1 ] && $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd guide --es state off >/dev/null
  sleep 4
  touch "$d/.done"; wait $shotpid 2>/dev/null
  case "$task" in @voice\ *)
    sleep 2; $A pull /sdcard/voice.mp4 "$d/voice.mp4" >/dev/null 2>&1 && command -v ffmpeg >/dev/null &&
      ffmpeg -loglevel error -i "$d/voice.mp4" -vf fps=3,scale=360:-1 "$d/shots/v%03d.jpg" &&
      { [ -n "$KEEP_VIDEO" ] || rm -f "$d/voice.mp4"; } ;;
  esac
  secs=$(( $(date +%s) - start ))
  rec_stop
  $A logcat -d -s PhoneAgent:I > "$d/app-log.txt"
  $A logcat -d '*:W' > "$d/warnings.txt"
  # Frame timing of Pilot's own windows (dot, bubble, island) during this task.
  $A shell dumpsys gfxinfo app.phoneagent 2>/dev/null | grep -E "Total frames rendered|Janky frames|50th percentile|90th percentile|99th percentile" | head -5 > "$d/frames.txt" || true
  echo "$secs s | $result" > "$d/result.txt"
  echo "Result ($secs s): $result"
  steps=$(grep -c ' Step [0-9]*:' "$d/app-log.txt")
  # Seconds per step, from the app's own timestamps (logcat time of each Step line).
  grep -E ' Step [0-9]+:| Done: |Voice: |TEST |You said|Timing|Question|answered|Guide|Early|Holding|Finish check|Memory|Continuing' "$d/app-log.txt" | cut -c7-18,50- | cut -c1-140 > "$d/timeline.txt" || true
  printf '%s\t%s\t%s\t%s\n' "$n" "$steps" "$secs" "$result" >> "$OUT/summary.tsv"
  verdict=$(check_task "$d/app-log.txt" "$expect" "$result")
  printf '%s\t%s\t%s\n' "$n" "$verdict" "$(cat "$d/task.txt")" >> "$OUT/checks.tsv"
  echo "Check: $verdict"
  echo "--- app log ---"; sed 's/^[^:]*: //' "$d/app-log.txt" | cut -c1-400
done
# Accounts (sign-up): the tasks above ran signed in (the tour's "continue with email" is an anonymous test account).
# Home shows the account's credits; settings has the account rows; sign out goes back to welcome, and signing in
# again works.
if [ -z "${SKIP_TOUR:-}" ]; then
  TA="$OUT/account"; mkdir -p "$TA"; $A logcat -c
  $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 8; $A exec-out screencap -p > "$TA/1-home.png"
  tap_text "settings"; sleep 3; $A exec-out screencap -p > "$TA/2-settings.png"
  $A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $A exec-out cat /sdcard/ui.xml > "$TA/settings-ui.xml" 2>/dev/null
  tap_text "sign out"; sleep 6; $A exec-out screencap -p > "$TA/3-after-sign-out.png"
  # Signed out: a task (as from the dot or side button) is refused, and the dot is gone.
  $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "Open the Clock app" >/dev/null; sleep 4
  $A shell input keyevent KEYCODE_HOME; sleep 2; $A exec-out screencap -p > "$TA/3b-home-screen-signed-out.png"
  $A shell am start -n app.phoneagent/.MainActivity >/dev/null; sleep 3
  sleep 12; tap_text "continue with email"; sleep 8; $A exec-out screencap -p > "$TA/4-signed-in-again.png"
  $A logcat -d -s PhoneAgent:I > "$TA/app-log.txt"
  echo "--- account log ---"; grep -E "TEST (sign|credits|setup step)|Sign" "$TA/app-log.txt" | cut -c1-200
fi
$A logcat -d > "$OUT/full-logcat.txt"
{ [ -n "${MODEL:-}" ] || [ -n "${DUMP:-}" ]; } && $A pull /sdcard/Android/data/app.phoneagent/files/steps "$OUT/steps" >/dev/null 2>&1 || true
# Shrink screenshots so the results branch stays small.
command -v convert >/dev/null || sudo apt-get install -y -qq imagemagick >/dev/null
for f in "$OUT"/*/shots/*.png "$OUT"/tour/*.png "$OUT"/account/*.png; do [ -f "$f" ] && convert "$f" -resize 360x -quality 60 "${f%.png}.jpg" && rm "$f"; done
cat "$OUT/summary.tsv"
# The dot must be on screen whenever the bubble is: count any moment it wasn't, across every task.
{ echo "bubble without dot: $(cat "$OUT"/*/app-log.txt | grep -c 'TEST bubble shown without the dot')";
  grep -ho 'TEST overlays hidden for [0-9]* ms' "$OUT"/*/app-log.txt | awk '{n++; s+=$5; if($5>m)m=$5} END{printf "overlays hidden per screenshot: avg %d ms, max %d ms, %d times\n", n?s/n:0, m, n}'; } | tee "$OUT/dot-check.txt"
# Checks across the whole run: the tutorial shows after a real setup, and the dot is never hidden for long.
{ if [ -f "$OUT/upgrade.txt" ]; then grep -q "update over the published version: PASS" "$OUT/upgrade.txt" && echo -e "upd\tPASS\tinstalls over the published version" || echo -e "upd\tFAIL\tinstalls over the published version"; fi
  if [ -z "${SKIP_TOUR:-}" ]; then
    if grep -q "Tutorial: showing\|Tutorial: asked whether to set up the side button" "$T/app-log.txt" "$OUT"/1/app-log.txt 2>/dev/null; then echo -e "tour\tPASS\ttutorial after setup"; else echo -e "tour\tFAIL: no tutorial after setup\ttutorial after setup"; fi
  fi
  if [ -f ci-out/release-check.txt ] || [ -f "$OUT/../release-check.txt" ]; then
    rc=$(cat ci-out/release-check.txt "$OUT/../release-check.txt" 2>/dev/null | grep -v ": 0$" | grep -c "mentions")
    [ "$rc" = 0 ] && echo -e "apk\tPASS\trelease APK has no test hooks, phone recognizer, own-key path or task recipes" || echo -e "apk\tFAIL: $rc found\trelease APK has no test hooks, phone recognizer, own-key path or task recipes"
  fi
  o=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST bubble over the dot')
  [ "$o" = 0 ] && echo -e "over\tPASS\tbubble never covers the dot" || echo -e "over\tFAIL: $o times\tbubble never covers the dot"
  fw=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -o 'Voice: first words after [0-9]*' | grep -o '[0-9]*$' | sort -n)
  if [ -n "$fw" ]; then
    n=$(echo "$fw" | wc -l); med=$(echo "$fw" | sed -n "$(( (n + 1) / 2 ))p"); warmn=$(cat "$OUT"/*/app-log.txt | grep -c 'using the warm connection')
    [ "$med" -lt 1500 ] && echo -e "words\tPASS\tfirst words show within 1.5 s of speaking, v0.6.2 took 1.7 to 2.3 s (median ${med} ms over ${n}, warm connection ${warmn} times)" || echo -e "words\tFAIL: median ${med} ms\tfirst words show within 1.5 s of speaking (warm connection ${warmn} times)"
  fi
  # v0.7.3: setup order (restricted settings, screen access, microphone, then Pilot says hi and offers the side button).
  if [ -f "$T/app-log.txt" ]; then
    order=$(grep -o 'TEST setup step: [A-Za-z]*' "$T/app-log.txt" | sed 's/.*: //' | awk '!s[$0]++' | tr '\n' ' ')
    case "$order" in "Welcome Restricted Access Shortcut Mic "*) echo -e "order\tPASS: $order\tsetup order: restricted settings, screen access, the shortcut, microphone";;
      *) echo -e "order\tFAIL: $order\tsetup order: restricted settings, screen access, the shortcut, microphone";; esac
    grep -q "TEST setup: shortcut set (keys)" "$T/app-log.txt" && echo -e "shortcut\tPASS\tthe shortcut step sees the volume-keys shortcut set and moves on by itself" || echo -e "shortcut\tFAIL\tthe shortcut step sees the volume-keys shortcut set and moves on by itself"
    grep -q "Tutorial: asked whether to set up the side button" "$T/app-log.txt" && echo -e "hi\tPASS\tafter setup the dot says hi and offers to set up the side button" || echo -e "hi\tFAIL\tafter setup the dot says hi and offers to set up the side button"
  fi
  # Accounts: sign-in on welcome, free credits counted on the account, account rows in settings, sign out, sign in again.
  if [ -z "${SKIP_TOUR:-}" ]; then
    if grep -q "FATAL EXCEPTION" "$OUT/full-logcat.txt" 2>/dev/null && grep -A3 "FATAL EXCEPTION" "$OUT/full-logcat.txt" | grep -q "app.phoneagent"; then echo -e "google\tFAIL: the app crashed\tcontinue with google doesn't crash, and points to email when it can't finish"
    else echo -e "google\tPASS: $(grep -o 'Sign in failed: [A-Za-z]*' "$T/app-log.txt" | head -1 || true)\tcontinue with google doesn't crash, and points to email when it can't finish"; fi
    grep -q "TEST signed in: test" "$T/app-log.txt" && echo -e "signin\tPASS\tcontinue with email signs in (the test build's anonymous account)" || echo -e "signin\tFAIL\tcontinue with email signs in (the test build's anonymous account)"
    # The account the tasks ran on: its last credits line before sign out (signing in again makes a fresh test account).
    cu=$(sed '/TEST signed out/q' "$OUT/account/app-log.txt" 2>/dev/null | grep -o 'TEST credits: used [0-9]* of [0-9]*' | tail -1)
    un=$(echo "$cu" | awk '{print $4}')
    [ -n "$un" ] && [ "$un" -gt 0 ] && echo -e "credits\tPASS: ${cu#TEST credits: }\tthe account gets free credits and its tasks spend them" || echo -e "credits\tFAIL: ${cu:-no credits line}\tthe account gets free credits and its tasks spend them"
    grep -q 'text="sign out"' "$OUT/account/settings-ui.xml" 2>/dev/null && grep -q 'signed in with test' "$OUT/account/settings-ui.xml" && echo -e "rows\tPASS\tsettings shows the account and sign out" || echo -e "rows\tFAIL\tsettings shows the account and sign out"
    if grep -q "TEST signed out" "$OUT/account/app-log.txt" 2>/dev/null && sed -n '/TEST signed out/,$p' "$OUT/account/app-log.txt" | grep -q "TEST setup step: Welcome"; then echo -e "signout\tPASS\tsign out goes back to the sign-in buttons on welcome"; else echo -e "signout\tFAIL\tsign out goes back to the sign-in buttons on welcome"; fi
    grep -q "TEST task refused: not signed in" "$OUT/account/app-log.txt" 2>/dev/null && ! sed -n '/TEST signed out/,/TEST signed in/p' "$OUT/account/app-log.txt" | grep -q " Step 1:" && echo -e "locked\tPASS\tsigned out, Pilot runs no task" || echo -e "locked\tFAIL\tsigned out, Pilot runs no task"
    sed -n '/TEST signed out/,$p' "$OUT/account/app-log.txt" 2>/dev/null | grep -q "TEST signed in: test" && echo -e "again\tPASS\tsigning in again after sign out works" || echo -e "again\tFAIL\tsigning in again after sign out works"
  fi
  vn=$(grep -o 'versionName = "[^"]*"' app/build.gradle.kts | cut -d'"' -f2); bv=$(grep -o 'VERSION = "[^"]*"' app/src/main/java/app/phoneagent/BuildInfo.java | cut -d'"' -f2)
  [ "$vn" = "$bv" ] && echo -e "ver\tPASS: $vn\tsettings shows the app's own version" || echo -e "ver\tFAIL: app $vn, settings $bv\tsettings shows the app's own version"
  # v0.7.3: no capital letters in anything Pilot shows (bubble, pill, the words in the bubble).
  caps=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -hoE 'TEST (bubble text|island says|talk frame [0-9]+ lines, [0-9]+ of [0-9]+ wide): .*' | sed -E 's/^TEST (bubble text|island says|talk frame [0-9]+ lines, [0-9]+ of [0-9]+ wide): //' | grep '[A-Z]')
  shownn=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -cE 'TEST (bubble text|island says|talk frame)')
  [ -z "$caps" ] && echo -e "lower\tPASS: $shownn texts, none with a capital\tno capital letters in the bubble or the pill" || echo -e "lower\tFAIL: $(echo "$caps" | head -3 | tr '\n' '|')\tno capital letters in the bubble or the pill"
  # After v0.9 (his ask): the bubble fits its words, and while they speak it only grows, in width and in lines.
  fw=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -cE 'TEST talk frame [0-9]+ lines, [0-9]+ of')
  sh=0; for f in "$OUT"/*/app-log.txt; do sh=$((sh + $(grep -oE 'TEST talk frame [0-9]+ lines, [0-9]+ of|TEST bubble shows [a-z]+|TEST talk frame fits|TEST talk frame new turn' "$f" | awk '/shows|fits|new turn/{p=0; q=0; next} {n=$4; w=$6; if (p && (n<p || w<q)) c++; p=n; q=w} END{print c+0}'))); done
  [ "$fw" -gt 0 ] && { [ "$sh" = 0 ] && echo -e "shrink\tPASS: $fw updates\tbubble only grows while you speak" || echo -e "shrink\tFAIL: $sh times\tbubble only grows while you speak"; }
  wide=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -oE 'TEST talk frame 1 lines, [0-9]+ of [0-9]+ wide: .{1,12}$' | awk '$6 < $8' | wc -l)
  [ "$fw" -gt 0 ] && { [ "$wide" -gt 0 ] && echo -e "hug\tPASS: $wide short ones narrower than the full width\tbubble fits short words" || echo -e "hug\tFAIL\tbubble fits short words"; }
  # After v0.9: the words in the bubble keep up with the speech through the whole sentence, not only the first word.
  for tf in "$OUT"/*/trail.txt; do [ -s "$tf" ] || continue
    wt=$(grep -o 'worst trail ms: [0-9]*' "$tf" | grep -o '[0-9]*$'); [ -n "$wt" ] || continue
    [ "$wt" -le 2000 ] && echo -e "trail\tPASS: worst $wt ms\tthe bubble's words trail the speech by at most 2 s" || echo -e "trail\tFAIL: worst $wt ms\tthe bubble's words trail the speech by at most 2 s"
  done
  # The words never run past the bubble's edge once it has grown.
  cut=$(cat "$OUT"/*/app-log.txt "$OUT"/*/mid-logcat.txt 2>/dev/null | grep -c 'TEST bubble layout .* CUT$'); lay=$(cat "$OUT"/*/app-log.txt "$OUT"/*/mid-logcat.txt 2>/dev/null | grep -c 'TEST bubble layout ')
  [ "$lay" -gt 0 ] && { [ "$cut" = 0 ] && echo -e "cut\tPASS: $lay layouts\tthe words always fit inside the bubble" || echo -e "cut\tFAIL: $cut of $lay layouts\tthe words always fit inside the bubble"; }
  # After v0.9 (his photo): a bubble that shows always has words in it you can read.
  nw=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST bubble shows no words'); rw=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST bubble words readable')
  [ "$((nw + rw))" -gt 0 ] && { [ "$nw" = 0 ] && echo -e "words\tPASS: $rw checks\tthe bubble is never empty" || echo -e "words\tFAIL: $nw times ($(cat "$OUT"/*/app-log.txt | grep -o 'TEST bubble shows no words ([a-z]*)' | sort | uniq -c | tr '\n' ' '))\tthe bubble is never empty"; }
  # Animation smoothness: frames of the bubble growing (voice tasks), the drag, and the island, from Android's own timing.
  for kind in "voicefile:bubble and island while talking" "drag:bubble hiding and coming back on drag"; do
    k="${kind%%:*}"; label="${kind#*:}"; tot=0; jank=0; p90=""
    for t in "$OUT"/*/task.txt; do
      grep -q "^@$k" "$t" 2>/dev/null || continue
      f="$(dirname "$t")/frames.txt"; [ -s "$f" ] || continue
      tot=$((tot + $(grep -m1 'Total frames' "$f" | grep -o '[0-9]*$'))); jank=$((jank + $(grep -m1 'Janky frames' "$f" | grep -oE ': [0-9]+' | grep -o '[0-9]*')))
      p90="$p90 $(grep -m1 '90th' "$f" | grep -oE '[0-9]+ms')"
    done
    if [ "$tot" -gt 0 ]; then
      pct=$(( jank * 100 / tot ))
      [ "$pct" -le 20 ] && echo -e "frames-$k\tPASS\t$label: $tot frames, $pct% slower than 16 ms (90th percentile:$p90, emulator without a GPU)" \
        || echo -e "frames-$k\tFAIL: $pct% slow\t$label: $tot frames (90th percentile:$p90, emulator without a GPU)"
    fi
  done
  j=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST bubble edge jumped')
  [ "$j" = 0 ] && echo -e "grow\tPASS\tbubble grows smoothly as words come (no sideways jumps)" || echo -e "grow\tFAIL: $j times\tbubble grows smoothly as words come (no sideways jumps)"
  a=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST bubble shown without the dot')
  [ "$a" = 0 ] && echo -e "dot\tPASS\tbubble never shows without the dot" || echo -e "dot\tFAIL: $a times\tbubble never shows without the dot"
  # v0.7.1: Pilot's windows are left alone during its own taps (each window update blinked on a Galaxy), and the
  # bubble never goes away while a task runs.
  ga=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c "TEST gesture left Pilot's windows alone"); gc=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep "TEST gesture changed Pilot's windows" | grep -vc "near the dot")
  [ "$ga" -gt 0 ] && [ "$gc" = 0 ] && echo -e "still\tPASS: $ga taps and swipes, none touched Pilot's windows\tPilot's windows stay still during its taps" || { [ "$ga$gc" != "00" ] && echo -e "still\tFAIL: $gc of $((ga + gc)) taps changed Pilot's windows\tPilot's windows stay still during its taps"; }
  bw=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST bubble went away during a task')
  [ "$bw" = 0 ] && echo -e "stay\tPASS\tbubble stays up for the whole task" || echo -e "stay\tFAIL: $bw times\tbubble stays up for the whole task"
  g=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST gesture with the dot hidden')
  [ "$g" = 0 ] && echo -e "gest\tPASS\tdot stays on screen during taps and swipes" || echo -e "gest\tFAIL: $g times\tdot stays on screen during taps and swipes"
  # The dot is hidden only while the screenshot is taken: it must be back within 0.5 s of it (the screenshot itself
  # takes 0.5 to 3 s on the emulator, much less on a phone, so the total hidden time is reported, not gated).
  # Gate: at least 90% back within 0.5 s and none later than 2 s (the emulator's main thread sometimes stalls).
  hs=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -o 'TEST overlays back [0-9]* ms after the screenshot' | awk '{print $4}' | sort -n)
  hn=$(echo "$hs" | grep -c .); hl=$(echo "$hs" | awk '$1>500' | wc -l); hm=$(echo "$hs" | tail -1); hmed=$(echo "$hs" | awk '{a[NR]=$1} END{print a[int((NR+1)/2)]}')
  ws=$(cat "$OUT"/*/app-log.txt 2>/dev/null | grep -c 'TEST screenshot from [0-9]* app windows')
  if [ "$hn" = 0 ] && [ "$ws" -gt 0 ]; then echo -e "hide\tPASS: never hidden, $ws screenshots taken from the apps' own windows\tPilot stays on screen during screenshots"
  elif [ "$hn" -gt 0 ] && [ $((hl * 100)) -le $((hn * 10)) ] && [ "${hm:-0}" -le 2000 ]; then echo -e "hide\tPASS: median ${hmed} ms, ${hl} of ${hn} over 0.5 s, max ${hm} ms\tdot back right after each screenshot"
  else echo -e "hide\tFAIL: median ${hmed} ms, ${hl} of ${hn} over 0.5 s, max ${hm} ms\tdot back right after each screenshot"; fi
} >> "$OUT/checks.tsv"
# What each ears session was sent (test sound only), so a deaf session can be replayed against the server.
$A pull /sdcard/Android/data/app.phoneagent/files/ears "$OUT/ears" >/dev/null 2>&1 || true
echo "=== Checks"; cat "$OUT/checks.tsv"
fails=$(grep -c $'\tFAIL' "$OUT/checks.tsv")
echo "$fails failed" | tee "$OUT/verdict.txt"
[ "${GATE:-1}" = 1 ] && [ "$fails" -gt 0 ] && exit 1
exit 0
