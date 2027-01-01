#!/bin/bash
# Runs the whole-task voice test on the emulator for each model in AGENT_MODELS, then GPT-Live with TAP_MODEL.
set -u
set -a; . ci/models/agent.env; set +a
mkdir -p results
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0; adb shell settings put global animator_duration_scale 0
adb shell pm grant com.google.android.apps.messaging android.permission.SEND_SMS >/dev/null 2>&1 || true
# first-run screens of Chrome and Clock out of the way
adb shell am set-debug-app --persistent com.android.chrome >/dev/null 2>&1 || true
adb shell 'echo "chrome --disable-fre --no-default-browser-check --no-first-run" > /data/local/tmp/chrome-command-line'
for m in ${AGENT_MODELS//,/ }; do KIND=gemini MODEL=$m node ci/models/agent.mjs >> results/tasks.jsonl 2>> results/errors.txt; done
if [ -n "${GPT_MODEL:-}" ]; then KIND=gptlive node ci/models/agent.mjs >> results/tasks.jsonl 2>> results/errors.txt; fi
python3 ci/models/task-summary.py results/tasks.jsonl | tee results/summary.txt
