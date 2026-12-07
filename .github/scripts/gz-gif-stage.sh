#!/usr/bin/env bash
set -euo pipefail

receipts="${1:?Expected Android receipts directory}"
apk="${2:?Expected exact app APK}"
test_apk="${3:?Expected exact instrumentation APK}"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
package_from_apk() {
  "$aapt" dump badging "$1" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p"
}
app_id="$(package_from_apk "$apk")"
test_id="$(package_from_apk "$test_apk")"
[[ "$app_id" =~ ^com\.greenezone\.gzphotoeditor\.phonetest\.v[0-9]+$ && "$test_id" == "$app_id.test" ]]
main="$app_id/com.greenezone.gzphotoeditor.MainActivity"
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
test_method='com.greenezone.gzphotoeditor.AndroidGifExportRecoveryTest#acknowledgedEncodedPreviewReopensBeforeChoosingADestination'

run_phase() {
  local phase="$1"
  timeout 180s adb shell -T am instrument -w -r -e class "$test_method" -e gzGifStagePhase "$phase" "$runner" \
    | tee "$receipts/g04-stage-$phase.txt"
  grep -Fx "OK (1 test)" <(tr -d "\r" < "$receipts/g04-stage-$phase.txt")
  grep -Fx "INSTRUMENTATION_CODE: -1" <(tr -d "\r" < "$receipts/g04-stage-$phase.txt")
}

app_pid() {
  adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }'
}

# Stop a live process with an acknowledged request and no complete GIF stage.
adb logcat -c
timeout 100s adb shell -T am instrument -w -r -e class "$test_method" \
  -e gzGifStagePhase seed-unfinished "$runner" > "$receipts/g04-unfinished-seed.txt" 2>&1 &
seed_command=$!
unfinished_log="$receipts/g04-unfinished-log.txt"
seed_row=""
for ((attempt = 0; attempt < 140; attempt++)); do
  adb logcat -d -v raw -s GzGifStageProcess:I '*:S' | tr -d '\r' > "$unfinished_log"
  seed_row="$(sed -nE 's/^unfinished-seed pid=([1-9][0-9]*) request=([a-f0-9-]{36}) stageAbsent=true$/\1 \2/p' "$unfinished_log")"
  [[ -n "$seed_row" ]] && break
  kill -0 "$seed_command" 2>/dev/null || break
  sleep .25
done
if [[ -z "$seed_row" ]]; then
  cat "$receipts/g04-unfinished-seed.txt"
  exit 1
fi
read -r live_pid request <<< "$seed_row"
[[ "$live_pid" == "$(app_pid)" ]]
adb shell am force-stop "$app_id"
for ((attempt = 0; attempt < 20; attempt++)); do
  after="$(app_pid)"
  [[ -z "$after" ]] && break
  sleep .25
done
[[ -z "$after" ]]
# Instrumentation exits because the host stopped it before its test can finish.
wait "$seed_command" || true
if grep -Fq 'OK (1 test)' <(tr -d '\r' < "$receipts/g04-unfinished-seed.txt"); then
  exit 1
fi
printf 'package=%s stopped=%s after=absent request=%s stageAbsent=true\n' "$app_id" "$live_pid" "$request" \
  | tee "$receipts/g04-unfinished-pids.txt"
run_phase reopen-unfinished
adb logcat -d -v raw -s GzGifStageProcess:I '*:S' | tr -d '\r' > "$unfinished_log"
resumed="$(sed -nE "s/^unfinished-reopen seedPid=$live_pid pid=([1-9][0-9]*) request=$request sha=([a-f0-9]{64}) sameBytes=true originalSources=true$/\1 \2/p" "$unfinished_log")"
read -r resumed_pid resumed_sha <<< "$resumed"
[[ "$resumed_pid" =~ ^[1-9][0-9]*$ && "$resumed_pid" != "$live_pid" && "$resumed_sha" =~ ^[a-f0-9]{64}$ ]]
printf 'reopen=%s request=%s sha=%s sameBytes=true originalSources=true\n' "$resumed_pid" "$request" "$resumed_sha" \
  >> "$receipts/g04-unfinished-pids.txt"
