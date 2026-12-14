#!/usr/bin/env bash
set -euo pipefail

fail() { echo "$*" >&2; exit 1; }
methods=
receipts=
apk=
test_apk=
durable_guest=false
while [[ $# -gt 0 ]]; do
  [[ $# -ge 2 ]] || fail "Expected a value for $1."
  case "$1" in
    --methods) methods=$2 ;;
    --receipts) receipts=$2 ;;
    --apk) apk=$2 ;;
    --test-apk) test_apk=$2 ;;
    --durable-guest) durable_guest=$2 ;;
    *) fail "Unknown Pro context runner option: $1" ;;
  esac
  shift 2
done
[[ -s "$methods" && -n "$receipts" && -s "$apk" && -s "$test_apk" ]] ||
  fail "Expected exact methods, receipts, app APK and test APK."
[[ "$durable_guest" == true || "$durable_guest" == false ]] || fail "Invalid durable guest flag."
ordinary_selectors='com.greenezone.gzphotoeditor.ProContextRecoveryTest#verifyProContext,com.greenezone.gzphotoeditor.ProContextRecoveryTest#invalidTargetsFallBackWithoutChangingNamedWork'
[[ "$(cat "$methods")" == "$ordinary_selectors" ]] || fail "Unexpected Pro context ordinary selectors."
script_dir="$(dirname -- "${BASH_SOURCE[0]}")"
mkdir -p "$receipts"
date -u +%Y-%m-%dT%H:%M:%SZ > "$receipts/context-wrapper.started-utc.txt"
logcat_pid=
finish() {
  local status=$?
  trap - EXIT
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
  fi
  printf '%s\n' "$status" > "$receipts/context-wrapper.exit-code.txt"
  date -u +%Y-%m-%dT%H:%M:%SZ > "$receipts/context-wrapper.completed-utc.txt"
  exit "$status"
}
trap finish EXIT
export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
[[ "$ANDROID_SERIAL" == emulator-5554 ]] || fail "Expected the CI emulator at emulator-5554."

# Preserve the original ordinary runner, including installation, heap and API35 terminal gates.
GZ_RUN_PHOTO_RECOVERY=false bash "$script_dir/android-shard-runner.sh" \
  --methods "$methods" --receipts "$receipts" --with-recovery false \
  --durable-guest "$durable_guest" --apk "$apk" --test-apk "$test_apk"

mapfile -t packages < "$receipts/packages.txt"
[[ ${#packages[@]} == 3 ]] || fail "Missing exact installed package identities."
app_id="${packages[0]}"
test_id="${packages[1]}"
runner="${packages[2]}"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* &&
   "$test_id" == "$app_id.test" &&
   "$runner" == "$test_id/androidx.test.runner.AndroidJUnitRunner" ]] ||
  fail "The installed Pro context pair does not match."
api="$(cat "$receipts/api-level.txt")"
[[ "$api" == 29 || "$api" == 35 ]] || fail "Unexpected Pro context API."
[[ "$api" != 35 || "$durable_guest" == true ]] || fail "API35 Pro context phases require durable capture."
context_dir="$receipts/pro-context"
mkdir -p "$context_dir"
selector='com.greenezone.gzphotoeditor.ProContextRecoveryTest#verifyProContext'
printf '%s\n' "$selector" > "$context_dir/phase-method.txt"
printf '%s\n' 'proContextPhase=seed' 'proContextPhase=reopen' > "$context_dir/phase-arguments.txt"
main_component="$app_id/com.greenezone.gzphotoeditor.MainActivity"

stop_logcat() {
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    logcat_pid=
  fi
}

capture_durable_phase() {
  local phase=$1 phase_dir=$2 remote dispatch_status=0 stderr_status=0 terminal_status=1
  local deadline=$((SECONDS + 720))
  phase_pipeline=(1 1)
  remote="$(timeout 10s adb shell -T -n mktemp -d /data/local/tmp/gz-pro-context.XXXXXXXX | tr -d '\r')" || return 1
  [[ "$remote" =~ ^/data/local/tmp/gz-pro-context\.[A-Za-z0-9]{8}$ ]] || return 1
  printf '%s\n' "$remote" > "$phase_dir/guest-directory.txt"
  timeout 10s adb shell -T -n "command -v setsid && command -v am" \
    > "$phase_dir/guest-launch-readiness.txt" 2>&1 || return 1
  cat > "$phase_dir/guest-instrumentation.sh" <<'GUEST'
#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
result=1
printf '%s\n' "$$" > "$folder/launcher.pid"
date -u +%Y-%m-%dT%H:%M:%SZ > "$folder/started-utc.txt"
{
  printf 'GZ_PRO_CONTEXT_START=%s\n' "$2"
  /system/bin/am instrument -w -r -e class "$1" -e proContextPhase "$2" "$3"
  result=$?
  printf '\nGZ_PRO_CONTEXT_EXIT=%s:%s\n' "$2" "$result"
} > "$folder/instrumentation.txt" 2> "$folder/launch.stderr.txt"
date -u +%Y-%m-%dT%H:%M:%SZ > "$folder/completed-utc.txt"
printf '%s\n' "$result" > "$folder/terminal.partial" && mv "$folder/terminal.partial" "$folder/terminal.txt"
GUEST
  timeout 15s adb push "$phase_dir/guest-instrumentation.sh" "$remote/instrument.sh" \
    > "$phase_dir/guest-script-push.txt" 2>&1 || return 1
  # Dispatch exactly once; an ambiguous transport result never retries the test.
  timeout 10s adb shell -T -n \
    "setsid /system/bin/sh '$remote/instrument.sh' '$selector' '$phase' '$runner' </dev/null >'$remote/launcher.txt' 2>&1 &" \
    > "$phase_dir/guest-dispatch.txt" 2>&1 || dispatch_status=$?
  printf '%s\n' "$dispatch_status" > "$phase_dir/guest-dispatch.exit-code.txt"
  while ((SECONDS < deadline)); do
    if timeout 6s adb shell -T -n "test -s '$remote/terminal.txt'" >/dev/null 2>&1; then break; fi
    sleep 4
  done
  timeout 15s adb exec-out cat "$remote/instrumentation.txt" \
    2> "$phase_dir/guest-stdout-retrieval.stderr.txt" | tee "$phase_dir/instrumentation.txt"
  phase_pipeline=("${PIPESTATUS[@]}")
  timeout 10s adb exec-out cat "$remote/launch.stderr.txt" \
    > "$phase_dir/launch.stderr.txt" 2> "$phase_dir/guest-stderr-retrieval.stderr.txt" || stderr_status=$?
  for witness in launcher.txt launcher.pid started-utc.txt completed-utc.txt; do
    timeout 8s adb exec-out cat "$remote/$witness" > "$phase_dir/guest-$witness" 2>&1 || true
  done
  if timeout 8s adb exec-out cat "$remote/terminal.txt" \
      > "$phase_dir/guest-terminal.txt" 2> "$phase_dir/guest-terminal-retrieval.stderr.txt" &&
      cmp -s "$phase_dir/guest-terminal.txt" <(printf '0\n'); then
    terminal_status=0
  fi
  printf 'stdout_adb=%s\nstdout_tee=%s\nstderr_adb=%s\nterminal_zero=%s\n' \
    "${phase_pipeline[0]}" "${phase_pipeline[1]}" "$stderr_status" "$terminal_status" \
    > "$phase_dir/guest-capture-status.txt"
  if [[ "$stderr_status" != 0 || "$terminal_status" != 0 ]]; then phase_pipeline[1]=1; fi
}

run_phase() {
  local phase=$1 phase_dir="$context_dir/$1" guest_status=1 conversion_status=0 log_clear_status=0
  mkdir -p "$phase_dir/junit"
  : > "$phase_dir/instrumentation.txt"
  : > "$phase_dir/launch.stderr.txt"
  date -u +%Y-%m-%dT%H:%M:%SZ > "$phase_dir/started-utc.txt"
  printf 'selector=%s\nargument=proContextPhase\nphase=%s\n' "$selector" "$phase" > "$phase_dir/invocation.txt"
  timeout 8s adb logcat -c > "$phase_dir/logcat-clear.txt" 2>&1 || log_clear_status=$?
  printf '%s\n' "$log_clear_status" > "$phase_dir/logcat-clear.exit-code.txt"
  [[ "$log_clear_status" == 0 ]] || fail "Could not clear logs before the Pro context $phase phase."
  adb logcat -v threadtime > "$phase_dir/logcat.txt" 2> "$phase_dir/logcat.stderr.txt" &
  logcat_pid=$!
  phase_pipeline=(1 1)
  set +e
  if [[ "$api" == 35 ]]; then
    capture_durable_phase "$phase" "$phase_dir" || true
  else
    timeout 720s adb shell -T \
      "printf 'GZ_PRO_CONTEXT_START=$phase\\n'; am instrument -w -r -e class '$selector' -e proContextPhase '$phase' '$runner'; status=\$?; printf '\\nGZ_PRO_CONTEXT_EXIT=$phase:%s\\n' \"\$status\"; exit \"\$status\"" \
      2> "$phase_dir/launch.stderr.txt" | tee "$phase_dir/instrumentation.txt"
    phase_pipeline=("${PIPESTATUS[@]}")
  fi
  set -e
  stop_logcat
  date -u +%Y-%m-%dT%H:%M:%SZ > "$phase_dir/completed-utc.txt"
  printf '%s\n' "${phase_pipeline[0]}" > "$phase_dir/launcher.exit-code.txt"
  printf '%s\n' "${phase_pipeline[1]}" > "$phase_dir/capture.exit-code.txt"
  timeout 8s adb logcat -d -b main -b system -b crash -v threadtime -t 1500 \
    > "$phase_dir/logcat-tail.txt" 2> "$phase_dir/logcat-tail.stderr.txt" || true
  if awk -v phase="$phase" '
    { sub(/\r$/, "") }
    /^GZ_PRO_CONTEXT_START=/ { starts++; if ($0 == "GZ_PRO_CONTEXT_START=" phase) correct_start++ }
    /^GZ_PRO_CONTEXT_EXIT=/ { exits++; if ($0 == "GZ_PRO_CONTEXT_EXIT=" phase ":0") correct_exit++ }
    /^OK \(1 test\)$/ { passed++ }
    /^INSTRUMENTATION_CODE: -1$/ { finished++ }
    END { exit !(starts == 1 && correct_start == 1 && exits == 1 && correct_exit == 1 && passed == 1 && finished == 1) }
  ' "$phase_dir/instrumentation.txt"; then guest_status=0; fi
  printf '%s\n' "$guest_status" > "$phase_dir/guest-exit-proof.txt"
  python3 "$script_dir/android-instrumentation-receipt.py" \
    --raw "$phase_dir/instrumentation.txt" --output "$phase_dir/junit/TEST-pro-context.xml" || conversion_status=$?
  printf '%s\n' "$conversion_status" > "$phase_dir/junit-conversion.exit-code.txt"
  [[ "${phase_pipeline[0]}" == 0 && "${phase_pipeline[1]}" == 0 &&
     "$guest_status" == 0 && "$conversion_status" == 0 ]] || fail "Pro context $phase did not complete successfully."
  python3 - "$script_dir" "$phase_dir" "$selector" <<'PY'
import runpy
import sys
from pathlib import Path
inventory = runpy.run_path(str(Path(sys.argv[1]) / "android-shard-inventory.py"))
observed = inventory["read_reports"](Path(sys.argv[2]) / "junit", require_passed=True)
if set(observed) != {sys.argv[3]}:
    raise SystemExit("Expected exactly the assigned Pro context phase method, with no skips or failures.")
PY
}

# Read fixture-owned, fsynced proof from logs only after all phase gates pass.
capture_phase_proof() {
  local phase=$1 output=$2 phase_dir="$context_dir/$1" log_status=0
  timeout 10s adb logcat -d -v raw -s GzProContext:I \
    > "$phase_dir/success-log.txt" 2> "$phase_dir/success-log.stderr.txt" || log_status=$?
  printf '%s\n' "$log_status" > "$phase_dir/success-log.exit-code.txt"
  [[ "$log_status" == 0 ]] || fail "Could not capture the Pro context $phase success log."
  python3 - "$phase" "$phase_dir/success-log.txt" "$output" <<'PY'
import json
import sys
from pathlib import Path
phase = sys.argv[1]
prefix = phase + " proof="
records = [
    line for line in Path(sys.argv[2]).read_text(encoding="utf-8").splitlines()
    if line.startswith(("seed proof=", "reopen proof="))
]
if len(records) != 1 or not records[0].startswith(prefix):
    raise SystemExit("Expected exactly one " + phase + " proof in the cleared phase log.")
proof = json.loads(records[0][len(prefix):])
if not isinstance(proof, dict):
    raise SystemExit("The " + phase + " success proof is not a JSON object.")
Path(sys.argv[3]).write_text(json.dumps(proof, sort_keys=True, indent=2) + "\n", encoding="utf-8")
PY
  printf 'source=GzProContext success log\nphase=%s\n' "$phase" > "$phase_dir/proof-source.txt"
}

host_pid() {
  timeout 10s adb shell -T ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }'
}
wait_for_stop() {
  local attempt pid
  for ((attempt = 0; attempt < 20; attempt++)); do
    if ! pid="$(host_pid)"; then printf '%s' unknown; return 1; fi
    [[ -n "$pid" ]] || return 0
    sleep .25
  done
  printf '%s' "$pid"
  return 1
}
main_is_resumed() {
  timeout 10s adb shell -T dumpsys activity activities | tr -d '\r' | awk -v component="$main_component" '
    /[Rr]esumedActivity[:=]/ {
      for (i = 1; i <= NF; i++) if ($i == component) resumed = 1
    }
    END { exit !resumed }'
}
launch_diagnostics() {
  timeout 8s adb logcat -d -b system -v threadtime -t 120 -s ActivityManager:I ActivityTaskManager:I \
    > "$context_dir/host-launch-system.txt" 2>&1 || true
  timeout 8s adb logcat -d -b crash -v threadtime -t 80 > "$context_dir/host-launch-crash.txt" 2>&1 || true
}

timeout 30s adb shell -T pm clear "$app_id" | tr -d '\r' | tee "$context_dir/pre-seed-clear.txt"
grep -Fxq Success "$context_dir/pre-seed-clear.txt" || fail "Could not clear the Pro target before the seed."
run_phase seed
capture_phase_proof seed "$context_dir/seed/pro-context-receipt.json"
seed_pid="$(python3 - "$context_dir/seed/pro-context-receipt.json" <<'PY'
import json
import sys
proof = json.load(open(sys.argv[1]))
pid = proof.get("seedPid")
if type(pid) is not int or pid <= 0 or not isinstance(proof.get("rootId"), str) or not proof["rootId"]:
    raise SystemExit("Seed proof lacks its exact process and root identity.")
if type(proof.get("rootRevision")) is not int or proof["rootRevision"] < 0:
    raise SystemExit("Seed proof lacks its acknowledged generation.")
print(pid)
PY
)"
printf '%s\n' "$seed_pid" > "$context_dir/seed/app-pid.txt"
if ! wait_for_stop > "$context_dir/seed/after-instrumentation-pid.txt"; then
  launch_diagnostics
  fail "Pro seed target did not exit after instrumentation."
fi
date -u +%Y-%m-%dT%H:%M:%SZ > "$context_dir/host-started-utc.txt"
if ! timeout 30s adb shell -T am start -S -W -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER -n "$main_component" \
    | tr -d '\r' | tee "$context_dir/host-start.txt" ||
    ! grep -Fxq 'Status: ok' "$context_dir/host-start.txt"; then
  launch_diagnostics
  fail "Could not launch the real Pro host."
fi
stopped_pid=
observed=
for ((attempt = 0; attempt < 20; attempt++)); do
  if observed="$(host_pid)" && [[ "$observed" =~ ^[1-9][0-9]*$ && "$observed" != "$seed_pid" ]] &&
      main_is_resumed && [[ "$(host_pid)" == "$observed" ]]; then
    stopped_pid="$observed"
    break
  fi
  sleep .25
done
if [[ -z "$stopped_pid" ]]; then
  launch_diagnostics
  fail "Expected a resumed Pro host with a fresh live PID; observed $observed."
fi
printf 'resumed component=%s pid=%s seed=%s\n' "$main_component" "$stopped_pid" "$seed_pid" \
  | tee "$context_dir/host-resumed.txt"
date -u +%Y-%m-%dT%H:%M:%SZ > "$context_dir/host-resumed-utc.txt"
timeout 15s adb shell -T am force-stop "$app_id" > "$context_dir/force-stop-command.txt" 2>&1
if ! after_pid="$(wait_for_stop)"; then
  launch_diagnostics
  fail "The externally stopped Pro host remains present: $after_pid."
fi
printf 'external force-stop package=%s before=%s after=%s\n' \
  "$app_id" "$stopped_pid" "${after_pid:-absent}" | tee "$context_dir/force-stop.txt"
date -u +%Y-%m-%dT%H:%M:%SZ > "$context_dir/force-stopped-utc.txt"
run_phase reopen
capture_phase_proof reopen "$context_dir/reopen/pro-context-result.json"
python3 - "$context_dir" "$stopped_pid" <<'PY'
import json
import sys
from pathlib import Path
root = Path(sys.argv[1])
seed = json.loads((root / "seed/pro-context-receipt.json").read_text())
reopen = json.loads((root / "reopen/pro-context-result.json").read_text())
host_pid = int(sys.argv[2])
seed_pid = seed["seedPid"]
reopen_pid = reopen.get("reopenPid")
if type(reopen_pid) is not int or reopen_pid <= 0 or len({seed_pid, host_pid, reopen_pid}) != 3:
    raise SystemExit("Expected three distinct seed, live stopped-host and reopen process IDs.")
if reopen.get("seedPid") != seed_pid or reopen.get("rootId") != seed["rootId"]:
    raise SystemExit("The reopen proof belongs to another seed or native owner.")
if type(reopen.get("restoredRevision")) is not int or reopen["restoredRevision"] < 0:
    raise SystemExit("Missing restored generation receipt.")
if reopen.get("targetId") != "68000000-0000-4000-8000-000000000005":
    raise SystemExit("The restored target does not match the seeded Group.")
for field in ("firstEditWithoutReselection", "undoRestored", "pngVerified", "originalsVerified"):
    if reopen.get(field) is not True:
        raise SystemExit("Missing successful Pro context observation: " + field)
# Context acknowledgement may legitimately advance a generation; the fixture checks
# the exact document clocks, history, named reference and target independently.
(root / "reopen/app-pid.txt").write_text(str(reopen_pid) + "\n")
(root / "pid-chain.txt").write_text(f"seed={seed_pid} stoppedHost={host_pid} reopen={reopen_pid}\n")
(root / "result.json").write_text(json.dumps({
    "result": "passed", "seedPid": seed_pid, "stoppedHostPid": host_pid, "reopenPid": reopen_pid,
    "rootId": seed["rootId"], "seedRevision": seed["rootRevision"],
    "restoredRevision": reopen["restoredRevision"], "targetId": reopen.get("targetId"),
    "ordinaryMethods": 2, "externalPhaseInvocations": 2
}, sort_keys=True, indent=2) + "\n")
PY
printf 'ordinary=0\nseed=0\nexternal-live-stop=0\nreopen=0\n' > "$context_dir/status.txt"
