#!/bin/bash
# The emulator workflow's one entry point: reads ci/run.env and runs the suite, a speed comparison or the demo.
set -u
MODE=suite; [ -f ci/run.env ] && . ci/run.env
echo "mode: $MODE"
case "$MODE" in
  speed)
    # Same emulator, same tasks: published, this build, this build, published (ABBA), so a warming or slowing
    # emulator favours neither. The published version is the one on the download page.
    export SKIP_TOUR=1 GATE=0 TASKS=${SPEED_TASKS:-ci/speed-tasks.txt}
    run() { adb uninstall app.phoneagent >/dev/null 2>&1 || true; OUT="$PWD/ci-out/$1" APK="$2" bash ci/run-tests.sh; }
    [ -f ci/previous.apk ] && mv ci/previous.apk ci/prev.apk
    # The published APK is a release build with no test hooks; a test build of the earlier version can stand in.
    [ -n "${PREV_APK:-}" ] && [ -f "$PREV_APK" ] && cp "$PREV_APK" ci/prev.apk
    run a-published ci/prev.apk
    run b-new ci/PhoneAgent.apk
    run c-new ci/PhoneAgent.apk
    run d-published ci/prev.apk
    for v in a-published b-new c-new d-published; do echo "== $v"; cat "ci-out/$v/summary.tsv" 2>/dev/null; done | tee ci-out/ab.txt
    python3 - <<'PY' | tee -a ci-out/ab.txt
import os
def load(v):
    p=f"ci-out/{v}/summary.tsv"
    return [l.rstrip("\n").split("\t") for l in open(p)] if os.path.exists(p) else []
for name, runs in (("published", ["a-published", "d-published"]), ("new", ["b-new", "c-new"])):
    secs=[int(r[2]) for v in runs for r in load(v) if len(r) > 2 and r[2].isdigit()]
    steps=[int(r[1]) for v in runs for r in load(v) if len(r) > 1 and r[1].isdigit()]
    if secs: print(f"{name}: avg {sum(secs)/len(secs):.0f} s per task, {sum(steps)/len(steps):.1f} steps ({len(secs)} task runs)")
PY
    ;;
  models)
    # Tap AI test: the same 12 typed tasks on each model in MODELS (the server lets test phones pick), one after another.
    export SKIP_TOUR=1 GATE=0 TASKS=ci/model-tasks.txt
    i=0
    for m in ${MODELS//,/ }; do
      i=$((i+1)); adb uninstall app.phoneagent >/dev/null 2>&1 || true
      MODEL="$m" OUT="$PWD/ci-out/m$i" APK=ci/PhoneAgent.apk bash ci/run-tests.sh
      echo "$m" > "ci-out/m$i/model-name.txt"
    done
    python3 ci/model-summary.py ci-out | tee ci-out/models.txt
    ;;
  demo)
    RECORD=1 TASKS=ci/demo-tasks.txt GATE=0 bash ci/run-tests.sh
    bash ci/make-demo.sh || true ;;
  *)
    bash ci/run-tests.sh ;;
esac
