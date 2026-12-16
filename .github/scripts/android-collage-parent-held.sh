#!/usr/bin/env bash
set -euo pipefail

fail() {
  printf '%s\n' "$*" >&2
  exit 1
}

usage() {
  echo 'Usage: android-collage-parent-held.sh --apk APP --test-apk TEST --receipts DIR' >&2
  exit 2
}

apk=
test_apk=
receipts=
while (( $# )); do
  (( $# >= 2 )) || usage
  case "$1" in
    --apk) [[ -z "$apk" ]] || usage; apk=$2 ;;
    --test-apk) [[ -z "$test_apk" ]] || usage; test_apk=$2 ;;
    --receipts) [[ -z "$receipts" ]] || usage; receipts=$2 ;;
    *) usage ;;
  esac
  shift 2
done
[[ -s "$apk" && -s "$test_apk" && -n "$receipts" ]] || usage

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
guest="$script_dir/android-collage-parent-held-guest.sh"
evidence="$script_dir/android-collage-parent-held-evidence.py"
converter="$script_dir/android-instrumentation-receipt.py"
[[ -r "$guest" && -r "$evidence" && -r "$converter" ]] ||
  fail 'The S03 guest adapter, evidence tool and stock receipt converter are required.'
[[ "$(git hash-object --no-filters -- "$converter")" == 788062131dd6045f37009023d2ed5c8186ca0cbe ]] ||
  fail 'Expected the stock Android instrumentation receipt converter.'
# shellcheck source=android-collage-parent-held-guest.sh
source "$guest"
for function_name in parent_phase_dispatch parent_phase_terminal parent_phase_collect; do
  declare -F "$function_name" >/dev/null || fail "Missing guest adapter function: $function_name"
done

selector='com.greenezone.gzphotoeditor.AndroidCollageRootRecoveryTest#resumesNamedLayoutHistoryAfterFreshMountAndRejectsAChangedOriginal'
mkdir -p -- "$receipts"
seed="$receipts/seed"
resume="$receipts/resume"
[[ ! -e "$resume" && ! -L "$resume" ]] || fail 'Resume receipts already exist.'
mkdir -- "$seed" || fail 'Seed receipts already exist.'
printf '%s\n' "$selector" > "$receipts/methods.csv"

sdk_tools="${ANDROID_HOME:?ANDROID_HOME must identify the installed SDK}/build-tools/36.0.0"
"$sdk_tools/apksigner" verify --verbose --print-certs --min-sdk-version 29 "$apk" \
  > "$receipts/app-signature.txt" 2>&1
"$sdk_tools/apksigner" verify --verbose --print-certs "$test_apk" \
  > "$receipts/test-signature.txt" 2>&1
sha256sum -- "$apk" "$test_apk" > "$receipts/observed-apks.sha256"
if [[ -f "$receipts/apks.sha256" ]]; then
  cmp -s <(awk '{print $1}' "$receipts/apks.sha256") \
    <(awk '{print $1}' "$receipts/observed-apks.sha256") ||
    fail 'The supplied APKs differ from the signed input manifest.'
else
  cp -- "$receipts/observed-apks.sha256" "$receipts/apks.sha256"
fi
app="$("$sdk_tools/aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$sdk_tools/aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app" =~ ^com\.greenezone\.gzphotoeditor\.phonetest\.v[0-9]+$ && "$test_id" == "$app.test" ]] ||
  fail 'The signed phone-test application and instrumentation package identities differ.'
component="$test_id/androidx.test.runner.AndroidJUnitRunner"
printf '%s\n' "$app" "$test_id" "$component" > "$receipts/packages.txt"

export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
[[ "$ANDROID_SERIAL" == emulator-5554 ]] || fail 'Expected the stock CI emulator at emulator-5554.'

guest_prop() {
  timeout 15s adb shell -T getprop "$1" | tr -d '\r'
}

current_user() {
  timeout 10s adb shell -T cmd activity get-current-user | tr -d '\r'
}

timeout 30s adb wait-for-device
[[ "$(timeout 10s adb get-state)" == device && "$(guest_prop ro.kernel.qemu)" == 1 ]] ||
  fail 'The stock emulator is unavailable.'
api="$(guest_prop ro.build.version.sdk)"
printf '%s\n' "$api" > "$receipts/api-level.txt"
[[ "$api" == "${GZ_SHARD_API:-$api}" ]] || fail 'The actual guest API differs from the assigned tier.'
case "$api" in
  29)
    setup_script="$script_dir/android-test-with-receipts.sh"
    [[ "$(git hash-object --no-filters -- "$setup_script")" == 325d691689f5bf4c3367c6c0ea676cf18537b1fd ]] || fail 'Expected the stock API29 guest-only setup script.'
    GZ_CI_HEAP_MIB=256 bash "$setup_script" --pilot-guest-only \
      2>&1 | tee "$receipts/guest-setup.txt"
    expected_heap=256m
    ;;
  35) expected_heap=192m ;;
  *) fail "Unsupported guest API: $api" ;;
esac
[[ "$(guest_prop ro.build.version.sdk)" == "$api" && "$(guest_prop sys.boot_completed)" == 1 ]] ||
  fail 'Guest setup did not return the expected booted API.'
heap="$(guest_prop dalvik.vm.heapgrowthlimit)"
printf '%s\n' "$heap" > "$receipts/heap.txt"
[[ "$heap" == "$expected_heap" ]] || fail "Expected API $api heap growth limit $expected_heap."

user="$(current_user)"
[[ "$user" =~ ^(0|[1-9][0-9]*)$ ]] || fail 'Expected one numeric foreground Android user.'
timeout 15s adb shell -T pm list packages -u --user "$user" | tr -d '\r' \
  > "$receipts/preinstall-packages.txt"
grep -Fxq 'package:android' "$receipts/preinstall-packages.txt" ||
  fail 'The package inventory did not establish a valid Android user.'
for package in "$app" "$test_id"; do
  if grep -Fxq "package:$package" "$receipts/preinstall-packages.txt"; then
    fail "The signed package already exists for Android user $user: $package"
  fi
done
timeout 180s adb install --user "$user" "$apk" 2>&1 | tee "$receipts/app-install.txt"
grep -Fxq Success "$receipts/app-install.txt" || fail 'App install was not acknowledged.'
timeout 180s adb install --user "$user" "$test_apk" 2>&1 | tee "$receipts/test-install.txt"
grep -Fxq Success "$receipts/test-install.txt" || fail 'Test install was not acknowledged.'

installed_pair() {
  local package path instrumentation
  [[ "$(current_user)" == "$user" ]] || fail 'The active Android user changed.'
  for package in "$app" "$test_id"; do
    path="$(timeout 15s adb shell -T pm path --user "$user" "$package" | tr -d '\r')"
    [[ "$path" =~ ^package:[^[:space:]]+\.apk$ ]] || fail "Expected one installed APK path: $package"
    printf '%s %s\n' "$package" "$path"
  done
  instrumentation="$(timeout 15s adb shell -T pm list instrumentation "$app" | tr -d '\r')"
  grep -Fxq "instrumentation:$component (target=$app)" <<< "$instrumentation" ||
    fail 'Expected the installed AndroidJUnitRunner target.'
  printf 'instrumentation:%s (target=%s)\n' "$component" "$app"
}

installed_pair > "$receipts/installed-pair.txt"
app_uid="$(timeout 15s adb shell -T pm list packages -U --user "$user" "$app" | tr -d '\r' |
  awk -v name="package:$app" '$1 == name && $2 ~ /^uid:[0-9]+$/ { print substr($2, 5) }')"
[[ "$app_uid" =~ ^[1-9][0-9]*$ ]] && (( app_uid / 100000 == user )) ||
  fail 'Could not bind the installed app UID to the active Android user.'
printf '%s\n' "$user" > "$receipts/android-user.txt"
printf '%s\n' "$app_uid" > "$receipts/app-uid.txt"

verify_stock_home() {
  local launcher=com.google.android.apps.nexuslauncher
  local short_home="$launcher/.NexusLauncherActivity"
  local full_home="$launcher/$launcher.NexusLauncherActivity"
  local resolved_home focus previous= relaunched=false sample
  resolved_home="$(timeout 7s adb shell -T cmd package resolve-activity --components --user "$user" \
    -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r')"
  [[ "$resolved_home" == "$short_home" || "$resolved_home" == "$full_home" ]] ||
    fail 'Expected the stock NexusLauncher Home activity.'
  printf 'Resolved Home: %s\n' "$resolved_home"
  for sample in {1..6}; do
    focus="$(timeout 4s adb shell -T dumpsys -t 2 window displays | tr -d '\r' | awk '
      /^[[:space:]]*Display: mDisplayId=/ { display0 = ($0 ~ /mDisplayId=0([[:space:]]|$)/) }
      display0 && /^[[:space:]]*mCurrentFocus=/ {
        sub(/^[[:space:]]*mCurrentFocus=/, "")
        print
      }
    ')" || focus=
    printf 'Home focus sample %s: %s\n' "$sample" "${focus:-unavailable}"
    if [[ "$focus" == *"Application Not Responding: $launcher}" ]]; then
      [[ "$relaunched" == false ]] || fail 'The stock Home ANR remains after launcher recovery.'
      relaunched=true
      previous=
      timeout 4s adb logcat -d -b events -v threadtime -s am_anr | grep -F "$launcher" | tail -n 8 || true
      timeout 5s adb shell -T am force-stop --user "$user" "$launcher"
      timeout 8s adb shell -T am start -W --user "$user" \
        -a android.intent.action.MAIN -c android.intent.category.HOME -n "$resolved_home"
    elif [[ "$focus" == *" $short_home}" || "$focus" == *" $full_home}" ]]; then
      if [[ "$focus" == "$previous" ]]; then
        printf 'Stock Home input focus verified. Launcher restarted: %s\n' "$relaunched"
        return
      fi
      previous="$focus"
    else
      previous=
    fi
    sleep 1
  done
  fail 'The API 35 guest did not reach stable stock Home input focus.'
}

if [[ "$api" == 29 ]]; then
  for package in "$test_id" "$app"; do
    verification="$(timeout 180s adb shell -T cmd package compile -m verify "$package" | tr -d '\r')"
    printf 'Package verifier %s: %s\n' "$package" "$verification" |
      tee -a "$receipts/pre-instrumentation-dex-verification.txt"
    grep -Fxq Success <<< "$verification" || fail "Package DEX verification was not acknowledged: $package"
  done
else
  verify_stock_home 2>&1 | tee "$receipts/home-readiness.txt"
  {
    for sample in 1 2 3; do
      [[ "$(timeout 10s adb shell -T echo gz-shell-ready | tr -d '\r')" == gz-shell-ready &&
         "$(current_user)" == "$user" ]] || fail 'The non-PTY shell or Android user changed.'
      printf 'Non-PTY shell and ActivityManager sample %s: user %s\n' "$sample" "$user"
      if [[ "$sample" != 3 ]]; then sleep 2; fi
    done
  } 2>&1 | tee "$receipts/ordinary-shell-readiness.txt"
  legacy="$(timeout 15s adb shell -T -x -n \
    'printf "GZ_SHARD_PROBE\n"; cmd activity get-current-user; printf "GZ_SHARD_PROBE_EXIT=%s\n" "$?"; exit 37' |
    tr -d '\r')"
  printf '%s\n' "$legacy" > "$receipts/ordinary-legacy-shell-readiness.txt"
  [[ "$legacy" == "$(printf 'GZ_SHARD_PROBE\n%s\nGZ_SHARD_PROBE_EXIT=0' "$user")" ]] ||
    fail 'The non-PTY legacy shell did not prove ordinary ActivityManager readiness.'
fi

attempt="$(python3 -c 'from uuid import uuid4; print(uuid4().hex)')"
[[ "$attempt" =~ ^[a-f0-9]{32}$ ]] || fail 'Could not allocate an exact attempt token.'
printf '%s\n' "$attempt" > "$receipts/attempt.txt"
attempt_dir="files/collage-parent-$attempt"

if [[ "$api" == 29 ]]; then
  # Prove that API29 logcat epoch values use the realtime clock sampled for the stop.
  before="$(timeout 5s adb shell -T toybox date +%s.%N | tr -d '\r')"
  timeout 5s adb shell -T log -p i -t GZCollageParentClock "$attempt" \
    > "$receipts/api29-epoch-probe.stdout.txt" 2> "$receipts/api29-epoch-probe.stderr.txt"
  after="$(timeout 5s adb shell -T toybox date +%s.%N | tr -d '\r')"
  printf '%s\n%s\n' "$before" "$after" > "$receipts/api29-epoch-probe-clock.txt"
  timeout 8s adb logcat -d -b main -v epoch -s GZCollageParentClock:I '*:S' \
    > "$receipts/api29-epoch-probe-logcat.txt"
  python3 - "$before" "$after" "$attempt" "$receipts/api29-epoch-probe-logcat.txt" <<'PY'
from decimal import Decimal
from pathlib import Path
import re
import sys

before, after, attempt, log = sys.argv[1:]
if not all(re.fullmatch(r"[0-9]{10}\.[0-9]{9}", s) for s in (before, after)):
    raise SystemExit("API29 guest date did not supply precision realtime.")
events = re.findall(
    rf"^\s*([0-9]{{10}}\.[0-9]{{3}})\s+[0-9]+\s+[0-9]+\s+I\s+"
    rf"GZCollageParentClock\s*:\s*{re.escape(attempt)}[ \t]*$",
    Path(log).read_text(encoding="utf-8"), re.MULTILINE,
)
if len(events) != 1 or not Decimal(before) - Decimal("0.001") <= Decimal(events[0]) <= Decimal(after):
    raise SystemExit("API29 logcat did not prove effective epoch logging against guest realtime.")
PY
fi

active_phase=
collection_attempted=false
logcat_pid=
cleanup() {
  local result=$?
  trap - EXIT
  set +e
  if [[ -n "$active_phase" && "$collection_attempted" == false ]]; then
    parent_phase_collect "$api" "$active_phase" 5 \
      > "$active_phase/failure-collection.txt" 2>&1
    printf '%s\n' "$?" > "$active_phase/failure-collection-status.txt"
  fi
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null
    wait "$logcat_pid" 2>/dev/null
  fi
  exit "$result"
}
trap cleanup EXIT

logcat_args=(-b main -b system -b events -v epoch -s
  GZCollageParentRoot:I ActivityManager:I am_kill:I Zygote:I '*:S')
adb logcat "${logcat_args[@]}" > "$seed/live-logcat.txt" 2> "$seed/live-logcat.stderr.txt" &
logcat_pid=$!

active_phase=$seed
parent_phase_dispatch "$api" parent-held-seed "$user" "$component" "$selector" "$attempt" "$seed" ||
  fail 'The sole seed dispatch failed or remained ambiguous.'

assert_seed_pending() {
  local terminal=0
  parent_phase_terminal "$api" "$seed" || terminal=$?
  case "$terminal" in
    1) ;;
    0) fail 'The seed runner reached a terminal before the deliberate stop.' ;;
    *) fail 'The seed runner terminal probe was ambiguous.' ;;
  esac
}

ready_epoch=
ready_pid=
candidate_sha=
predecessor_sha=
ready_message=
record_re='^[[:space:]]*([0-9]{10}\.[0-9]{3})[[:space:]]+([1-9][0-9]*)[[:space:]]+[0-9]+[[:space:]]+I[[:space:]]+GZCollageParentRoot[[:space:]]*:[[:space:]]+(PARENT_ROOT_HELD .*)$'
marker_re="^PARENT_ROOT_HELD attempt=$attempt pid=([1-9][0-9]*) owner=([0-9a-f-]{36}) predecessorRevision=([0-9]+) candidateRevision=([0-9]+) predecessorVersion=([a-f0-9]{64}) candidateVersion=([a-f0-9]{64})$"
read_ready_log() {
  local source="${1:-$seed/live-logcat.txt}"
  local line epoch logger_pid message count=0
  while IFS= read -r line; do
    line="${line%$'\r'}"
    if [[ "$line" == *"PARENT_ROOT_ABORT attempt=$attempt pid="* ]]; then
      fail 'The matching seed observer reported an abort.'
    fi
    [[ "$line" == *"PARENT_ROOT_HELD attempt=$attempt "* ]] || continue
    [[ "$line" =~ $record_re ]] || fail 'The authoritative ready log did not have epoch format.'
    epoch="${BASH_REMATCH[1]}"
    logger_pid="${BASH_REMATCH[2]}"
    message="${BASH_REMATCH[3]}"
    [[ "$message" =~ $marker_re ]] || fail 'The authoritative ready log did not match the attempt.'
    [[ "${BASH_REMATCH[1]}" == "$logger_pid" && "${BASH_REMATCH[5]}" != "${BASH_REMATCH[6]}" ]] ||
      fail 'The authoritative ready log did not identify the writer and distinct transaction versions.'
    ready_epoch=$epoch
    ready_pid=$logger_pid
    predecessor_sha="${BASH_REMATCH[5]}"
    candidate_sha="${BASH_REMATCH[6]}"
    ready_message=$message
    count=$((count + 1))
  done < "$source"
  (( count <= 1 )) || fail 'Multiple authoritative ready logs were found for the seed attempt.'
  (( count == 1 ))
}

ready_wait_end=$((SECONDS + 150))
while :; do
  assert_seed_pending
  kill -0 "$logcat_pid" 2>/dev/null || fail 'The live seed log collector exited.'
  if read_ready_log; then break; fi
  (( SECONDS < ready_wait_end )) || fail 'No authoritative ready log arrived within the seed window.'
  sleep .25
done
printf '%s\n' "$ready_message" > "$seed/ready-log-message.txt"
printf '%s\n' "$ready_epoch" > "$seed/ready-epoch.txt"
printf '%s\n' "$ready_pid" > "$seed/ready-pid.txt"
timeout 5s adb exec-out "run-as $app --user $user cat $attempt_dir/root-held.ready" \
  > "$seed/ready.txt" 2> "$seed/ready.stderr.txt"
cmp -s "$seed/ready.txt" <(printf '%s\n' "$ready_message") ||
  fail 'The ready file differed from the authoritative ready log.'

clock_manifest() {
  local mode=$1
  python3 - "$mode" "$ready_epoch" "$seed" <<'PY'
import json
from pathlib import Path
import re
import subprocess
import sys
import time

mode, ready_epoch, directory = sys.argv[1:]
root = Path(directory)
path = root / f"clock-{mode}.json"
samples = [] if mode == "prestop" else json.loads(
    (root / "clock-prestop.json").read_text(encoding="utf-8")
)["samples"]
for _ in range(3):
    sent = time.monotonic_ns()
    result = subprocess.run(
        ["adb", "shell", "-T", "toybox", "date", "+%s.%N"],
        capture_output=True, text=True, timeout=3,
    )
    received = time.monotonic_ns()
    guest = result.stdout.strip()
    with (root / "clock-samples.txt").open("a", encoding="utf-8") as out:
        print(mode, sent, received, repr(result.stdout), repr(result.stderr), result.returncode, file=out)
    if result.returncode or not re.fullmatch(r"[0-9]{10}\.[0-9]{9}", guest):
        raise SystemExit("The guest did not return a precision realtime sample.")
    samples.append(dict(sent_ns=sent, received_ns=received, toybox_epoch=guest))
path.write_text(json.dumps(dict(
    mode=mode, ready_epoch=ready_epoch, epoch_logging=True,
    checked_ns=time.monotonic_ns(), samples=samples,
)) + "\n", encoding="utf-8")
PY
}

[[ "$(current_user)" == "$user" ]] || fail 'The active user changed before stop.'
clock_manifest prestop
dispatch_ns="$(python3 "$evidence" clock "$seed/clock-prestop.json")"
[[ "$dispatch_ns" =~ ^[1-9][0-9]{0,9}$ ]] || fail 'No positive approved stop-dispatch interval.'
printf '%s\n' "$dispatch_ns" > "$seed/dispatch-allowance-ns.txt"
assert_seed_pending
read_ready_log || fail 'The authoritative log disappeared before stop.'
cmp -s "$seed/ready.txt" <(printf '%s\n' "$ready_message") ||
  fail 'The authoritative ready log changed before stop.'

# Confirm the exact live PID and apply the still-available monotonic dispatch allowance once.
python3 - "$seed" "$dispatch_ns" "$user" "$app" "$app_uid" "$ready_pid" <<'PY'
from decimal import Decimal
import json
from pathlib import Path
import subprocess
import sys
import time

directory, allowance, user, app, uid, pid = sys.argv[1:]
root = Path(directory)
manifest = json.loads((root / "clock-prestop.json").read_text(encoding="utf-8"))
second = 1_000_000_000
dispatch_deadline = manifest["checked_ns"] + min(int(allowance), 8 * second)
last = manifest["samples"][-1]
# The last guest date was sampled at or after sent_ns. This is a conservative
# scheduling deadline. The final clock verdict independently qualifies the stop.
realtime_left = Decimal(manifest["ready_epoch"]) + 30 - Decimal(last["toybox_epoch"])
confirmation_deadline = last["sent_ns"] + int(realtime_left * second)
arm_deadline = confirmation_deadline - 10 * second

def remaining(deadline):
    value = (deadline - time.monotonic_ns()) / second
    if value <= 0:
        raise SystemExit("The ready-to-stop deadline elapsed.")
    return value

def processes(deadline, record):
    result = subprocess.run(
        ["adb", "shell", "-T", "ps", "-A", "-o", "UID,PID,NAME"],
        capture_output=True, text=True, timeout=min(3, remaining(deadline)),
    )
    with record.open("a", encoding="utf-8") as out:
        out.write(result.stdout)
        out.write(result.stderr)
    rows = result.stdout.splitlines()
    if result.returncode or not rows or rows[0].split() != ["UID", "PID", "NAME"]:
        raise SystemExit("The process inventory did not establish a numeric UID/PID snapshot.")
    parsed = [row.split(maxsplit=2) for row in rows[1:] if row.strip()]
    if not parsed or any(len(row) != 3 or not all(x.isascii() and x.isdecimal() for x in row[:2]) for row in parsed):
        raise SystemExit("Malformed guest UID/PID inventory.")
    return parsed

deadline = min(dispatch_deadline, confirmation_deadline)
before = processes(min(deadline, arm_deadline), root / "pre-arm-processes.txt")
if [row for row in before if row[1] == pid] != [[uid, pid, app]]:
    raise SystemExit("The ready PID is not the installed app's live same-user process.")

with (root / "force-stop.stdout.txt").open("wb") as out, (root / "force-stop.stderr.txt").open("wb") as err:
    remaining(arm_deadline)
    sent = time.monotonic_ns()
    (root / "force-stop-dispatch-ns.txt").write_text(f"{sent}\n", encoding="utf-8")
    try:
        stop = subprocess.run(
            ["adb", "shell", "-T", "am", "force-stop", "--user", user, app],
            stdout=out, stderr=err, timeout=min(8, remaining(deadline)),
        )
    except subprocess.TimeoutExpired:
        (root / "force-stop-status.txt").write_text("ambiguous-timeout\n", encoding="utf-8")
        raise SystemExit("The sole target force-stop did not return in its bounded interval.")
(root / "force-stop-status.txt").write_text(f"{stop.returncode}\n", encoding="utf-8")
if stop.returncode:
    raise SystemExit("The sole target force-stop did not succeed.")

while True:
    after = processes(confirmation_deadline, root / "post-stop-processes.txt")
    if all(row[1] != pid and (row[0], row[2]) != (uid, app) for row in after):
        remaining(confirmation_deadline)
        (root / "pid-confirmed-absent-ns.txt").write_text(f"{time.monotonic_ns()}\n", encoding="utf-8")
        break
    time.sleep(min(.25, remaining(confirmation_deadline)))
PY

clock_status=0
confirmed_ns=
clock_manifest confirm || clock_status=$?
if (( clock_status == 0 )); then
  confirmed_ns="$(python3 "$evidence" clock "$seed/clock-confirm.json")" || clock_status=$?
fi
printf '%s\n' "$confirmed_ns" > "$seed/confirmed-ready-age-ns.txt"

# Copy opaque transaction files before the resume can open or recover the root.
custody="$seed/custody"
mkdir -- "$custody"
capture_raw() {
  local remote=$1 destination=$2
  local metadata="set -- $remote; [ \"\$#\" -eq 1 ] && [ -f \"\$1\" ] && toybox stat -c %s \"\$1\" && toybox sha256sum \"\$1\""
  local transfer="set -- $remote; [ \"\$#\" -eq 1 ] && [ -f \"\$1\" ] && cat \"\$1\""
  timeout 10s adb exec-out "run-as $app --user $user sh -c '$metadata'" \
    > "$destination.guest.txt" 2> "$destination.guest.stderr.txt"
  timeout 10s adb exec-out "run-as $app --user $user sh -c '$transfer'" \
    > "$destination" 2> "$destination.transfer.stderr.txt"
  local -a expected
  mapfile -t expected < "$destination.guest.txt"
  local actual_length actual_digest
  actual_length="$(wc -c < "$destination" | tr -d '[:space:]')"
  actual_digest="$(sha256sum -- "$destination" | awk '{ print $1 }')"
  printf '%s\n%s\n' "$actual_length" "$actual_digest" > "$destination.host.txt"
  [[ "${#expected[@]}" == 2 && "${expected[0]}" == "$actual_length" &&
      "${expected[1]%% *}" == "$actual_digest" ]] || fail "Raw custody transfer differs: $destination"
}

root_path="$attempt_dir/live/gz_collage_last_root"
capture_raw "$root_path" "$custody/root.bin"
capture_raw "$root_path.save-pending" "$custody/pending.json"
capture_raw "$root_path.save-previous" "$custody/previous.bin"
capture_raw "$attempt_dir/prior/gz_collage_last_root" "$custody/prior-root.bin"
capture_raw "$attempt_dir/live/gz_collages/*.gzc" "$custody/named.gzc"
capture_raw "$attempt_dir/prior/named.gzc" "$custody/prior-named.gzc"
capture_raw "$attempt_dir/root-held.ready" "$seed/stopped-ready.txt"
cmp -s "$seed/ready.txt" "$seed/stopped-ready.txt" || fail 'The stopped ready proof changed.'

collection_attempted=true
seed_capture=0
parent_phase_collect "$api" "$seed" 30 || seed_capture=$?
active_phase=
timeout 12s adb logcat -d "${logcat_args[@]}" > "$seed/final-logcat.txt" 2> "$seed/final-logcat.stderr.txt"
(( seed_capture == 0 )) || fail 'The stopped seed capture did not finalize.'
(( clock_status == 0 )) && [[ "$confirmed_ns" =~ ^[0-9]{1,11}$ ]] && (( confirmed_ns <= 30000000000 )) ||
  fail 'The stop was not confirmed within 30 seconds of guest readiness.'

read_ready_log "$seed/final-logcat.txt" || fail 'The finalized log is missing the authoritative ready record.'
cmp -s "$seed/ready.txt" <(printf '%s\n' "$ready_message") ||
  fail 'The finalized ready record differed from the one captured before stop.'

# Retain the complete log. The stop parser consumes events since readiness
# plus every abort for this attempt, including an abort outside that interval.
python3 - "$seed" "$ready_epoch" "$attempt" <<'PY'
from decimal import Decimal, ROUND_FLOOR
import json
from pathlib import Path
import re
import sys

directory, ready, attempt = sys.argv[1:]
root = Path(directory)
second = Decimal(1_000_000_000)
clock = json.loads((root / "clock-confirm.json").read_text(encoding="utf-8"))
samples = clock["samples"]
low_offset = max(Decimal(row["toybox_epoch"]) - row["received_ns"] / second for row in samples)
sent = int((root / "force-stop-dispatch-ns.txt").read_text(encoding="utf-8"))
earliest = (sent / second + low_offset).quantize(Decimal("0.001"), rounding=ROUND_FLOOR)
latest = samples[-1]["toybox_epoch"]
(root / "stop-epoch-bounds.txt").write_text(f"{earliest}\n{latest}\n", encoding="utf-8")
abort = re.compile(rf"PARENT_ROOT_ABORT attempt={re.escape(attempt)} pid=")
with (root / "final-logcat.txt").open(encoding="utf-8") as source, (
    root / "stop-logcat.txt"
).open("w", encoding="utf-8") as destination:
    for line in source:
        stamp = re.match(r"\s*([0-9]+\.[0-9]{3})\s", line)
        if abort.search(line) or (stamp and Decimal(stamp[1]) >= Decimal(ready)):
            destination.write(line)
PY
mapfile -t epoch_bounds < "$seed/stop-epoch-bounds.txt"
[[ "${#epoch_bounds[@]}" == 2 ]] || fail 'Missing the guest stop-attribution clock bracket.'

python3 "$evidence" seed "$seed/instrumentation.txt" "$selector" |
  tee "$seed/seed-verdict.txt"
python3 "$evidence" stop "$seed/stop-logcat.txt" "$api" "$user" "$app" "$ready_pid" "$attempt" \
  "${epoch_bounds[0]}" "${epoch_bounds[1]}" | tee "$seed/stop-verdict.txt"
python3 "$evidence" custody "$custody" "$predecessor_sha" "$candidate_sha" |
  tee "$seed/custody-verdict.txt"

installed_pair > "$seed/installed-pair-before-resume.txt"
cmp -s "$receipts/installed-pair.txt" "$seed/installed-pair-before-resume.txt" ||
  fail 'The installed signed pair or Android user changed before resume.'
sha256sum --check --status "$receipts/observed-apks.sha256" ||
  fail 'A signed APK input changed before resume.'

mkdir -- "$resume"
collection_attempted=false
active_phase=$resume
parent_phase_dispatch "$api" parent-held-resume "$user" "$component" "$selector" "$attempt" "$resume" ||
  fail 'The sole resume dispatch failed or remained ambiguous.'
collection_attempted=true
parent_phase_collect "$api" "$resume" 150 || fail 'The resume capture did not finalize.'
active_phase=
cmp -s "$resume/guest-terminal.txt" <(printf '0\n') || fail 'The resume guest terminal did not report success.'
python3 "$converter" --raw "$resume/instrumentation.txt" \
  --output "$resume/junit/TEST-android-root-parent.xml"
python3 - "$resume/junit/TEST-android-root-parent.xml" "$selector" <<'PY'
import sys
import xml.etree.ElementTree as ET

report, selector = sys.argv[1:]
root = ET.parse(report).getroot()
methods = [(case.get("classname"), case.get("name")) for case in root.iter("testcase")]
if methods != [tuple(selector.split("#"))] or any(root.get(key) != "0" for key in ("errors", "failures", "skipped")):
    raise SystemExit("The resumed JUnit did not contain exactly the expected passing method.")
PY
printf 'api=%s\nattempt=%s\nseed_pid=%s\nresume=passed\n' "$api" "$attempt" "$ready_pid" |
  tee "$receipts/runner-status.txt"
