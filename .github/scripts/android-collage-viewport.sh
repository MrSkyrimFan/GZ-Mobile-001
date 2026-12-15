#!/usr/bin/env bash
set -euo pipefail

fail() {
    printf 'Collage viewport proof: %s\n' "$*" >&2
    exit 1
}

[[ $# == 3 ]] || fail 'usage: android-collage-viewport.sh APP_ID TEST_ID RECEIPTS_DIR'
app_id=$1
test_id=$2
receipts_root=$3
serial=emulator-5554
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v29 && "$test_id" == "$app_id.test" ]] ||
    fail 'the exact signed GZ v29 test app and instrumentation IDs are required'
[[ -n "$receipts_root" ]] || fail 'a receipts directory is required'
[[ "${ANDROID_SERIAL:-$serial}" == "$serial" ]] || fail 'ANDROID_SERIAL points away from the test emulator'
expected_head=${GITHUB_SHA:-}
[[ "$expected_head" =~ ^[0-9a-f]{40}$ ]] || fail 'GITHUB_SHA must identify the checked-out wrapper'
checkout_head=$(git rev-parse --verify HEAD)
[[ "$checkout_head" == "$expected_head" ]] || fail 'the checked-out wrapper differs from GITHUB_SHA'
cmp -s "$receipts_root/collage-viewport-install.txt" <(printf '0\n') || fail 'the signed installer has not passed'

receipts="$receipts_root/collage-viewport"
mkdir -- "$receipts" || fail 'this run needs an unused Collage viewport receipts directory'
printf '%s\n' "$checkout_head" > "$receipts/checkout.txt"
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
test_class='com.greenezone.gzphotoeditor.AndroidCollageChildCheckpointTest'
test_method=unfinishedTileRestoresItsOwnEditHistoryBeforeAnyParentApply
selector="$test_class#$test_method"
cmp -s "$receipts_root/methods.csv" <(printf '%s\n' "$selector") || fail 'the install selected a different method'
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
    adb_call logcat -d -v brief -s GzCollageChildProcess:I '*:S' > "$1"
}

line_count() {
    awk -v expected="$1" '{ sub(/\r$/, ""); if ($0 == expected) count++ } END { print count+0 }' "$2"
}

[[ "$(adb_call get-state | tr -d '\r')" == device ]] || fail 'the pinned emulator is not connected'
[[ "$(adb_call shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || fail 'the serial is not an emulator'
[[ "$(adb_call emu avd name | tr -d '\r')" == $'test\nOK' ]] || fail 'the expected test AVD is required'
[[ "$(adb_call shell cmd activity get-current-user | tr -d '\r')" == 0 ]] || fail 'the test AVD must be on user 0'
api=$(adb_call shell getprop ro.build.version.sdk | tr -d '\r')
[[ "$api" == "${GZ_SHARD_API:?Set the expected Android tier}" && ( "$api" == 29 || "$api" == 35 ) ]] ||
    fail 'the pinned target is not the assigned Android test tier'
adb_call shell pm path --user 0 "$app_id" | tr -d '\r' > "$receipts/app-package.txt"
adb_call shell pm path --user 0 "$test_id" | tr -d '\r' > "$receipts/test-package.txt"
grep -Eq '^package:/[^[:space:]]+\.apk$' "$receipts/app-package.txt" || fail 'the signed app was not installed'
grep -Eq '^package:/[^[:space:]]+\.apk$' "$receipts/test-package.txt" || fail 'the signed instrumentation was not installed'
adb_call shell pm list instrumentation "$app_id" | tr -d '\r' > "$receipts/instrumentation.txt"
[[ "$(line_count "instrumentation:$runner (target=$app_id)" "$receipts/instrumentation.txt")" == 1 ]] ||
    fail 'the runner does not uniquely target the signed GZ test app'
before_seed=$(app_pid)
[[ -z "$before_seed" ]] || fail 'the app process must be absent before the seed'
capture_process_log "$receipts/preseed-logcat.txt"
if grep -Eq 'viewport-(seed-ready|reopened)' "$receipts/preseed-logcat.txt"; then
    fail 'the emulator already carries a Collage viewport marker'
fi
printf 'serial=%s api=%s user=0 app=%s test=%s beforeSeed=absent\n' "$serial" "$api" "$app_id" "$test_id" \
    > "$receipts/target.txt"

timeout 260s adb -s "$serial" shell am instrument --user 0 -w -r -e class "$selector" \
    -e gzCollageChildPhase viewport-seed "$runner" > "$seed_raw" 2>&1 &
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

seed_marker=''
deadline=$((SECONDS + 180))
while (( SECONDS < deadline )); do
    capture_process_log "$logcat"
    mapfile -t seed_lines < <(grep -F 'viewport-seed-ready' "$logcat" || true)
    (( ${#seed_lines[@]} <= 1 )) || fail 'the viewport seed-ready marker is ambiguous'
    if (( ${#seed_lines[@]} == 1 )); then
        seed_marker=${seed_lines[0]}
        break
    fi
    kill -0 "$seed_launcher" 2>/dev/null || fail 'the exact seed exited before reaching the acknowledged viewport'
    sleep 1
done
digest='[0-9a-f]{64}'
identity_pattern="root=$digest resumed=absent completed=absent child=$digest named=$digest original=$digest viewport=$digest"
seed_pattern="^I/GzCollageChildProcess\\([[:space:]]*([1-9][0-9]*)\\): viewport-seed-ready pid=([1-9][0-9]*) ($identity_pattern)$"
[[ "$seed_marker" =~ $seed_pattern ]] || fail 'the unique viewport seed-ready marker is missing or malformed'
logger_pid=${BASH_REMATCH[1]}
seed_pid=${BASH_REMATCH[2]}
seed_identity=${BASH_REMATCH[3]}
[[ "$logger_pid" == "$seed_pid" ]] || fail 'the viewport seed marker came from a different PID'
printf '%s\n' "$seed_marker" > "$receipts/seed-ready.txt"
if grep -Fq 'viewport-reopened' "$logcat"; then
    fail 'the log already carries a viewport reopen marker before the force-stop'
fi

[[ "$(line_count "INSTRUMENTATION_STATUS: class=$test_class" "$seed_raw")" == 1 &&
   "$(line_count "INSTRUMENTATION_STATUS: test=$test_method" "$seed_raw")" == 1 &&
   "$(line_count 'INSTRUMENTATION_STATUS_CODE: 1' "$seed_raw")" == 1 ]] ||
    fail 'the exact seed selector did not start once'

kill -0 "$seed_launcher" 2>/dev/null || fail 'the seed exited before the stop'
actual_pid=$(app_pid)
[[ "$actual_pid" == "$seed_pid" ]] || fail 'the live app PID differs from the acknowledged viewport seed PID'
stop_status=0
adb_call shell am force-stop --user 0 "$app_id" > "$receipts/force-stop.txt" 2>&1 || stop_status=$?
printf '%s\n' "$stop_status" > "$receipts/force-stop-exit.txt"
[[ "$stop_status" == 0 ]] || fail 'force-stop failed'
after_stop=$(app_pid)
[[ -z "$after_stop" ]] || fail 'the app process remains after force-stop'
printf 'package=%s before=%s after=absent %s\n' "$app_id" "$actual_pid" "$seed_identity" > "$receipts/stop.txt"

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
if grep -Eq '^OK \(|FAILURES!!!|did not stop the live acknowledged Collage viewport seed' "$seed_raw"; then
    fail 'the seed completed or failed as an ordinary test before the stop'
fi
printf 'instrumentation=canceled status=0 completedMethods=0\n' > "$receipts/seed-disposition.txt"

reopen_status=0
timeout 150s adb -s "$serial" shell am instrument --user 0 -w -r -e class "$selector" \
    -e gzCollageChildPhase viewport-resume "$runner" > "$reopen_raw" 2>&1 || reopen_status=$?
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

mapfile -t final_seed_lines < <(grep -F 'viewport-seed-ready' "$logcat" || true)
mapfile -t reopen_lines < <(grep -F 'viewport-reopened' "$logcat" || true)
[[ "${#final_seed_lines[@]}" == 1 && "${final_seed_lines[0]}" == "$seed_marker" &&
   "${#reopen_lines[@]}" == 1 ]] || fail 'the seed-ready and reopened viewport markers are missing or ambiguous'
reopened=${reopen_lines[0]}
reopen_pattern="^I/GzCollageChildProcess\\([[:space:]]*([1-9][0-9]*)\\): viewport-reopened seedPid=([1-9][0-9]*) pid=([1-9][0-9]*) ($identity_pattern) noApply=true$"
[[ "$reopened" =~ $reopen_pattern ]] || fail 'the reopened marker is malformed'
[[ "${BASH_REMATCH[2]}" == "$seed_pid" && "${BASH_REMATCH[3]}" != "$seed_pid" &&
   "${BASH_REMATCH[1]}" == "${BASH_REMATCH[3]}" && "${BASH_REMATCH[4]}" == "$seed_identity" ]] ||
    fail 'the fresh PID or the retained state differs from the exact stop receipt'
printf '%s\n' "$reopened" > "$receipts/reopened.txt"

# Convert only the completed reopen; the deliberately interrupted seed has its own raw disposition.
mkdir -- "$receipts/junit"
junit_status=0
python3 - "$receipts/junit/TEST-collage-viewport-reopen.xml" "$test_class" "$test_method" <<'PY' || junit_status=$?
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

output, test_class, test_method = sys.argv[1:]
totals = {"tests": "1", "failures": "0", "errors": "0", "skipped": "0"}
suite = ET.Element("testsuite", {"name": test_class, **totals})
ET.SubElement(suite, "testcase", classname=test_class, name=test_method)
path = Path(output)
ET.ElementTree(suite).write(path, encoding="utf-8", xml_declaration=True)
saved = ET.parse(path).getroot()
assert saved.attrib == suite.attrib
assert [(item.tag, item.attrib, len(item)) for item in saved] == [
    ("testcase", {"classname": test_class, "name": test_method}, 0)
]
PY
printf '%s\n' "$junit_status" > "$receipts/junit-exit.txt"
[[ "$junit_status" == 0 ]] || fail 'the completed reopen did not yield an exact one-method JUnit receipt'
printf '0\n' > "$receipts/process-proof.txt"
