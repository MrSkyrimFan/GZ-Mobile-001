#!/usr/bin/env bash
set -euo pipefail

api=$1
app_apk=$2
test_apk=$3
receipts=$4
selector_file=$5
[[ "$api" == 29 || "$api" == 35 ]]
mkdir -p "$receipts"
durable_guest=false
if [[ "$api" == 35 ]]; then durable_guest=true; fi
mounted_status=0
bash .github/scripts/android-shard-runner.sh --methods "$selector_file" --receipts "$receipts" \
    --with-recovery false --durable-guest "$durable_guest" --apk "$app_apk" --test-apk "$test_apk" \
    || mounted_status=$?
printf '%s\n' "$mounted_status" > "$receipts/close-mounted-launcher-exit.txt"

aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
apk_id() { "$aapt" dump badging "$1" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p"; }
app_id=$(apk_id "$app_apk")
test_id=$(apk_id "$test_apk")
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]]
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
selector='com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest#verifyNativeRecovery'
adb_call() { timeout 15s adb "$@"; }
app_pid() {
    adb_call shell ps -A -o PID,NAME | tr -d '\r' |
        awk -v package="$app_id" '$2 == package { print $1 }'
}
capture_process_log() {
    adb_call logcat -d -v brief -s GzR12Process:I '*:S' > "$receipts/close-process-logcat.txt"
}

adb_call shell pm path "$test_id" | grep -F 'package:'
adb_call shell pm clear "$app_id" | tr -d '\r' | grep -Fx Success
before_seed=$(app_pid)
[[ -z "$before_seed" ]]
timeout 145s adb shell am instrument -w -r -e class "$selector" \
    -e u1ProcessPhase r12-after-close-seed "$runner" \
    > "$receipts/close-seed.instrumentation.txt" 2>&1 &
seed_launcher=$!
trap 'if kill -0 "$seed_launcher" 2>/dev/null; then kill "$seed_launcher" 2>/dev/null || true; fi' EXIT

held=''
for ((second=0; second<90; second+=2)); do
    if capture_process_log; then
        held=$(sed -nE 's/^.*(close-before-receipt phase=held pid=[0-9]+ job=[0-9a-f-]+ output=[0-9a-f-]+ attempt=[0-9a-f-]+).*$/\1/p' \
            "$receipts/close-process-logcat.txt")
        if [[ -n "$held" ]]; then break; fi
    fi
    kill -0 "$seed_launcher"
    sleep 2
done
held_pattern='^close-before-receipt phase=held pid=([0-9]+) job=([0-9a-f-]+) output=([0-9a-f-]+) attempt=([0-9a-f-]+)$'
[[ "$held" =~ $held_pattern ]]
before_pid=${BASH_REMATCH[1]}
job_id=${BASH_REMATCH[2]}
attempt_id=${BASH_REMATCH[4]}
printf '%s\n' "$held" > "$receipts/close-held.txt"
grep -F 'INSTRUMENTATION_STATUS: test=verifyNativeRecovery' "$receipts/close-seed.instrumentation.txt"
kill -0 "$seed_launcher"
actual_pid=$(app_pid)
[[ "$actual_pid" == "$before_pid" ]]
adb_call shell am force-stop "$app_id"
after_pid=$(app_pid)
[[ -z "$after_pid" ]]
printf 'package=%s before=%s after=absent\n' "$app_id" "$before_pid" > "$receipts/close-stop.txt"
for ((second=0; second<20; second++)); do
    if ! kill -0 "$seed_launcher" 2>/dev/null; then break; fi
    sleep 1
done
if kill -0 "$seed_launcher" 2>/dev/null; then exit 1; fi
seed_status=0
wait "$seed_launcher" || seed_status=$?
printf '%s\n' "$seed_status" > "$receipts/close-seed-launcher-exit.txt"
if grep -F 'OK (1 test)' "$receipts/close-seed.instrumentation.txt"; then exit 1; fi
trap - EXIT

reopen_status=0
timeout 120s adb shell am instrument -w -r -e class "$selector" \
    -e u1ProcessPhase r12-after-close-reopen "$runner" \
    > "$receipts/close-reopen.instrumentation.txt" 2>&1 || reopen_status=$?
printf '%s\n' "$reopen_status" > "$receipts/close-reopen-launcher-exit.txt"
capture_process_log
[[ "$reopen_status" == 0 ]]
grep -F 'INSTRUMENTATION_STATUS: test=verifyNativeRecovery' "$receipts/close-reopen.instrumentation.txt"
grep -F 'OK (1 test)' "$receipts/close-reopen.instrumentation.txt"
tr -d '\r' < "$receipts/close-reopen.instrumentation.txt" | grep -Fx 'INSTRUMENTATION_CODE: -1'
reopened=$(grep -F "close-before-receipt phase=reopen originPid=$before_pid " "$receipts/close-process-logcat.txt")
read_pattern='recoveredPid=([0-9]+) job=([0-9a-f-]+) sameAttempt=([0-9a-f-]+) grants=0 creates=0 writes=0 readbacks=1$'
[[ "$reopened" =~ $read_pattern ]]
[[ "$before_pid" != "${BASH_REMATCH[1]}" && "$job_id" == "${BASH_REMATCH[2]}" &&
    "$attempt_id" == "${BASH_REMATCH[3]}" ]]
printf '%s\n' "$reopened" > "$receipts/close-reopened.txt"
printf '0\n' > "$receipts/close-process-proof.txt"
[[ "$mounted_status" == 0 ]]
