#!/usr/bin/env bash
set -euo pipefail

fail() { echo "$*" >&2; exit 1; }
methods=
receipts=
apk=
test_apk=
durable_guest=false
mode=completed
publication_seed_live=false
publication_remote=
while [[ $# -gt 0 ]]; do
  [[ $# -ge 2 ]] || fail "Expected a value for $1."
  case "$1" in
    --methods) methods=$2 ;;
    --receipts) receipts=$2 ;;
    --apk) apk=$2 ;;
    --test-apk) test_apk=$2 ;;
    --durable-guest) durable_guest=$2 ;;
    --mode) mode=$2 ;;
    *) fail "Unknown Pro context runner option: $1" ;;
  esac
  shift 2
done
[[ -s "$methods" && -n "$receipts" && -s "$apk" && -s "$test_apk" ]] ||
  fail "Expected exact methods, receipts, app APK and test APK."
[[ "$durable_guest" == true || "$durable_guest" == false ]] || fail "Invalid durable guest flag."
[[ "$mode" == completed || "$mode" == publication || "$mode" == move-x ]] || fail "Invalid Pro context mode."
ordinary_selectors='com.greenezone.gzphotoeditor.ProRepairStrengthUiTest#selectedHealStrengthKeepsFrozenPixelsThroughRefusalAndRecovery,com.greenezone.gzphotoeditor.ProRepairStrengthUiTest#cloneAndMatchPatchDecksEditSelectedFrozenDonorStrength'
if [[ "$mode" == completed ]]; then
  [[ "$(cat "$methods")" == "$ordinary_selectors" ]] || fail "Unexpected Pro context ordinary selectors."
else
  [[ "$(cat "$methods")" == 'com.greenezone.gzphotoeditor.ProContextRecoveryTest#verifyProContext' ]] ||
    fail "The selected process-only mode accepts exactly verifyProContext and no ordinary replay."
fi
script_dir="$(dirname -- "${BASH_SOURCE[0]}")"
mkdir -p "$receipts"
date -u +%Y-%m-%dT%H:%M:%SZ > "$receipts/context-wrapper.started-utc.txt"
logcat_pid=
finish() {
  local status=$?
  trap - EXIT
  if [[ "$publication_seed_live" == true ]]; then
    # A failure still terminates our own pending fixture, but never creates passing evidence.
    timeout 10s adb shell -T am force-stop "$app_id" > "$receipts/publication-failure-stop.txt" 2>&1 || true
    if [[ -n "$publication_remote" ]]; then
      timeout 8s adb exec-out cat "$publication_remote/instrumentation.txt" \
        > "$receipts/publication-failure-raw.txt" 2>&1 || true
    fi
  fi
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

if [[ "$mode" == completed ]]; then
# Preserve the original ordinary runner, including installation, heap and API35 terminal gates.
GZ_RUN_PHOTO_RECOVERY=false bash "$script_dir/android-shard-runner.sh" \
  --methods "$methods" --receipts "$receipts" --with-recovery false \
  --durable-guest "$durable_guest" --apk "$apk" --test-apk "$test_apk"
else
  # Process-only modes repeat the exact signed installation and guest gates
  # from android-shard-runner.sh blob d15967071a593016100c3bf5ad075a13ecbf3f0c.
  # There is no test dispatch in this block.
  with_recovery=false
  printf '%s\n' "$(cat "$methods")" > "$receipts/methods.csv"
sdk_tools="${ANDROID_HOME:?ANDROID_HOME must identify the installed SDK}/build-tools/36.0.0"

"$sdk_tools/apksigner" verify --verbose --print-certs "$apk" > "$receipts/app-signature.txt" 2>&1
"$sdk_tools/apksigner" verify --verbose --print-certs "$test_apk" > "$receipts/test-signature.txt" 2>&1
sha256sum -- "$apk" "$test_apk" | tee "$receipts/apks.sha256"
app_id="$("$sdk_tools/aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$sdk_tools/aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]] ||
  fail "APK package identities do not match the phone test app and its instrumentation."
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
printf '%s\n' "$app_id" "$test_id" "$runner" > "$receipts/packages.txt"

export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
# The canonical Android 10 guest setup is explicitly bound to this runner's emulator.
[[ "$ANDROID_SERIAL" == emulator-5554 ]] || fail "Expected the CI emulator at emulator-5554."
guest_prop() {
  timeout 15s adb shell getprop "$1" | tr -d '\r'
}
[[ "$(guest_prop ro.kernel.qemu)" == 1 ]] || fail "The shard runner requires the CI emulator."
api="$(guest_prop ro.build.version.sdk)"
printf '%s\n' "$api" > "$receipts/api-level.txt"
if [[ "$durable_guest" == true && ( "$api" != 35 || "$with_recovery" != false ) ]]; then
  fail "Durable guest capture requires an ordinary-only API35 shard."
fi
if [[ -n "${GZ_SHARD_API:-}" ]]; then
  [[ "$api" == "$GZ_SHARD_API" ]] || fail "Expected API $GZ_SHARD_API, emulator reported $api."
fi
case "$api" in
  29)
    GZ_CI_HEAP_MIB=256 bash "$script_dir/android-test-with-receipts.sh" --pilot-guest-only \
      2>&1 | tee "$receipts/guest-setup.txt"
    expected_heap=256m
    ;;
  35) expected_heap=192m ;;
  *) fail "Unsupported shard API: $api" ;;
esac
[[ "$(guest_prop ro.build.version.sdk)" == "$api" ]] || fail "Guest API changed during setup."
heap="$(guest_prop dalvik.vm.heapgrowthlimit)"
printf '%s\n' "$heap" | tee "$receipts/heap.txt"
[[ "$heap" == "$expected_heap" ]] || fail "Expected API $api heap growth limit $expected_heap, got $heap."

# A fresh guest needs no initial reset. MediaProvider can process the data-cleared
# broadcast after instrumentation starts and orphan media created by early tests.
{
  current_user="$(timeout 15s adb shell cmd activity get-current-user | tr -d '\r')" ||
    fail "Could not determine the emulator user before APK installation."
  [[ "$current_user" =~ ^[0-9]+$ ]] || fail "The emulator did not report a numeric current user."
  printf 'preinstall package query: pm list packages -u --user %s\n' "$current_user"
  package_inventory="$(timeout 15s adb shell pm list packages -u --user "$current_user" | tr -d '\r')" ||
    fail "Could not verify fresh emulator packages before installation."
  grep -Fxq 'package:android' <<< "$package_inventory" ||
    fail "The preinstall package inventory is missing the Android platform package."
  fresh=true
  for package_id in "$app_id" "$test_id"; do
    if grep -Fxq "package:$package_id" <<< "$package_inventory"; then
      printf '%s: present\n' "$package_id"
      fresh=false
    else
      printf '%s: absent\n' "$package_id"
    fi
  done
  [[ "$fresh" == true ]] || fail "Both APK packages must be absent before installing on the shard emulator."
} 2>&1 | tee "$receipts/preinstall-package-absence.txt"

adb install "$apk" 2>&1 | tee "$receipts/app-install.txt"
adb install "$test_apk" 2>&1 | tee "$receipts/test-install.txt"
if [[ "$api" == "29" ]]; then
  # Complete the stock verify filter for the exact installed packages before UI timing starts.
  for installed_package in "$test_id" "$app_id"; do
    result="$(timeout 180s adb shell cmd package compile -m verify "$installed_package" | tr -d '\r')"
    printf 'Package verifier %s: %s\n' "$installed_package" "$result" | tee -a "$receipts/pre-instrumentation-dex-verification.txt"
    grep -Fxq Success <<< "$result" || fail "Package DEX verification was not acknowledged: $installed_package"
  done
fi
if [[ "$api" == "35" ]]; then
  # Verify the package and activity services before invoking any test method.
  {
    timeout 30s adb wait-for-device
    test "$(timeout 15s adb get-state)" = device
    test "$(guest_prop sys.boot_completed)" = 1
    timeout 15s adb shell pm path "$app_id" | tr -d '\r' | grep -E '^package:.+\.apk$'
    timeout 15s adb shell pm path "$test_id" | tr -d '\r' | grep -E '^package:.+\.apk$'
    timeout 15s adb shell cmd activity get-current-user | tr -d '\r' | grep -E '^[0-9]+$'
    timeout 15s adb shell pm list instrumentation "$app_id" | tr -d '\r' | grep -F "$runner"
  } 2>&1 | tee "$receipts/launch-readiness.txt"
  # The stock launcher can report boot complete while its ANR dialog owns input focus.
  verify_stock_home() {
    local launcher=com.google.android.apps.nexuslauncher
    local short_home="$launcher/.NexusLauncherActivity"
    local full_home="$launcher/$launcher.NexusLauncherActivity"
    local home_attempt focus previous_home_focus= relaunched=false resolved_home
    resolved_home="$(timeout 7s adb shell -T cmd package resolve-activity --components --user current \
      -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r')" ||
      fail "Could not resolve the API 35 emulator Home activity."
    printf 'Resolved Home: %s\n' "$resolved_home"
    [[ "$resolved_home" == "$short_home" || "$resolved_home" == "$full_home" ]] ||
      fail "Expected the stock NexusLauncher Home activity on the API 35 emulator."

    for home_attempt in {1..6}; do
      focus="$(timeout 4s adb shell -T dumpsys -t 2 window displays | tr -d '\r' | awk '
        /^[[:space:]]*Display: mDisplayId=/ {
          default_display = ($0 ~ /mDisplayId=0([[:space:]]|$)/)
        }
        default_display && /^[[:space:]]*mCurrentFocus=/ {
          sub(/^[[:space:]]*mCurrentFocus=/, "")
          print
        }
      ')" || focus=
      printf 'Home focus sample %s: %s\n' "$home_attempt" "${focus:-unavailable}"
      if [[ "$focus" == *"Application Not Responding: $launcher}" ]]; then
        [[ "$relaunched" == false ]] || fail "The stock launcher ANR still owns input focus after recovery."
        relaunched=true
        previous_home_focus=
        echo "Recovering the stock launcher ANR before instrumentation."
        timeout 4s adb logcat -d -b events -v threadtime -s am_anr | grep -F "$launcher" | tail -n 8 || true
        timeout 5s adb shell -T am force-stop --user current "$launcher"
        timeout 8s adb shell -T am start -W --user current \
          -a android.intent.action.MAIN -c android.intent.category.HOME -n "$resolved_home"
      elif [[ "$focus" == *" $short_home}" || "$focus" == *" $full_home}" ]]; then
        if [[ "$focus" == "$previous_home_focus" ]]; then
          printf 'Stock Home input focus verified. Launcher restarted: %s\n' "$relaunched"
          return
        fi
        previous_home_focus="$focus"
      else
        previous_home_focus=
      fi
      sleep 1
    done
    fail "The API 35 emulator did not reach stable stock Home input focus before instrumentation."
  }
  verify_stock_home 2>&1 | tee "$receipts/home-readiness.txt"
  # Prove the same non-PTY shell and ActivityManager route after launcher startup.
  installed_user="$(sed -nE 's/^preinstall package query: pm list packages -u --user ([0-9]+)$/\1/p' \
    "$receipts/preinstall-package-absence.txt")"
  [[ "$installed_user" =~ ^[0-9]+$ ]] || fail "The preinstall receipt has no unique numeric active user."
  {
    for sample in 1 2 3; do
      shell_witness="$(timeout 10s adb shell -T echo gz-shell-ready | tr -d '\r')"
      shell_user="$(timeout 10s adb shell -T cmd activity get-current-user | tr -d '\r')"
      [[ "$shell_witness" == gz-shell-ready && "$shell_user" == "$installed_user" ]] ||
        fail "The non-PTY shell or ActivityManager state changed before instrumentation."
      printf 'Non-PTY shell and ActivityManager sample %s: user %s\n' "$sample" "$shell_user"
      if [[ "$sample" != 3 ]]; then sleep 2; fi
    done
  } 2>&1 | tee "$receipts/ordinary-shell-readiness.txt"
  legacy_witness="$(timeout 15s adb shell -T -x -n \
    'printf "GZ_SHARD_PROBE\n"; cmd activity get-current-user; printf "GZ_SHARD_PROBE_EXIT=%s\n" "$?"; exit 37' |
    tr -d '\r')"
  printf '%s\n' "$legacy_witness" | tee "$receipts/ordinary-legacy-shell-readiness.txt"
  expected_legacy="$(printf 'GZ_SHARD_PROBE\n%s\nGZ_SHARD_PROBE_EXIT=0' "$installed_user")"
  [[ "$legacy_witness" == "$expected_legacy" ]] || fail "The no-PTY legacy shell did not prove guest ActivityManager readiness."
fi
fi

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
phase_tag=GzProContext
seed_phase=seed
reopen_phase=reopen
seed_name=pro-context-receipt.json
reopen_name=pro-context-result.json
case "$mode" in
  publication)
    context_dir="$receipts/pro-publication"
    seed_phase=publish-seed
    reopen_phase=publish-reopen
    ;;
  move-x)
    context_dir="$receipts/pro-move-x"
    phase_tag=GzProMoveX
    seed_phase=move-x-seed
    reopen_phase=move-x-reopen
    seed_name=pro-context-move-x-receipt.json
    reopen_name=pro-context-move-x-result.json
    ;;
esac
mkdir -p "$context_dir"
selector='com.greenezone.gzphotoeditor.ProContextRecoveryTest#verifyProContext'
printf '%s\n' "$selector" > "$context_dir/phase-method.txt"
printf 'proContextPhase=%s\n' "$seed_phase" "$reopen_phase" > "$context_dir/phase-arguments.txt"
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
case "$2" in
  move-x-seed|move-x-reopen)
    printf 'selector=%s\nargument=proContextPhase\nphase=%s\nrunner=%s\n' "$1" "$2" "$3" \
      > "$folder/invocation.txt" || exit 1
    ;;
esac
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
  if [[ "$mode" == move-x ]]; then
    if ! timeout 8s adb exec-out cat "$remote/invocation.txt" > "$phase_dir/guest-invocation.txt" \
        2> "$phase_dir/guest-invocation-retrieval.stderr.txt"; then
      phase_pipeline[1]=1
    fi
  fi
}

# Keep the full device stream. A successful logcat clear can leave older seed rows.
isolate_reopen_proof() {
  local phase_dir=$1
  mv "$phase_dir/success-log.txt" "$phase_dir/success-log.full.txt"
  python3 - "$phase_dir" <<'PY'
import json
import re
import sys
from pathlib import Path

def need(ok, message):
    if not ok:
        raise SystemExit("Reopen proof: " + message)

phase = Path(sys.argv[1])
publish = phase.name == "publish-reopen"
need(publish or phase.name == "reopen", "unexpected phase")
seed = phase.parent / ("publish-seed" if publish else "seed")
proof = json.loads((seed / ("held-proof.json" if publish else "pro-context-receipt.json")).read_text())
prior = (seed / ("held-log.txt" if publish else "success-log.txt")).read_text().splitlines()
prior = [line for line in prior if line.startswith(("publish-held-chunk=", "publish-held proof=") if publish else ("seed proof=",))]
need(prior and type(proof["seedPid"]) is int and proof["seedPid"] > 0, "missing verified seed")
marker = (phase / "boundary.txt").read_text().strip()
need(re.fullmatch("gz3-" + phase.name + "-[0-9a-f]{32}", marker), "bad boundary identity")
raw = (phase / "success-log.full.txt").read_text().splitlines()
raw = [line for line in raw if not line.startswith("--------- ") and line]
rows = []
events = []
method = "verifyProContext(com.greenezone.gzphotoeditor.ProContextRecoveryTest)"
for line in (phase / "logcat.txt").read_text(errors="replace").splitlines():
    match = re.match(r"^\d\d-\d\d\s+\S+\s+(\d+)\s+\d+\s+\w\s+(GzProContext|TestRunner)\s*: (.*)$", line)
    if not match:
        continue
    pid, tag, msg = int(match[1]), match[2], match[3]
    if tag == "GzProContext":
        rows.append((pid, msg))
        if msg.rstrip() == marker:
            events.append(("boundary", pid))
        elif msg.startswith(phase.name + " proof="):
            events.append(("proof", pid))
    elif msg in ("started: " + method, "finished: " + method):
        events.append((msg.split(":")[0], pid))
need([msg for _, msg in rows] == raw, "raw and threadtime streams differ")
indices = [i for i, msg in enumerate(raw) if msg.rstrip() == marker]
need(len(indices) == 1, "missing or duplicate device boundary")
i = indices[0]
need(i == 0 or (raw[:i] == prior and all(pid == proof["seedPid"] for pid, _ in rows[:i])),
     "unverified pre-boundary residue")
prefix = phase.name + " proof="
need(len(rows) == i + 2 and raw[-1].startswith(prefix), "expected exactly one fresh proof")
record = json.loads(raw[-1][len(prefix):])
fresh = record["reopenPid"]
need(type(fresh) is int and fresh > 0 and fresh != proof["seedPid"] and
     record["seedPid"] == proof["seedPid"] and record["rootId"] == proof["rootId"], "process/root mismatch")
windows = [j for j, (kind, _) in enumerate(events) if kind == "boundary"]
need(len(windows) == 1 and events[windows[0]+1:] == [("started", fresh), ("proof", fresh), ("finished", fresh)],
     "wrong instrumentation process or order")
(phase / "emitter.json").write_text(json.dumps({"phase": phase.name, "boundary": marker,
    "verifiedEarlierRows": i, "seedPid": proof["seedPid"], "freshPid": fresh,
    "rootId": record["rootId"], "matchedStartProofFinish": True}, sort_keys=True) + "\n")
(phase / "success-log.txt").write_text(raw[-1] + "\n")
PY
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
  if [[ "$phase" == reopen || "$phase" == publish-reopen || "$mode" == move-x ]]; then
    local boundary
    boundary="gz3-$phase-$(python3 -c 'import uuid; print(uuid.uuid4().hex)')"
    printf '%s\n' "$boundary" > "$phase_dir/boundary.txt"
    timeout 8s adb shell -T log -p i -t "$phase_tag" "$boundary" \
      > "$phase_dir/boundary-launch.txt" 2>&1 || fail "Could not emit the pre-launch device boundary."
  fi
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
  if [[ "$mode" == move-x ]]; then verify_move_x_phase "$phase_dir" "$phase"; fi
}

# Read fixture-owned, fsynced proof from logs only after all phase gates pass.
capture_phase_proof() {
  local phase=$1 output=$2 phase_dir="$context_dir/$1" log_status=0
  timeout 10s adb logcat -d -v raw -s GzProContext:I \
    > "$phase_dir/success-log.txt" 2> "$phase_dir/success-log.stderr.txt" || log_status=$?
  printf '%s\n' "$log_status" > "$phase_dir/success-log.exit-code.txt"
  [[ "$log_status" == 0 ]] || fail "Could not capture the Pro context $phase success log."
  if [[ "$phase" == reopen ]]; then isolate_reopen_proof "$phase_dir"; fi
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

verify_move_x_phase() {
  local phase_dir=$1 phase=$2
  if [[ "$api" == 35 ]]; then
    cmp -s "$phase_dir/guest-dispatch.exit-code.txt" <(printf '0\n') ||
      fail "Move X $phase durable transport failed; the phase will not be dispatched again."
    cmp -s "$phase_dir/guest-terminal.txt" <(printf '0\n') ||
      fail "Move X $phase has no successful durable terminal."
    cmp -s "$phase_dir/guest-capture-status.txt" \
      <(printf 'stdout_adb=0\nstdout_tee=0\nstderr_adb=0\nterminal_zero=0\n') ||
      fail "Move X $phase durable capture is incomplete."
    cmp -s "$phase_dir/guest-invocation.txt" \
      <(printf 'selector=%s\nargument=proContextPhase\nphase=%s\nrunner=%s\n' "$selector" "$phase" "$runner") ||
      fail "Move X $phase durable guest received different invocation arguments."
  fi
  python3 - "$phase_dir" "$selector" <<'PY'
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(sys.argv[1])
selector = sys.argv[2]
raw = (root / "instrumentation.txt").read_text()
pending = {}
events = []
for line in raw.splitlines():
    if line.startswith("INSTRUMENTATION_STATUS: "):
        key, sep, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
        if sep:
            pending[key] = value
    elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        code = int(line.rsplit(" ", 1)[1])
        if code in (1, 0, -1, -2, -3, -4):
            events.append((code, pending.get("class", "") + "#" + pending.get("test", "")))
        pending = {}
if events != [(1, selector), (0, selector)]:
    raise SystemExit("Move X requires exactly one matching raw start and completion.")

xml = ET.parse(root / "junit/TEST-pro-context.xml")
suites = list(xml.iter("testsuite"))
cases = list(xml.iter("testcase"))
if (len(suites) != 1 or
    [suites[0].get(key) for key in ("tests", "failures", "errors", "skipped")] != ["1", "0", "0", "0"] or
    len(cases) != 1 or cases[0].get("classname", "") + "#" + cases[0].get("name", "") != selector or
    any(cases[0].find(tag) is not None for tag in ("failure", "error", "skipped"))):
    raise SystemExit("Move X requires exactly one matching passing JUnit case.")
(root / "exact-method.json").write_text(json.dumps({
    "selector": selector, "rawStarts": 1, "rawPasses": 1,
    "junitTests": 1, "junitFailures": 0, "junitErrors": 0, "junitSkipped": 0
}, sort_keys=True) + "\n")
PY
}

capture_move_x_proof() {
  local phase=$1 output=$2 phase_dir="$context_dir/$1" log_status=0
  timeout 10s adb logcat -d -v raw -s "$phase_tag:I" \
    > "$phase_dir/success-log.full.txt" 2> "$phase_dir/success-log.stderr.txt" || log_status=$?
  printf '%s\n' "$log_status" > "$phase_dir/success-log.exit-code.txt"
  [[ "$log_status" == 0 ]] || fail "Could not capture the Move X $phase proof log."
  python3 - "$phase_dir" "$output" "$phase_tag" <<'PY'
import json
import re
import sys
from pathlib import Path

def need(ok, message):
    if not ok:
        raise SystemExit("Move X proof: " + message)

def unique(pairs):
    fields = {}
    for key, value in pairs:
        need(key not in fields, "duplicate JSON field " + key)
        fields[key] = value
    return fields

root = Path(sys.argv[1])
output = Path(sys.argv[2])
tag = sys.argv[3]
phase = root.name
need(phase in ("move-x-seed", "move-x-reopen"), "unexpected phase")
reopen = phase == "move-x-reopen"
marker = (root / "boundary.txt").read_text().strip()
need(re.fullmatch("gz3-" + phase + "-[0-9a-f]{32}", marker), "invalid device boundary")
raw = [line for line in (root / "success-log.full.txt").read_text().splitlines()
       if line and not line.startswith("--------- ")]
rows = []
events = []
method = "verifyProContext(com.greenezone.gzphotoeditor.ProContextRecoveryTest)"
prefix = phase + " proof="
pattern = re.compile(r"^\d\d-\d\d\s+\S+\s+(\d+)\s+\d+\s+\w\s+(" + re.escape(tag) + r"|TestRunner)\s*: (.*)$")
for line in (root / "logcat.txt").read_text(errors="replace").splitlines():
    match = pattern.match(line)
    if not match:
        continue
    pid, source, message = int(match[1]), match[2], match[3]
    if source == tag:
        rows.append((pid, message))
        if message == marker:
            events.append(("boundary", pid))
        elif message.startswith(prefix):
            events.append(("proof", pid))
    elif message in ("started: " + method, "finished: " + method):
        events.append((message.split(":")[0], pid))

need([message for _, message in rows] == raw, "raw and threadtime streams differ")
markers = [i for i, message in enumerate(raw) if message == marker]
need(len(markers) == 1, "missing or duplicate device boundary")
i = markers[0]
need(len(rows) == i + 2 and raw[-1].startswith(prefix), "expected one fresh phase proof")
record = json.loads(raw[-1][len(prefix):], object_pairs_hook=unique)
need(isinstance(record, dict), "phase proof is not a JSON object")
identity = ("rootId", "ownerId", "targetId", "workId", "contentRevision", "sourceRevision")
flags = ("restoredMoveX", "firstUnreselectedX", "undo", "originalCustody", "namedCustody", "peerCustody")
phase_fields = ("reopenPid", "restoredRevision", "finalRevision", "finalContentRevision", *flags) if reopen else ("rootRevision",)
need(set(record) == {"seedPid", *identity, *phase_fields}, "unexpected phase fields")
need(all(isinstance(record[key], str) and record[key].startswith(prefix_name)
         for key, prefix_name in (("rootId", "pc-root-"), ("ownerId", "pc-owner-"))),
     "missing exact root or owner")
need(record["targetId"] == "68000000-0000-4000-8000-000000000002", "unexpected selected leaf")
for key, expected in (("workId", 7), ("contentRevision", 9), ("sourceRevision", 2)):
    need(type(record[key]) is int and record[key] == expected, "wrong authored clock: " + key)
need(type(record["seedPid"]) is int and record["seedPid"] > 0, "invalid seed PID")

fresh = record["seedPid"]
if reopen:
    seed_dir = root.parent / "move-x-seed"
    seed = json.loads((seed_dir / "pro-context-move-x-receipt.json").read_text())
    prior = (seed_dir / "success-log.txt").read_text().splitlines()
    seed_emitter = json.loads((seed_dir / "emitter.json").read_text())
    need(len(prior) == 1 and seed_emitter["matchedStartProofFinish"] is True,
         "the verified seed proof is unavailable")
    residue = rows[:i]
    if residue and residue[0] == (seed_emitter["boundaryPid"], seed_emitter["boundary"]):
        residue = residue[1:]
    need(not residue or residue == [(seed["seedPid"], prior[0])], "unverified pre-boundary residue")
    need(all(record[k] == seed[k] for k in ("seedPid", *identity)), "reopen belongs to another seed")
    fresh = record["reopenPid"]
    need(type(fresh) is int and fresh > 0 and fresh != seed["seedPid"], "invalid fresh PID")
    need(type(record["restoredRevision"]) is int and record["restoredRevision"] >= seed["rootRevision"],
         "reopen lost the acknowledged seed generation")
    need(type(record["finalRevision"]) is int and record["finalRevision"] > record["restoredRevision"],
         "fresh gesture and Undo did not publish")
    need(type(record["finalContentRevision"]) is int and
         record["finalContentRevision"] == record["contentRevision"] + 2, "unexpected edit/Undo clock")
    need(all(record[key] is True for key in flags), "missing mounted recovery/custody assertion")
else:
    need(i == 0, "unexpected proof before seed launch")
    need(type(record["rootRevision"]) is int and record["rootRevision"] > 0, "invalid seed generation")

windows = [j for j, (event, _) in enumerate(events) if event == "boundary"]
need(len(windows) == 1 and events[windows[0] + 1:] ==
     [("started", fresh), ("proof", fresh), ("finished", fresh)], "wrong phase/process or event order")
(root / "emitter.json").write_text(json.dumps({
    "phase": phase, "boundary": marker, "boundaryPid": rows[i][0], "verifiedEarlierRows": i,
    "seedPid": record["seedPid"], "freshPid": fresh, "rootId": record["rootId"],
    "matchedStartProofFinish": True
}, sort_keys=True) + "\n")
(root / "success-log.txt").write_text(raw[-1] + "\n")
output.write_text(json.dumps(record, sort_keys=True, indent=2) + "\n")
PY
  printf 'source=%s success log\nphase=%s\n' "$phase_tag" "$phase" > "$phase_dir/proof-source.txt"
}

capture_completed_proof() {
  if [[ "$mode" == move-x ]]; then
    capture_move_x_proof "$@"
  else
    capture_phase_proof "$@"
  fi
}

finish_move_x_pair() {
  python3 - "$context_dir" "$stopped_pid" "$main_component" "$app_id" <<'PY'
import json
import sys
from datetime import datetime
from pathlib import Path

root = Path(sys.argv[1])
live_pid = int(sys.argv[2])
component, package = sys.argv[3:]
seed_dir = root / "move-x-seed"
reopen_dir = root / "move-x-reopen"
seed = json.loads((seed_dir / "pro-context-move-x-receipt.json").read_text())
reopen = json.loads((reopen_dir / "pro-context-move-x-result.json").read_text())
seed_pid = seed["seedPid"]
reopen_pid = reopen["reopenPid"]
if any(type(pid) is not int or pid <= 0 for pid in (seed_pid, live_pid, reopen_pid)) or len({seed_pid, live_pid, reopen_pid}) != 3:
    raise SystemExit("Move X requires distinct seed, live stopped-host and reopen PIDs.")
if (root / "host-resumed.txt").read_text() != f"resumed component={component} pid={live_pid} seed={seed_pid}\n":
    raise SystemExit("Move X live resumed host receipt does not match.")
if (root / "force-stop.txt").read_text() != f"external force-stop package={package} before={live_pid} after=absent\n":
    raise SystemExit("Move X lacks exact live-stop and process-absence proof.")
ordered_receipts = (seed_dir / "started-utc.txt", seed_dir / "completed-utc.txt",
                    root / "host-started-utc.txt", root / "host-resumed-utc.txt",
                    root / "force-stopped-utc.txt", reopen_dir / "started-utc.txt",
                    reopen_dir / "completed-utc.txt")
ordered = [datetime.fromisoformat(path.read_text().strip().replace("Z", "+00:00")) for path in ordered_receipts]
if any(right < left for left, right in zip(ordered, ordered[1:])):
    raise SystemExit("Move X phase chronology is reversed.")
(reopen_dir / "app-pid.txt").write_text(str(reopen_pid) + "\n")
(root / "pid-chain.txt").write_text(f"seed={seed_pid} stoppedHost={live_pid} reopen={reopen_pid}\n")
(root / "result.json").write_text(json.dumps({
    **reopen, "result": "passed", "mode": "move-x",
    "stoppedHostPid": live_pid, "seedRevision": seed["rootRevision"],
    "actualLiveStopVerified": True, "absentBeforeFreshProcess": True,
    "ordinaryMethods": 0, "externalPhaseInvocations": 2
}, sort_keys=True, indent=2) + "\n")
PY
  printf 'move-x-seed=0\nexternal-live-stop=0\nmove-x-reopen=0\n' > "$context_dir/status.txt"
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


publication_stamp() {
  date -u +%Y-%m-%dT%H:%M:%S.%NZ > "$context_dir/$1.utc.txt"
  date -u +%s%N > "$context_dir/$1.ns.txt"
}

publication_raw_start_gate() {
  python3 - "$1" "$selector" <<'PY'
import re
import sys
from pathlib import Path
raw = Path(sys.argv[1]).read_text(encoding="utf-8", errors="strict").replace("\r", "")
selector = sys.argv[2]
lines = raw.splitlines()
if lines.count("GZ_PRO_CONTEXT_START=publish-seed") != 1:
    raise SystemExit("Held seed lacks exactly one explicit raw invocation start.")
pending = {}
starts = []
completions = []
for line in lines:
    if line.startswith("INSTRUMENTATION_STATUS: "):
        key, sep, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
        if sep:
            pending[key] = value
    elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        code = int(line.rsplit(" ", 1)[1])
        identity = pending.get("class", "") + "#" + pending.get("test", "")
        if code == 1:
            starts.append(identity)
        elif code in (0, -1, -2, -3, -4):
            completions.append((identity, code))
        pending = {}
if starts != [selector] or completions:
    raise SystemExit("Held seed needs one exact method start and no method completion: " + repr((starts, completions)))
if re.search(r"(?m)^(?:OK \(|INSTRUMENTATION_CODE: -1$|GZ_PRO_CONTEXT_EXIT=publish-seed:)", raw):
    raise SystemExit("Held seed completed before the external stop.")
PY
}

publication_held_gate() {
  python3 - "$context_dir/publish-seed" "$app_id" <<'PY'
import base64
import copy
import hashlib
import json
import re
import struct
import sys
from pathlib import Path
root = Path(sys.argv[1])
app = sys.argv[2]
def need(condition, detail):
    if not condition:
        raise SystemExit(detail)
def unique(pairs):
    value = {}
    for key, item in pairs:
        need(key not in value, "Duplicate JSON key: " + key)
        value[key] = item
    return value
def parse(raw):
    return json.loads(raw, object_pairs_hook=unique)
def decode(value):
    need(isinstance(value, str), "Raw proof value is not base64 text.")
    return base64.b64decode(value, validate=True)
def sha(raw):
    return hashlib.sha256(raw).hexdigest()
lines = (root / "held-log.txt").read_text(encoding="utf-8").splitlines()
rows = [line for line in lines if line.startswith(("publish-held-chunk=", "publish-held proof="))]
markers = [line for line in rows if line.startswith("publish-held proof=")]
need(len(markers) == 1 and rows[-1] == markers[0], "Expected exactly one final held marker after all chunks.")
marker = parse(markers[0][len("publish-held proof="):])
count = marker.get("chunks")
need(type(count) is int and 1 <= count <= 256, "Held proof chunk count exceeds its bound.")
chunks = []
for index, row in enumerate(rows[:-1]):
    match = re.fullmatch(r"publish-held-chunk=(\d+)/(\d+):([A-Za-z0-9+/=]+)", row)
    need(match is not None, "Malformed held proof chunk.")
    need(int(match[1]) == index and int(match[2]) == count, "Held chunks are missing, duplicated, or reordered.")
    need(1 <= len(match[3]) <= 1600, "Held proof chunk exceeds its log bound.")
    chunks.append(match[3])
need(len(chunks) == count, "Held chunk count disagrees with the one marker.")
raw = decode("".join(chunks))
need(0 < len(raw) <= 256 * 1024, "Held proof exceeds its durable-file bound.")
need(sha(raw) == marker.get("proofSha"), "Log bytes differ from the exact fsynced proof digest.")
proof = parse(raw)
need(proof.get("schema") == marker.get("schema") == 1, "Unknown publication proof schema.")
need(type(proof.get("seedPid")) is int and proof["seedPid"] > 0, "Missing real seed PID.")
for key in ("seedPid", "rootId", "hostComponent", "heldElapsedMs", "holdDeadlineElapsedMs"):
    need(proof.get(key) == marker.get(key), "Held marker identity mismatch: " + key)
need(proof["hostComponent"] == app + "/androidx.activity.ComponentActivity", "Held host is not the actual fixture ComponentActivity.")
for key in ("rootId", "ownerId", "nativeOwnerId"):
    need(isinstance(proof.get(key), str) and bool(proof[key]), "Missing ownership field: " + key)
for key in ("workId", "sourceRevision", "contentRevisionA", "contentRevisionB",
            "catalogRevisionA", "catalogRevisionB", "seedStartedElapsedMs", "armElapsedMs",
            "heldElapsedMs", "holdDeadlineElapsedMs"):
    need(type(proof.get(key)) is int and proof[key] >= 0, "Missing exact integral field: " + key)
need(proof["seedStartedElapsedMs"] <= proof["armElapsedMs"] <= proof["heldElapsedMs"] <
     proof["holdDeadlineElapsedMs"], "Invalid device hold chronology.")
need(proof["holdDeadlineElapsedMs"] - proof["heldElapsedMs"] == 180000, "Unexpected keepalive bound.")
need(proof["contentRevisionB"] == proof["contentRevisionA"] + 1, "B did not advance content exactly once.")
need(proof["catalogRevisionB"] == proof["catalogRevisionA"] + 1, "B is not the first catalog after A.")
for key in ("heldPublicationVerified", "firstSameRootPublication", "namedVerified", "originalsVerified"):
    need(proof.get(key) is True, "Missing held observation: " + key)
catalog_a = decode(proof["rawCatalogA"])
candidate = decode(proof["rawCandidate"])
previous = decode(proof["rawPrevious"])
pending = decode(proof["rawPending"])
need(catalog_a == previous and candidate != previous, "Previous is not exact A or B did not replace it.")
for key, blob in (("catalogASha", catalog_a), ("candidateSha", candidate),
                  ("previousSha", previous), ("pendingSha", pending)):
    need(sha(blob) == proof.get(key), "Raw publication digest mismatch: " + key)
transaction = parse(pending)
need(transaction == {"version": 1, "previous": sha(previous), "next": sha(candidate)},
     "Pending transaction does not bind the exact old and candidate catalog bytes.")
a_catalog, b_catalog = parse(catalog_a), parse(candidate)
need(set(a_catalog) == set(b_catalog) == {"version", "revision", "drafts", "retired", "active", "route"},
     "Unexpected catalog fields.")
for suffix, catalog in (("A", a_catalog), ("B", b_catalog)):
    need(catalog["version"] == 1 and catalog["route"] == "PRO" and
         catalog["drafts"] == [] and catalog["retired"] == [], "Catalog changed another route or owner.")
    need(catalog["revision"] == proof["catalogRevision" + suffix], "Catalog revision differs from proof.")
    row = catalog["active"]
    need(set(row) == {"id", "revision", "mode", "manifest", "owners", "modes"}, "Unexpected active row fields.")
    need(row["id"] == proof["rootId"] and row["revision"] == catalog["revision"] and
         row["mode"] == "PRO" and row["modes"] == ["PRO"], "Active root identity mismatch.")
    need(set(row["owners"]) == {proof["ownerId"], proof["nativeOwnerId"]} and len(row["owners"]) == 2,
         "Active root changed its native owners.")
    need(row["manifest"] == proof["manifest" + suffix], "Active manifest does not match immutable proof.")
manifests = []
for suffix in ("A", "B"):
    manifest_raw = decode(proof["manifestBytes" + suffix])
    need(sha(manifest_raw) == proof["manifest" + suffix], "Immutable manifest digest mismatch.")
    manifests.append(parse(manifest_raw))
ma, mb = manifests
need(set(ma) == set(mb) == {"version", "id", "mode", "pro", "records", "derivatives"},
     "Unexpected native root fields.")
need(ma["id"] == mb["id"] == proof["rootId"] and ma["mode"] == mb["mode"] == "PRO" and
     ma["version"] == mb["version"] and ma["derivatives"] == mb["derivatives"] == [],
     "The publication changed root ownership or introduced a linked derivative.")
pa, pb = ma["pro"], mb["pro"]
need(pa["owner"] == pb["owner"] == proof["ownerId"], "Native owner changed.")
need(pa["target"] == pb["target"] and pa["target"]["owner"] == proof["nativeOwnerId"] and
     pa["target"]["workId"] == proof["workId"], "Work target changed.")
need(pa["sourceRevision"] == pb["sourceRevision"] == proof["sourceRevision"], "Source revision changed.")
need(pa["contentRevision"] == proof["contentRevisionA"] and pb["contentRevision"] == proof["contentRevisionB"],
     "Content revisions do not bind the raw manifests.")
need(len(pa["history"]["undo"]) == len(pa["history"]["redo"]) == 1, "A lacks both complete history branches.")
expected_b = copy.deepcopy(pa)
expected_b["document"] = pb["document"]
expected_b["contentRevision"] += 1
expected_b["history"] = {"undo": pa["history"]["undo"] + [{
    "document": pa["document"], "selected": pa["selected"], "target": pa["target"], "reset": pa["reset"]
}], "redo": []}
expected_b["settledContext"]["contentRevision"] += 1
need(pb == expected_b, "B differs outside Current, one content clock, appended A history, cleared Redo and canonical view clock.")
view = pa["settledContext"]
need(view["target"] == {"kind": "group", "id": "68000000-0000-4000-8000-000000000005"} and
     view["tool"] == "MASK" and view["workId"] == proof["workId"] and
     view["sourceRevision"] == proof["sourceRevision"] and view["contentRevision"] == proof["contentRevisionA"],
     "A does not have the exact canonical Group/Mask owner context.")
need(set(view) == {"workId", "contentRevision", "sourceRevision", "target", "tool", "viewport"},
     "A's context has unavailable or unrecognized fields.")
def as_float(bits):
    return struct.unpack(">f", struct.pack(">i", bits))[0]
need(as_float(view["viewport"]["zoom"]) > 1 and as_float(view["viewport"]["x"]) != .5 and
     as_float(view["viewport"]["y"]) != .5, "A has no nondefault viewport.")
record_bytes = {}
for record in proof["records"]:
    blob = decode(record["raw"])
    need(record["sha"] not in record_bytes and sha(blob) == record["sha"], "Duplicate or corrupt immutable record.")
    record_bytes[record["sha"]] = blob
need(set(record_bytes) == set(ma["records"]) | set(mb["records"]), "Immutable record inventory is incomplete.")
def document(ref):
    blob = record_bytes[ref["sha"]]
    need(len(blob) == ref["bytes"], "Immutable record length differs from the manifest.")
    return parse(blob)
da, db = document(pa["document"]), document(pb["document"])
expected_doc = copy.deepcopy(da)
groups = [node for node in expected_doc["layerTree"] if node["id"] == proof["targetId"]]
need(len(groups) == 1 and groups[0]["kind"] == "group", "Expected exact top-level Group owner.")
mask = groups[0]["mask"]
need(mask["group"] == proof["targetId"] and mask["enabled"] is True and mask["inverted"] is False,
     "A is not the enabled normal Group mask.")
mask["inverted"] = True
need(db == expected_doc, "Candidate document changes more than the one owned mask inversion.")
need(document(pa["history"]["undo"][0]["document"]) == db, "A's old Undo is not the original inverted document.")
redo_doc = document(pa["history"]["redo"][0]["document"])
redo_expected = copy.deepcopy(da)
next(node for node in redo_expected["layerTree"] if node["id"] == proof["targetId"])["mask"]["enabled"] = False
need(redo_doc == redo_expected, "A's old Redo branch is not the distinct disabled-mask state.")
named = decode(proof["namedBytes"])
need(sha(named) == proof["namedSha"] == proof["namedVersion"], "Named original bytes lost exact custody.")
need(pa["target"]["name"] == proof["namedName"] and pa["target"]["saved"]["id"] == proof["namedId"] and
     pa["target"]["saved"]["version"] == proof["namedVersion"], "Named save target does not match its retained bytes.")
sources = proof["sources"]
need(len(sources) == 4 and len({row["uri"] for row in sources}) == 4, "Missing four distinct original sources.")
need([row["uri"] for row in sources] == [layer["uri"] for layer in da["layers"]], "Original URIs differ from Current.")
for source in sources:
    blob = decode(source["originalBytes"])
    need(len(blob) == source["bytes"] and sha(blob) == source["sha"], "Original-source byte proof mismatch.")
(root / "held-proof.raw.json").write_bytes(raw)
(root / "held-proof.json").write_text(json.dumps(proof, sort_keys=True, indent=2) + "\n")
(root / "held-marker.json").write_text(json.dumps(marker, sort_keys=True, indent=2) + "\n")
for name, blob in (("catalog-a.json", catalog_a), ("candidate.json", candidate),
                   ("previous.json", previous), ("pending.json", pending)):
    (root / name).write_bytes(blob)
(root / "held-proof-gates.txt").write_text(
    "chunk-order=0\nfsynced-byte-digest=0\nraw-transaction=0\nexact-first-b=0\nhistory-context=0\nnamed-originals=0\n")
PY
}

publication_component_resumed() {
  timeout 10s adb shell -T dumpsys activity activities | tr -d '\r' |
    tee "$context_dir/publish-seed/resumed-activity.txt" | awk -v component="$publication_component" '
      /[Rr]esumedActivity[:=]/ {
        for (i = 1; i <= NF; i++) if ($i == component) resumed = 1
      }
      END { exit !resumed }'
}

publication_pair() {
  local phase_dir="$context_dir/publish-seed" dispatch_status=0 raw_status=0
  local deadline marker_count seed_pid observed hold_deadline uptime_ms terminal_status=0
  mkdir -p "$phase_dir"
  printf 'selector=%s\nargument=proContextPhase\nphase=publish-seed\n' "$selector" > "$phase_dir/invocation.txt"
  timeout 8s adb logcat -c > "$phase_dir/logcat-clear.txt" 2>&1 ||
    fail "Could not clear logs before the held-publication seed."
  printf '0\n' > "$phase_dir/logcat-clear.exit-code.txt"
  : > "$phase_dir/held-log.txt"
  # Continuously consume the complete bounded proof, rather than trusting ring retention.
  adb logcat -v raw -s GzProContext:I > "$phase_dir/held-log.txt" 2> "$phase_dir/logcat.stderr.txt" &
  logcat_pid=$!
  publication_remote="$(timeout 10s adb shell -T -n mktemp -d /data/local/tmp/gz-pro-publish.XXXXXXXX | tr -d '\r')" ||
    fail "Could not allocate the one held-seed launcher."
  [[ "$publication_remote" =~ ^/data/local/tmp/gz-pro-publish\.[A-Za-z0-9]{8}$ ]] ||
    fail "Unexpected held-seed guest directory."
  printf '%s\n' "$publication_remote" > "$phase_dir/guest-directory.txt"
  timeout 10s adb shell -T -n "command -v setsid && command -v am" \
    > "$phase_dir/guest-launch-readiness.txt" 2>&1 || fail "Missing async guest launcher."
  cat > "$phase_dir/guest-instrumentation.sh" <<'GUEST'
#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
result=1
printf '%s\n' "$$" > "$folder/launcher.pid"
date -u +%Y-%m-%dT%H:%M:%SZ > "$folder/started-utc.txt"
{
  printf 'GZ_PRO_CONTEXT_START=publish-seed\n'
  /system/bin/am instrument -w -r -e class "$1" -e proContextPhase publish-seed "$2"
  result=$?
  printf '\nGZ_PRO_CONTEXT_EXIT=publish-seed:%s\n' "$result"
} > "$folder/instrumentation.txt" 2> "$folder/launch.stderr.txt"
date -u +%Y-%m-%dT%H:%M:%SZ > "$folder/completed-utc.txt"
printf '%s\n' "$result" > "$folder/terminal.partial" && mv "$folder/terminal.partial" "$folder/terminal.txt"
GUEST
  timeout 15s adb push "$phase_dir/guest-instrumentation.sh" "$publication_remote/instrument.sh" \
    > "$phase_dir/guest-script-push.txt" 2>&1 || fail "Could not transfer the held-seed launcher."
  publication_stamp seed-dispatch
  publication_seed_live=true
  # Dispatch once. Never repeat an ambiguous transport result.
  timeout 10s adb shell -T -n \
    "setsid /system/bin/sh '$publication_remote/instrument.sh' '$selector' '$runner' </dev/null >'$publication_remote/launcher.txt' 2>&1 &" \
    > "$phase_dir/guest-dispatch.txt" 2>&1 || dispatch_status=$?
  printf '%s\n' "$dispatch_status" > "$phase_dir/guest-dispatch.exit-code.txt"
  deadline=$((SECONDS + 240))
  while ((SECONDS < deadline)); do
    marker_count="$(grep -c '^publish-held proof=' "$phase_dir/held-log.txt" || true)"
    if [[ "$marker_count" == 1 ]]; then break; fi
    [[ "$marker_count" == 0 ]] || fail "More than one held publication marker was emitted."
    if timeout 6s adb shell -T -n "test -s '$publication_remote/terminal.txt'" >/dev/null 2>&1; then
      timeout 8s adb exec-out cat "$publication_remote/instrumentation.txt" > "$phase_dir/instrumentation.txt" 2>&1 || true
      fail "The seed terminated before its first full-B held publication."
    fi
    sleep .25
  done
  [[ "$marker_count" == 1 ]] || fail "Timed out before the first full-B held publication; inspect held-log and guest raw."
  publication_stamp held-observed
  publication_held_gate
  seed_pid="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["seedPid"])' "$phase_dir/held-proof.json")"
  publication_component="$app_id/androidx.activity.ComponentActivity"
  printf '%s\n' "$seed_pid" > "$phase_dir/app-pid.txt"
  hold_deadline="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["holdDeadlineElapsedMs"])' "$phase_dir/held-proof.json")"
  timeout 10s adb exec-out cat "$publication_remote/instrumentation.txt" \
    > "$phase_dir/before-stop-instrumentation.txt" 2> "$phase_dir/before-stop-retrieval.stderr.txt" ||
    fail "Could not read the exact running seed's raw method start."
  publication_raw_start_gate "$phase_dir/before-stop-instrumentation.txt"
  observed="$(host_pid)" || fail "Could not inspect the held app PID."
  [[ "$observed" == "$seed_pid" ]] || fail "Held marker PID $seed_pid is not the one live app PID: $observed."
  publication_component_resumed || fail "The actual held ComponentActivity is not resumed."
  sleep .25
  [[ "$(host_pid)" == "$seed_pid" ]] || fail "Held process changed during the resumed-activity check."
  publication_component_resumed || fail "Held ComponentActivity lost resumed state before stop."
  publication_stamp live-resumed
  printf 'resumed component=%s pid=%s\n' "$publication_component" "$seed_pid" > "$phase_dir/host-resumed.txt"
  uptime_ms="$(timeout 8s adb shell -T cat /proc/uptime | tr -d '\r' | awk '{printf "%.0f\n", $1 * 1000}')" ||
    fail "Could not verify that the observer keepalive is still live."
  [[ "$uptime_ms" =~ ^[0-9]+$ ]] || fail "The guest hold clock is not numeric."
  ((uptime_ms + 30000 < hold_deadline)) ||
    fail "The held observer lacks 30 seconds for the final PID check and bounded external stop."
  printf '%s\n' "$uptime_ms" > "$phase_dir/pre-stop-guest-uptime-ms.txt"
  [[ "$(host_pid)" == "$seed_pid" ]] || fail "The marker process is absent immediately before force-stop."
  ! grep -q '^publish-observer-failed:' "$phase_dir/held-log.txt" ||
    fail "The publication observer failed before external termination."
  publication_stamp force-stop-start
  timeout 15s adb shell -T am force-stop "$app_id" > "$context_dir/force-stop-command.txt" 2>&1 ||
    fail "The external held-process force-stop failed."
  publication_stamp force-stop-return
  if ! observed="$(wait_for_stop)"; then
    fail "The exact held app PID remains after force-stop: $observed."
  fi
  publication_stamp pid-absent
  publication_seed_live=false
  printf 'external force-stop package=%s before=%s after=absent\n' "$app_id" "$seed_pid" > "$context_dir/force-stop.txt"
  deadline=$((SECONDS + 30))
  while ((SECONDS < deadline)); do
    if timeout 5s adb shell -T -n "test -s '$publication_remote/terminal.txt'" >/dev/null 2>&1; then break; fi
    sleep .25
  done
  timeout 10s adb exec-out cat "$publication_remote/instrumentation.txt" \
    > "$phase_dir/instrumentation.txt" 2> "$phase_dir/guest-stdout-retrieval.stderr.txt" || raw_status=$?
  timeout 8s adb exec-out cat "$publication_remote/terminal.txt" \
    > "$phase_dir/guest-terminal.txt" 2> "$phase_dir/guest-terminal-retrieval.stderr.txt" || terminal_status=$?
  timeout 8s adb exec-out cat "$publication_remote/launch.stderr.txt" > "$phase_dir/launch.stderr.txt" 2>&1 || true
  for witness in launcher.txt launcher.pid started-utc.txt completed-utc.txt; do
    timeout 8s adb exec-out cat "$publication_remote/$witness" > "$phase_dir/guest-$witness" 2>&1 || true
  done
  stop_logcat
  [[ "$raw_status" == 0 && "$terminal_status" == 0 ]] ||
    fail "Could not retain the aborted seed's raw output and actual guest terminal."
  # Recheck the complete stream for duplicates, truncation or an observer timeout.
  publication_held_gate
  python3 - "$phase_dir" "$selector" <<'PY'
import json
import re
import sys
from pathlib import Path
root = Path(sys.argv[1])
selector = sys.argv[2]
raw = (root / "instrumentation.txt").read_text().replace("\r", "")
lines = raw.splitlines()
proof = json.loads((root / "held-proof.json").read_text())
if lines.count("GZ_PRO_CONTEXT_START=publish-seed") != 1:
    raise SystemExit("Aborted seed has no unique explicit start.")
pending, starts, completions = {}, [], []
for line in lines:
    if line.startswith("INSTRUMENTATION_STATUS: "):
        key, sep, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
        if sep:
            pending[key] = value
    elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        code = int(line.rsplit(" ", 1)[1])
        identity = pending.get("class", "") + "#" + pending.get("test", "")
        if code == 1:
            starts.append(identity)
        elif code in (0, -1, -2, -3, -4):
            completions.append((identity, code))
        pending = {}
if starts != [selector] or completions:
    raise SystemExit("Stopped seed must retain one exact test start and no successful/failed test completion.")
if re.search(r"(?m)^(?:OK \(|INSTRUMENTATION_CODE: -1$)", raw):
    raise SystemExit("The intentionally stopped seed was reported as an ordinary successful run.")
interruptions = [line for line in lines if re.search(
    r"(?:INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|shortMsg=.*(?:crash|kill|abort)|Process crashed)",
    line, re.IGNORECASE)]
if not interruptions:
    raise SystemExit("The raw seed has no actual instrumentation interruption reason.")
terminal_text = (root / "guest-terminal.txt").read_text().strip()
if not re.fullmatch(r"-?\d+", terminal_text):
    raise SystemExit("Missing actual aborted-seed guest shell result.")
terminal = int(terminal_text)
exits = [line for line in lines if line.startswith("GZ_PRO_CONTEXT_EXIT=")]
if exits != ["GZ_PRO_CONTEXT_EXIT=publish-seed:" + str(terminal)]:
    raise SystemExit("Aborted guest shell result differs from its exact raw terminal marker.")
if "publish-observer-failed:" in (root / "held-log.txt").read_text():
    raise SystemExit("The held observer failed instead of being externally stopped.")
identity = {key: proof[key] for key in ("seedPid", "rootId", "ownerId", "nativeOwnerId", "workId",
    "sourceRevision", "contentRevisionA", "contentRevisionB", "catalogRevisionA", "catalogRevisionB")}
(root / "aborted-proof.json").write_text(json.dumps({
    "result": "expected-external-abort", "method": selector, "argument": "proContextPhase=publish-seed",
    "starts": 1, "testCompletions": 0, "normalSuccess": False,
    "guestShellExit": terminal, "interruptionReasons": interruptions,
    "actualLiveStopVerified": True, **identity
}, sort_keys=True, indent=2) + "\n")
PY
  publication_stamp reopen-dispatch
  run_phase publish-reopen
  publication_stamp reopen-completed
  timeout 10s adb logcat -d -v raw -s GzProContext:I \
    > "$context_dir/publish-reopen/success-log.txt" 2> "$context_dir/publish-reopen/success-log.stderr.txt" ||
    fail "Could not capture the fresh publication recovery proof."
  isolate_reopen_proof "$context_dir/publish-reopen"
  python3 - "$context_dir" <<'PY'
import hashlib
import json
import sys
from pathlib import Path
root = Path(sys.argv[1])
seed = json.loads((root / "publish-seed/held-proof.json").read_text())
aborted = json.loads((root / "publish-seed/aborted-proof.json").read_text())
lines = (root / "publish-reopen/success-log.txt").read_text().splitlines()
records = [line for line in lines if line.startswith(("publish-reopen proof=", "publish-held proof="))]
if len(records) != 1 or not records[0].startswith("publish-reopen proof="):
    raise SystemExit("Fresh recovery must emit exactly one independent proof after ordinary completion.")
fresh = json.loads(records[0][len("publish-reopen proof="):])
pid = fresh.get("reopenPid")
if type(pid) is not int or pid <= 0 or pid == seed["seedPid"]:
    raise SystemExit("Expected two distinct held-seed and fresh-recovery process IDs.")
fields = ("seedPid", "rootId", "ownerId", "nativeOwnerId", "workId", "sourceRevision",
          "catalogRevisionA", "catalogRevisionB", "targetId", "hostComponent")
for key in fields:
    if fresh.get(key) != seed.get(key):
        raise SystemExit("Fresh recovery belongs to a different held candidate: " + key)
proof_sha = hashlib.sha256((root / "publish-seed/held-proof.raw.json").read_bytes()).hexdigest()
if fresh.get("heldProofSha") != proof_sha:
    raise SystemExit("Fresh recovery did not read the exact fsynced held proof.")
observations = ("heldPublicationVerified", "rawBeforeRecoveryVerified", "rollbackExactA",
    "firstEditWithoutReselection", "undoRestored", "pngVerified", "namedVerified", "originalsVerified")
for key in observations:
    if fresh.get(key) is not True:
        raise SystemExit("Missing fresh publication observation: " + key)
if type(fresh.get("restoredRevision")) is not int or fresh["restoredRevision"] < seed["catalogRevisionA"]:
    raise SystemExit("Missing actual mounted restored generation.")
if type(fresh.get("finalRevision")) is not int or fresh["finalRevision"] <= fresh["restoredRevision"]:
    raise SystemExit("Fresh edit and Undo did not publish later generations.")
if type(fresh.get("rawCheckedElapsedMs")) is not int or fresh["rawCheckedElapsedMs"] <= seed["heldElapsedMs"]:
    raise SystemExit("Fresh raw inspection does not follow the seed hold.")
events = ("seed-dispatch", "held-observed", "live-resumed", "force-stop-start",
          "force-stop-return", "pid-absent", "reopen-dispatch", "reopen-completed")
ordered = [int((root / (event + ".ns.txt")).read_text()) for event in events]
if any(right <= left for left, right in zip(ordered, ordered[1:])):
    raise SystemExit("External stop and fresh invocation timestamps are not strictly ordered.")
identity = {key: seed[key] for key in ("seedPid", "rootId", "ownerId", "nativeOwnerId", "workId",
    "sourceRevision", "contentRevisionA", "contentRevisionB", "catalogRevisionA", "catalogRevisionB")}
(root / "chronology.json").write_text(json.dumps({
    **identity, "reopenPid": pid, "eventsUnixNs": dict(zip(events, ordered)),
    "heldElapsedMs": seed["heldElapsedMs"], "holdDeadlineElapsedMs": seed["holdDeadlineElapsedMs"],
    "preStopGuestUptimeMs": int((root / "publish-seed/pre-stop-guest-uptime-ms.txt").read_text()),
    "actualLiveStopVerified": True, "absentBeforeFreshProcess": True
}, sort_keys=True, indent=2) + "\n")
(root / "publish-reopen/pro-context-result.json").write_text(json.dumps(fresh, sort_keys=True, indent=2) + "\n")
(root / "publish-reopen/app-pid.txt").write_text(str(pid) + "\n")
(root / "pid-chain.txt").write_text(f"heldSeed={seed['seedPid']} externallyStopped={seed['seedPid']} reopen={pid}\n")
(root / "result.json").write_text(json.dumps({
    "result": "passed", "mode": "publication", **identity, "reopenPid": pid,
    "restoredRevision": fresh["restoredRevision"], "finalRevision": fresh["finalRevision"],
    "targetId": fresh["targetId"], "ordinaryMethods": 0, "externalPhaseInvocations": 2,
    **{key: fresh[key] for key in observations}
}, sort_keys=True, indent=2) + "\n")
PY
  printf 'held-publication=0\nexternal-live-stop=0\nexpected-abort=0\nreopen=0\n' > "$context_dir/status.txt"
}

if [[ "$mode" == publication ]]; then
  publication_pair
  exit 0
fi

timeout 30s adb shell -T pm clear "$app_id" | tr -d '\r' | tee "$context_dir/pre-seed-clear.txt"
grep -Fxq Success "$context_dir/pre-seed-clear.txt" || fail "Could not clear the Pro target before the seed."
run_phase "$seed_phase"
seed_dir="$context_dir/$seed_phase"
reopen_dir="$context_dir/$reopen_phase"
capture_completed_proof "$seed_phase" "$seed_dir/$seed_name"
seed_pid="$(python3 - "$seed_dir/$seed_name" <<'PY'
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
printf '%s\n' "$seed_pid" > "$seed_dir/app-pid.txt"
if ! wait_for_stop > "$seed_dir/after-instrumentation-pid.txt"; then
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
if [[ "$mode" == move-x ]]; then
  main_is_resumed && [[ "$(host_pid)" == "$stopped_pid" ]] ||
    fail "The recorded live MainActivity changed before the Move X force-stop."
fi
timeout 15s adb shell -T am force-stop "$app_id" > "$context_dir/force-stop-command.txt" 2>&1
if ! after_pid="$(wait_for_stop)"; then
  launch_diagnostics
  fail "The externally stopped Pro host remains present: $after_pid."
fi
printf 'external force-stop package=%s before=%s after=%s\n' \
  "$app_id" "$stopped_pid" "${after_pid:-absent}" | tee "$context_dir/force-stop.txt"
date -u +%Y-%m-%dT%H:%M:%SZ > "$context_dir/force-stopped-utc.txt"
run_phase "$reopen_phase"
capture_completed_proof "$reopen_phase" "$reopen_dir/$reopen_name"
if [[ "$mode" == move-x ]]; then
  finish_move_x_pair
  exit 0
fi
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
