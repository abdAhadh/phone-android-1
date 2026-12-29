#!/bin/bash
# Walks everything a new user sees, from first open, and saves a full-size PNG of each screen in order,
# with captions in captions.txt. Runs inside the emulator job.
set -u
OUT="$PWD/ci-out/screens"; mkdir -p "$OUT"
adb() { command adb "$@" </dev/null; }
A=adb
$A wait-for-device
$A install -r ci/PhoneAgent.apk >/dev/null
$A shell appops set app.phoneagent SYSTEM_ALERT_WINDOW allow || true
n=0
shot() {   # shot "caption"
  if $A shell dumpsys window | grep -q "Application Not Responding"; then $A shell input keyevent KEYCODE_ENTER; sleep 1; fi
  n=$((n+1)); f=$(printf '%02d' $n)
  $A exec-out screencap -p > "$OUT/$f.png" 2>/dev/null
  echo "$f | $1 | $($A shell dumpsys window | grep -m1 mCurrentFocus | sed 's/^ *//')" >> "$OUT/captions.txt"
  echo "screen $f: $1"
}
tap_text() {
  $A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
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
hit = next((b for t, b in nodes if t == want), None) or next((b for t, b in nodes if want in t), None)
if hit:
    x1, y1, x2, y2 = map(int, hit.groups()); print((x1 + x2) // 2, (y1 + y2) // 2)
PY
)
  if [ -n "$xy" ]; then echo "tap '$1' at $xy"; $A shell input tap $xy; else echo "tap '$1': not found"; fi
}
T() { $A shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver "$@" >/dev/null; }
app() { $A shell am start -n app.phoneagent/.MainActivity >/dev/null; }

$A shell pm revoke app.phoneagent android.permission.RECORD_AUDIO || true
app; sleep 10; shot "Welcome: what Phone Agent does, one button to start"
tap_text "Get started"; sleep 3; shot "Step 1 of 4: turn on screen access"
tap_text "Open settings"; sleep 14; shot "Android's settings page that Open settings opens"
$A shell input keyevent KEYCODE_BACK; sleep 1; app; sleep 3
shot "Step 1, came back without turning it on: the problem shows on the same screen"
tap_text "Switch was greyed out"; sleep 2; shot "Step 1, switch greyed out: how to allow restricted settings"
$A shell input keyevent KEYCODE_BACK; sleep 1; app; sleep 1
$A shell settings put secure enabled_accessibility_services app.phoneagent/app.phoneagent.AgentService
$A shell settings put secure accessibility_enabled 1
sleep 0.5; shot "Step 1 done: screen access is on (moves on by itself)"
sleep 4; shot "Step 2 of 4: allow the microphone"
tap_text "Allow microphone"; sleep 3; shot "Android's microphone question"
tap_text "don"; sleep 3; shot "Step 2, microphone refused: the problem shows on the same screen"
$A shell pm grant app.phoneagent android.permission.RECORD_AUDIO; sleep 4
shot "Step 2 fixed: the app noticed by itself"
sleep 3; shot "Step 3 of 4: start Pilot from the side button"
tap_text "Skip for now"; sleep 3; shot "Step 4 of 4: tap the dot and talk"
tap_text "Finish setup"; sleep 3; shot "Home: ready, with today's usage"
tap_text "Settings"; sleep 2; shot "Settings"
$A shell input swipe 540 1800 540 600 400; sleep 1; shot "Settings, lower part"
$A shell input keyevent KEYCODE_BACK; sleep 1
$A shell input keyevent KEYCODE_HOME; sleep 3; shot "The dot on the phone's home screen"
T --es cmd confirm --es answer ask
# Live words while holding the dot (a typed-in transcript, played at speaking pace), then the task runs.
T --el pace 450 --es cmd voice --es text "'Set an alarm for 7 AM'"
sleep 1.6; shot "Holding the dot: words appear as you speak"
sleep 2.5; shot "Let go: the task starts"
sleep 3; shot "Working: the status pill shows each step"
for i in $(seq 1 40); do $A logcat -d -s PhoneAgent:I | grep -q "Done:" && break; sleep 1; done
sleep 1; shot "Done: the result shows in the pill"
$A shell input keyevent KEYCODE_HOME; sleep 10
$A logcat -c
T --es cmd run --es task "'Send a text message to 5554 saying hello'"
for i in $(seq 1 120); do $A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $A exec-out cat /sdcard/ui.xml 2>/dev/null | grep -q "Allow this step" && break; sleep 2; done
sleep 1; shot "Before sending, paying or deleting: it asks first"
tap_text "don"; sleep 4; shot "After Don't allow"
$A shell input keyevent KEYCODE_HOME; sleep 10
T --es cmd run --es task "'Open Chrome and search for the weather in Bangalore'"
sleep 7; shot "Working on a longer task"
T --es cmd stopuser; sleep 0.3; shot "Tapped the dot: Stopped shows at once"
sleep 6; app; sleep 3; shot "Home after a few tasks: recent tasks and the last result"
