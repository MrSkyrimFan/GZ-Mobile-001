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

adb logcat -c
run_phase seed
log="$receipts/g04-stage-log.txt"
adb logcat -d -v raw -s GzGifStageProcess:I '*:S' | tr -d "\r" > "$log"
read -r seed_pid stage_sha < <(sed -nE 's/^seed pid=([1-9][0-9]*) sha=([a-f0-9]{64}) awaitingDestination=true$/\1 \2/p' "$log")
[[ "$seed_pid" =~ ^[1-9][0-9]*$ && "$stage_sha" =~ ^[a-f0-9]{64}$ ]]

app_pid() {
  adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }'
}

adb shell am start -S -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$main" \
  | tr -d '\r' | tee "$receipts/g04-stage-host.txt"
grep -Fxq 'Status: ok' "$receipts/g04-stage-host.txt"
grep -Fxq -e "Activity: $app_id/.MainActivity" -e "Activity: $main" "$receipts/g04-stage-host.txt"
before="$(app_pid)"
[[ "$before" =~ ^[1-9][0-9]*$ && "$before" != "$seed_pid" ]]
adb shell am force-stop "$app_id"
for ((attempt = 0; attempt < 20; attempt++)); do
  after="$(app_pid)"
  [[ -z "$after" ]] && break
  sleep .25
done
[[ -z "$after" ]]
printf 'package=%s seed=%s before=%s after=absent sha=%s\n' "$app_id" "$seed_pid" "$before" "$stage_sha" \
  | tee "$receipts/g04-stage-pid-chain.txt"

run_phase reopen
adb logcat -d -v raw -s GzGifStageProcess:I '*:S' | tr -d "\r" > "$log"
reopen_pid="$(sed -nE "s/^reopen seedPid=$seed_pid pid=([1-9][0-9]*) sha=$stage_sha sameBytes=true originalSources=true$/\1/p" "$log")"
[[ "$reopen_pid" =~ ^[1-9][0-9]*$ && "$reopen_pid" != "$before" && "$reopen_pid" != "$seed_pid" ]]
printf 'reopen=%s sha=%s sameBytes=true\n' "$reopen_pid" "$stage_sha" >> "$receipts/g04-stage-pid-chain.txt"
