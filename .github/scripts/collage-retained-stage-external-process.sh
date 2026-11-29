#!/usr/bin/env bash
set -euo pipefail
receipt=collage-retained-stage-external-process
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '960b5df0df88b11618aaa9b756796392e92db9ef' "$receipt/application-commit.txt"
grep -Fx 'b238f37ecf4bc675920d33ef47a8d0208801f48c' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*StagedImageExportTest' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*.xml "$receipt/"
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$test_apk" | tee "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
adb install -r "$apk"
adb install -r "$test_apk"
adb shell pm clear "$app_id" | grep -Fx Success
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
case_name='com.greenezone.gzphotoeditor.AndroidExportRecoveryTest#retainedCollageStageRetriesWithEveryOriginalByteAfterProviderFailureAndRecreation'
run_phase() {
  local phase="$1"
  timeout 240s adb shell am instrument -w -r -e class "$case_name" -e collageStagePhase "$phase" "$runner" \
    | tee "$receipt/$phase-test.txt"
  grep -Fx 'OK (1 test)' "$receipt/$phase-test.txt"
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/$phase-test.txt"
}
adb logcat -c
run_phase seed
adb exec-out run-as "$app_id" cat files/collage-stage-process-v1.json > "$receipt/seed-receipt.json"
read -r seed_pid stage_key stage_sha < <(python3 - "$receipt/seed-receipt.json" <<'PY'
from pathlib import Path
import json, re, sys
record = json.loads(Path(sys.argv[1]).read_text("utf-8"))
assert isinstance(record["seedPid"], int) and record["seedPid"] > 0
assert re.fullmatch(r"[a-f0-9-]{36}", record["stageKey"])
assert re.fullmatch(r"[a-f0-9]{64}", record["stageSha"])
print(record["seedPid"], record["stageKey"], record["stageSha"])
PY
)
adb exec-out run-as "$app_id" cat "files/pending-collage-stages/$stage_key/image" \
  | sha256sum | tee "$receipt/initial-stage-sha256.txt"
grep -F "$stage_sha" "$receipt/initial-stage-sha256.txt"
adb shell am start -W -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" | tee "$receipt/host-start.txt"
grep -F 'Status: ok' "$receipt/host-start.txt"
live_pid="$(adb shell pidof "$app_id" | tr -d '\r')"
[[ "$live_pid" =~ ^[0-9]+$ ]]
printf 'seedPid=%s observedHostPid=%s\n' "$seed_pid" "$live_pid" | tee "$receipt/stopped-host.txt"
adb shell am force-stop "$app_id"
after="$(adb shell pidof "$app_id" | tr -d '\r' || true)"
[[ -z "$after" ]]
printf 'externalForceStop=true pidAfter=<empty>\n' | tee -a "$receipt/stopped-host.txt"
adb exec-out run-as "$app_id" cat "files/pending-collage-stages/$stage_key/image" \
  | sha256sum | tee "$receipt/retained-stage-sha256.txt"
cmp "$receipt/initial-stage-sha256.txt" "$receipt/retained-stage-sha256.txt"
run_phase resume
adb logcat -d -s GzCollageStageProcess:I > "$receipt/process-output.txt"
grep -F "seed pid=$seed_pid " "$receipt/process-output.txt"
grep -E 'resume pid=[0-9]+' "$receipt/process-output.txt" | grep -F "seedPid=$seed_pid stageSha=$stage_sha freshPicker=true independentlyVerified=true cleanup=true"
resume_pid="$(sed -nE 's/.*resume pid=([0-9]+).*/\1/p' "$receipt/process-output.txt")"
[[ "$resume_pid" =~ ^[0-9]+$ && "$resume_pid" != "$seed_pid" && "$resume_pid" != "$live_pid" ]]
