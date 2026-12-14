#!/usr/bin/env bash
set -euo pipefail

fail() {
    printf 'Regular held-gesture proof: %s\n' "$*" >&2
    exit 1
}

[[ $# == 3 ]] || fail 'usage: android-regular-held.sh APP_ID TEST_ID RECEIPTS_DIR'
app_id=$1
test_id=$2
receipts_root=$3
serial=emulator-5554
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v29 && "$test_id" == "$app_id.test" ]] ||
    fail 'the exact signed GZ v29 test app and instrumentation IDs are required'
[[ -n "$receipts_root" ]] || fail 'a receipts directory is required'
[[ -z "${ANDROID_SERIAL:-}" || "${ANDROID_SERIAL:-}" == "$serial" ]] ||
    fail 'ANDROID_SERIAL does not point to the pinned test emulator'
expected_head=${GITHUB_SHA:-}
[[ "$expected_head" =~ ^[0-9a-f]{40}$ ]] || fail 'GITHUB_SHA must identify the checked-out wrapper'
checkout_head=$(git rev-parse --verify HEAD)
[[ "$checkout_head" == "$expected_head" ]] || fail 'the checked-out wrapper differs from GITHUB_SHA'

mkdir -p -- "$receipts_root"
receipts="$receipts_root/regular-held"
mkdir -- "$receipts" || fail 'the run needs an unused regular-held receipts directory'
printf '%s\n' "$checkout_head" > "$receipts/checkout.txt"

runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
test_class='com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest'
test_method=verifyNativeRecovery
selector="$test_class#$test_method"
receipt_path=files/regular-held-gesture-receipt.json
seed_raw="$receipts/seed.instrumentation.txt"
reopen_raw="$receipts/reopen.instrumentation.txt"
logcat="$receipts/process-logcat.txt"

adb_call() {
    timeout 15s adb -s "$serial" "$@"
}

app_pid() {
    adb_call shell ps -A -o PID,NAME | tr -d '\r' |
        awk -v package="$app_id" '$2 == package { print $1 }'
}

capture_process_log() {
    adb_call logcat -d -v brief -s GzR12Process:I '*:S' > "$1"
}

line_count() {
    awk -v expected="$1" '{ sub(/\r$/, ""); if ($0 == expected) count++ } END { print count+0 }' "$2"
}

[[ "$(adb_call get-state | tr -d '\r')" == device ]] || fail 'the pinned emulator is not connected'
[[ "$(adb_call shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || fail 'the serial is not an emulator'
[[ "$(adb_call emu avd name | tr -d '\r')" == $'test\nOK' ]] || fail 'the expected test AVD is required'
[[ "$(adb_call shell am get-current-user | tr -d '\r')" == 0 ]] || fail 'the test AVD must be on user 0'
api=$(adb_call shell getprop ro.build.version.sdk | tr -d '\r')
[[ "$api" == 29 || "$api" == 35 ]] || fail 'only the Android 10 and Android 15 test tiers are admitted'
adb_call shell pm path --user 0 "$app_id" | tr -d '\r' > "$receipts/app-package.txt"
adb_call shell pm path --user 0 "$test_id" | tr -d '\r' > "$receipts/test-package.txt"
grep -Eq '^package:/[^[:space:]]+\.apk$' "$receipts/app-package.txt" ||
    fail 'the signed GZ test app was not preinstalled'
grep -Eq '^package:/[^[:space:]]+\.apk$' "$receipts/test-package.txt" ||
    fail 'the signed GZ instrumentation was not preinstalled'
adb_call shell pm list instrumentation "$app_id" | tr -d '\r' > "$receipts/instrumentation.txt"
[[ "$(line_count "instrumentation:$runner (target=$app_id)" "$receipts/instrumentation.txt")" == 1 ]] ||
    fail 'the runner does not uniquely target the installed GZ test app'
before_seed=$(app_pid)
[[ -z "$before_seed" ]] || fail 'the app process must be absent before the seed'
adb_call shell run-as "$app_id" test '!' -e "$receipt_path" || fail 'the seed receipt already exists or cannot be checked'
capture_process_log "$receipts/preseed-logcat.txt"
if grep -Eq 'regular-gesture-(held|reopen)' "$receipts/preseed-logcat.txt"; then
    fail 'the emulator already carries a held-gesture marker'
fi
printf 'serial=%s api=%s user=0 app=%s test=%s beforeSeed=absent\n' "$serial" "$api" "$app_id" "$test_id" \
    > "$receipts/target.txt"

timeout 145s adb -s "$serial" shell am instrument --user 0 -w -r -e class "$selector" \
    -e u1ProcessPhase regular-held-gesture-seed "$runner" > "$seed_raw" 2>&1 &
seed_launcher=$!
record_seed_exit() {
    seed_status=0
    wait "$seed_launcher" || seed_status=$?
    printf '%s\n' "$seed_status" > "$receipts/seed-launcher-exit.txt"
}
cleanup_seed_launcher() {
    if kill -0 "$seed_launcher" 2>/dev/null; then kill "$seed_launcher" 2>/dev/null || true; fi
    record_seed_exit
}
trap cleanup_seed_launcher EXIT

held=''
deadline=$((SECONDS + 90))
while (( SECONDS < deadline )); do
    capture_process_log "$logcat"
    mapfile -t held_lines < <(grep -F 'regular-gesture-held' "$logcat" || true)
    (( ${#held_lines[@]} <= 1 )) || fail 'the held marker is ambiguous'
    if (( ${#held_lines[@]} == 1 )); then
        held=${held_lines[0]}
        break
    fi
    kill -0 "$seed_launcher" 2>/dev/null || fail 'the seed exited before reaching the held gesture'
    sleep 1
done
held_pattern='^I/GzR12Process\([[:space:]]*([1-9][0-9]*)\): regular-gesture-held pid=([1-9][0-9]*) generation=([1-9][0-9]*) contrast=([0-9]+\.[0-9]+) committedContrast=0\.0 pointerUp=false$'
[[ "$held" =~ $held_pattern ]] || fail 'the unique held marker is missing or malformed'
logger_pid=${BASH_REMATCH[1]}
seed_pid=${BASH_REMATCH[2]}
generation=${BASH_REMATCH[3]}
held_contrast=${BASH_REMATCH[4]}
[[ "$logger_pid" == "$seed_pid" ]] || fail 'the held marker did not come from its recorded PID'
printf '%s\n' "$held" > "$receipts/held.txt"
[[ "$(line_count "INSTRUMENTATION_STATUS: class=$test_class" "$seed_raw")" == 1 &&
   "$(line_count "INSTRUMENTATION_STATUS: test=$test_method" "$seed_raw")" == 1 &&
   "$(line_count 'INSTRUMENTATION_STATUS_CODE: 1' "$seed_raw")" == 1 ]] ||
    fail 'the exact seed selector did not start once'

adb_call shell run-as "$app_id" cat "$receipt_path" > "$receipts/seed-receipt.json"
python3 - "$receipts/seed-receipt.json" "$app_id" "$seed_pid" "$generation" "$held_contrast" <<'PY'
import json
import re
import sys

path, package, seed_pid, generation, held_contrast = sys.argv[1:]
with open(path, encoding="utf-8") as stream:
    data = json.load(stream)

def require(condition, message):
    if not condition:
        raise SystemExit("Regular held-gesture seed receipt: " + message)

require(data["phase"] == "contrast-held", "wrong phase")
require(type(data["seedPid"]) is int and data["seedPid"] == int(seed_pid), "wrong seed PID")
require(type(data["catalogRevision"]) is int and data["catalogRevision"] > 0,
        "invalid catalog revision")
active = data["active"]
require(isinstance(active["id"], str) and bool(active["id"]) and
        type(active["revision"]) is int and active["revision"] == int(generation), "wrong active reference")
require(re.fullmatch(r"[a-f0-9]{64}", data["fingerprint"]) and
        re.fullmatch(r"[a-f0-9]{64}", data["sourceSha"]), "invalid document or source digest")
require(data["sourceUri"].startswith(f"content://{package}.hdrmerge/"), "wrong original provider")
contrast = data["heldContrast"]
require(type(contrast) in (int, float) and .35 <= contrast <= 1.0 and
        abs(contrast - float(held_contrast)) <= .000001, "marker and receipt disagree on the live value")
PY

kill -0 "$seed_launcher" 2>/dev/null || fail 'the seed exited before the stop'
actual_pid=$(app_pid)
[[ "$actual_pid" == "$seed_pid" ]] || fail 'the live app PID differs from the held seed PID'
stop_status=0
adb_call shell am force-stop --user 0 "$app_id" > "$receipts/force-stop.txt" 2>&1 || stop_status=$?
printf '%s\n' "$stop_status" > "$receipts/force-stop-exit.txt"
[[ "$stop_status" == 0 ]] || fail 'force-stop failed'
after_stop=$(app_pid)
[[ -z "$after_stop" ]] || fail 'the app process remains after force-stop'
printf 'package=%s before=%s after=absent generation=%s\n' "$app_id" "$actual_pid" "$generation" \
    > "$receipts/stop.txt"

deadline=$((SECONDS + 20))
while kill -0 "$seed_launcher" 2>/dev/null && (( SECONDS < deadline )); do sleep 1; done
if kill -0 "$seed_launcher" 2>/dev/null; then
    fail 'the seed launcher did not terminate after the exact process stop'
fi
record_seed_exit
trap - EXIT
[[ "$seed_status" == 0 || "$seed_status" == 1 ]] || fail 'the seed launcher timed out or lost transport'
[[ "$(line_count 'INSTRUMENTATION_CODE: 0' "$seed_raw")" == 1 &&
   "$(line_count 'INSTRUMENTATION_STATUS_CODE: 1' "$seed_raw")" == 1 &&
   "$(grep -c '^INSTRUMENTATION_STATUS_CODE:' "$seed_raw" || true)" == 1 &&
   "$(grep -c '^INSTRUMENTATION_CODE:' "$seed_raw" || true)" == 1 ]] ||
    fail 'the seed did not end as a canceled, unfinished instrumentation method'
if grep -Eq '^OK \(|FAILURES!!!|did not stop the live held-gesture seed' "$seed_raw"; then
    fail 'the seed completed or failed as an ordinary test instead of being stopped'
fi
printf 'instrumentation=canceled status=0 completedMethods=0\n' > "$receipts/seed-disposition.txt"

reopen_status=0
timeout 120s adb -s "$serial" shell am instrument --user 0 -w -r -e class "$selector" \
    -e u1ProcessPhase regular-held-gesture-reopen "$runner" > "$reopen_raw" 2>&1 || reopen_status=$?
printf '%s\n' "$reopen_status" > "$receipts/reopen-launcher-exit.txt"
capture_process_log "$logcat"
[[ "$reopen_status" == 0 ]] || fail 'the reopen launcher did not succeed'
[[ "$(line_count "INSTRUMENTATION_STATUS: class=$test_class" "$reopen_raw")" == 2 &&
   "$(line_count "INSTRUMENTATION_STATUS: test=$test_method" "$reopen_raw")" == 2 &&
   "$(line_count 'INSTRUMENTATION_STATUS_CODE: 1' "$reopen_raw")" == 1 &&
   "$(line_count 'INSTRUMENTATION_STATUS_CODE: 0' "$reopen_raw")" == 1 &&
   "$(grep -c '^INSTRUMENTATION_STATUS_CODE:' "$reopen_raw" || true)" == 2 &&
   "$(line_count 'OK (1 test)' "$reopen_raw")" == 1 &&
   "$(line_count 'INSTRUMENTATION_CODE: -1' "$reopen_raw")" == 1 &&
   "$(grep -c '^INSTRUMENTATION_CODE:' "$reopen_raw" || true)" == 1 ]] ||
    fail 'the raw reopen result did not prove exactly one successful method'

mapfile -t final_held_lines < <(grep -F 'regular-gesture-held' "$logcat" || true)
mapfile -t reopen_lines < <(grep -F 'regular-gesture-reopen' "$logcat" || true)
[[ "${#final_held_lines[@]}" == 1 && "${final_held_lines[0]}" == "$held" &&
   "${#reopen_lines[@]}" == 1 ]] || fail 'the held/reopen markers are missing or ambiguous'
reopened=${reopen_lines[0]}
reopen_pattern='^I/GzR12Process\([[:space:]]*([1-9][0-9]*)\): regular-gesture-reopen seedPid=([1-9][0-9]*) pid=([1-9][0-9]*) heldContrast=([0-9]+\.[0-9]+) committedContrastRestored=true pixelsRetained=true freshContrast=-[0-9]+\.[0-9]+ oneUndo=true$'
[[ "$reopened" =~ $reopen_pattern ]] || fail 'the reopen proof marker is malformed'
[[ "${BASH_REMATCH[2]}" == "$seed_pid" && "${BASH_REMATCH[3]}" != "$seed_pid" &&
   "${BASH_REMATCH[1]}" == "${BASH_REMATCH[3]}" && "${BASH_REMATCH[4]}" == "$held_contrast" ]] ||
    fail 'the reopened PID or held value does not reconcile with the stop receipt'
printf '%s\n' "$reopened" > "$receipts/reopened.txt"
printf '0\n' > "$receipts/process-proof.txt"
