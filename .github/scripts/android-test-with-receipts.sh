#!/usr/bin/env bash
set -euo pipefail

# Only the Android 10 CI job opts in. These are emulator properties, not app flags.
if [[ -n "${GZ_CI_HEAP_MIB:-}" ]]; then
  adb_ci() { timeout 4s adb -s emulator-5554 "$@"; }
  guest_prop() { adb_ci shell -T getprop "$1" | tr -d '\r'; }
  log() { printf '%s\n' "$*"; }
  die() { log "FAILED: $*"; exit 1; }
  guest_ps() { adb_ci shell -T ps -A -o PID,PPID,NAME | tr -d '\r'; }
  primary_pid() { awk '$2 == 1 && $3 == "zygote64" { print $1 }'; }
  secondary_pid() { awk '$2 == 1 && ($3 == "zygote" || $3 == "zygote32") { print $1 }'; }
  system_pid() { awk -v parent="$1" '$2 == parent && $3 == "system_server" { print $1 }'; }
  [[ "$GZ_CI_HEAP_MIB" == 256 ]] || die "Unsupported CI heap budget: $GZ_CI_HEAP_MIB."
  [[ "$(guest_prop ro.kernel.qemu)" == 1 && "$(guest_prop ro.build.version.sdk)" == 29 ]] ||
    die "Heap setup requires the Android 10 CI emulator."

  root_request=0
  adb_ci root >/dev/null 2>&1 || root_request=$?
  root_deadline=$((SECONDS + 40))
  log "initial setup exit=$root_request window=40s"
  (( root_request == 0 )) || die "Initial setup request failed."
  snapshot_command='
    set -e
    printf "phase=identity\n"
    id -u | sed "s/^/root_uid=/"
    printf "phase=properties\n"
    printf "mode=%s\n" "$(getprop ro.zygote)"
    printf "primary_state=%s\n" "$(getprop init.svc.zygote)"
    printf "secondary_state=%s\n" "$(getprop init.svc.zygote_secondary)"
    printf "heap=%s\n" "$(getprop dalvik.vm.heapsize)"
    # Missing property on a successful query is different from a failed query.
    growth=$(getprop dalvik.vm.heapgrowthlimit) || exit $?
    printf "growth=%s\n" "$growth"
    printf "phase=processes\n"
    ps -A -o PID,PPID,NAME
    printf "phase=activity\n"
    service check activity
    printf "phase=complete\n"
  '
  snapshot_parser='
import re
import sys

# Parse this response only. Unknown guest text never becomes a diagnostic.
data = sys.stdin.buffer.read(1048577)
rows = data.decode("utf-8", "replace").splitlines()
phases = ("identity", "properties", "processes", "activity", "complete")
markers = {"phase=" + name for name in phases}
phase = next((line[6:] for line in reversed(rows) if line in markers), "none")
def reject(field):
    print(phase, field, "-", "-", "-", "-", "-", "-")
    raise SystemExit(0)

if not data:
    reject("no-output")
if len(data) > 1048576:
    reject("oversize")
lines = iter(rows)
def exact(value, field):
    if next(lines, None) != value:
        reject(field)

def prop(name, pattern):
    match = re.fullmatch(name + "=(" + pattern + ")", next(lines, ""))
    if not match:
        reject(name)
    return match[1]

exact("phase=identity", "identity")
exact("root_uid=0", "root_uid")
exact("phase=properties", "properties")
mode = prop("mode", "zygote64|zygote64_32")
exact("primary_state=running", "primary_state")
dual = mode == "zygote64_32"
prop("secondary_state", "running" if dual else "(?:stopped)?")
heap = prop("heap", r"[1-9][0-9]{0,8}[kKmMgG]?")
# Only the initial observation may have an empty or zero/default growth limit.
growth = prop("growth", r"(?:0|[1-9][0-9]{0,8})[kKmMgG]?|") or "empty"
exact("phase=processes", "processes")
primary, secondary, system = [], [], []
seen = set()
for row in lines:
    if row == "phase=activity":
        break
    cols = row.split()
    if cols == ["PID", "PPID", "NAME"] and not seen:
        seen.add("header")
        continue
    if len(cols) < 3 or not re.fullmatch("[1-9][0-9]{0,8}", cols[0]) or not re.fullmatch("[0-9]{1,9}", cols[1]):
        reject("process-row")
    pid, parent, name = cols[:3]
    if name in ("zygote64", "zygote", "zygote32", "system_server") and len(cols) != 3:
        reject("process-name")
    if name in ("zygote64", "zygote", "zygote32", "system_server") and pid == "1":
        reject("process-identity")
    if pid in seen:
        reject("duplicate-pid")
    seen.add(pid)
    if name == "zygote64" and parent == "1":
        primary.append(pid)
    if name in ("zygote", "zygote32") and parent == "1":
        secondary.append(pid)
    if name == "system_server":
        system.append((pid, parent))
else:
    reject("activity")
if len(primary) != 1:
    reject("primary-pid")
if len(secondary) != int(dual):
    reject("secondary-pid")
if len(system) != 1 or system[0][1] != primary[0]:
    reject("system-parent")
if len(set(primary + secondary + [system[0][0]])) != 2 + int(dual):
    reject("process-identity")
exact("Service activity: found", "activity-service")
exact("phase=complete", "complete")
if next(lines, None) is not None:
    reject("trailing")
print(phase, "ready", mode, primary[0], secondary[0] if dual else "-", system[0][0], heap, growth)
  '
  initial_ready=false
  attempt=0
  first=""
  last=""
  while (( SECONDS < root_deadline )); do
    remaining=$((root_deadline - SECONDS))
    if (( remaining <= 1 )); then break; fi
    attempt=$((attempt + 1))
    printf 'initial observation %d: setup exit=%d remaining=%ds start\n' \
      "$attempt" "$root_request" "$remaining"
    # Reserve one second for a forced stop. A zero timeout would be unbounded.
    remaining=$((root_deadline - SECONDS))
    if (( remaining <= 1 )); then break; fi
    budget=$((remaining - 1))
    if (( budget > 10 )); then budget=10; fi
    snapshot_result=0
    snapshot="$(timeout --kill-after=1s "${budget}s" adb -s emulator-5554 shell -T -n "$snapshot_command" 2>&1 |
      python3 -B -c "$snapshot_parser" 2>/dev/null)" || snapshot_result=$?
    left=$((root_deadline - SECONDS))
    phase=none
    reason=parser
    if [[ -n "$snapshot" ]]; then
      read -r phase reason mode old_zygote old_secondary old_system heap growth <<< "$snapshot"
    fi
    if (( left <= 0 )); then
      result=late
    elif (( snapshot_result != 0 )); then
      result=command
    else
      result=$reason
    fi
    last="attempt=$attempt exit=$snapshot_result phase=$phase observation=$reason result=$result left=${left}s"
    if [[ -z "$first" ]]; then first=$last; fi
    log "initial $last"
    if [[ "$result" == ready && "$phase" == complete ]]; then
      if [[ "$mode" == zygote64 ]]; then
        old_secondary=""
        restart_service=zygote
      elif [[ "$mode" == zygote64_32 ]]; then
        # Android 10 init.zygote64_32.rc restarts the primary on secondary restart.
        restart_service=zygote_secondary
      else
        break
      fi
      log "initial heap=$heap growth=$growth"
      if (( SECONDS < root_deadline )); then initial_ready=true; fi
      break
    fi
    if (( root_deadline - SECONDS > 1 )); then sleep 1; fi
  done
  log "initial first: ${first:-no-observation}"
  log "initial last: ${last:-no-observation}"
  [[ "$initial_ready" == true ]] && (( SECONDS < root_deadline )) ||
    die "No complete initial root/zygote/ActivityManager snapshot within 40 seconds."
  log "before ro.zygote=$mode primary=$old_zygote secondary=$old_secondary system_server=$old_system"
  left=$((root_deadline - SECONDS))
  (( left > 0 )) || die "Initial observation expired before heap setup."
  log "initial admitted left=${left}s"
  (( SECONDS < root_deadline )) || die "Initial observation expired before heap setup."

  # Check each command exit independently, including an apparently correct readback.
  change_property() {
    local phase=$1 key=$2 value=$3 code=0
    adb_ci shell -T setprop "$key" "$value" >/dev/null 2>&1 || code=$?
    log "property $phase exit=$code"
    (( code == 0 )) || die "Property change failed at $phase."
  }
  check_property() {
    local phase=$1 key=$2 value code=0
    value="$(guest_prop "$key" 2>/dev/null)" || code=$?
    if (( code != 0 )) || [[ "$value" != 256m ]]; then
      log "property $phase exit=$code result=failed"
      die "Property verification failed at $phase."
    fi
    log "property $phase exit=0 result=256m"
  }
  change_property heap-write dalvik.vm.heapsize 256m
  change_property growth-write dalvik.vm.heapgrowthlimit 256m
  check_property heap-read dalvik.vm.heapsize
  check_property growth-read dalvik.vm.heapgrowthlimit
  log "request ctl.restart=$restart_service after both heap properties read back 256m"
  change_property restart ctl.restart "$restart_service"

  fresh_pid() {
    [[ "$1" =~ ^[1-9][0-9]{0,8}$ && "$1" != 1 && "$1" != "$old_zygote" &&
       "$1" != "$old_secondary" && "$1" != "$old_system" ]]
  }
  deadline=$((SECONDS + 120))
  stable=0
  previous=""
  while (( SECONDS < deadline )); do
    probe_ok=1
    ps_snapshot="$(guest_ps 2>/dev/null)" || probe_ok=0
    primary="$(primary_pid <<< "$ps_snapshot")"
    system="$(system_pid "$primary" <<< "$ps_snapshot")"
    secondary="$(secondary_pid <<< "$ps_snapshot")"
    if (( SECONDS >= deadline )); then break; fi
    primary_state="$(guest_prop init.svc.zygote 2>/dev/null)" || probe_ok=0
    if (( SECONDS >= deadline )); then break; fi
    secondary_state="$(guest_prop init.svc.zygote_secondary 2>/dev/null)" || probe_ok=0
    if (( SECONDS >= deadline )); then break; fi
    heap="$(guest_prop dalvik.vm.heapsize 2>/dev/null)" || probe_ok=0
    if (( SECONDS >= deadline )); then break; fi
    growth="$(guest_prop dalvik.vm.heapgrowthlimit 2>/dev/null)" || probe_ok=0
    if (( SECONDS >= deadline )); then break; fi
    activity="$(adb_ci shell -T service check activity 2>/dev/null | tr -d '\r')" || probe_ok=0
    if (( SECONDS >= deadline )); then break; fi
    boot="$(guest_prop sys.boot_completed 2>/dev/null)" || probe_ok=0
    left=$((deadline - SECONDS))
    if (( left <= 0 )); then break; fi
    # Never turn partial output from a failed probe into a stable observation.
    if (( probe_ok )) && fresh_pid "$primary" && fresh_pid "$system" &&
        [[ "$primary" != "$system" && "$primary_state" == running && "$boot" == 1 &&
           "$heap" == 256m && "$growth" == 256m && "$activity" == 'Service activity: found' ]] &&
        { [[ "$mode" == zygote64 && -z "$secondary" && ( -z "$secondary_state" || "$secondary_state" == stopped ) ]] ||
          { [[ "$mode" == zygote64_32 && "$secondary_state" == running &&
               "$secondary" != "$primary" && "$secondary" != "$system" ]] && fresh_pid "$secondary"; }; }; then
      log "after primary=$primary secondary=${secondary:-none} system_server=$system primary_state=running secondary_state=${secondary_state:-none} heap=256m growth=256m boot=1 activity=found left=${left}s"
      identity="$primary/$system/$secondary"
      if [[ "$identity" == "$previous" ]]; then
        stable=$((stable + 1))
      else
        stable=1
        previous="$identity"
      fi
      if (( stable >= 2 )); then break; fi
    else
      log "after not-ready left=${left}s"
      stable=0
      previous=""
    fi
    if (( deadline - SECONDS <= 2 )); then break; fi
    sleep 2
  done
  left=$((deadline - SECONDS))
  (( stable >= 2 && left > 0 && SECONDS < deadline )) || die "No stable fresh framework at the required 256m tier within 120 seconds."
  log "framework admitted left=${left}s"
  adb_ci shell -T input keyevent 82
  user="$(adb_ci shell -T cmd activity get-current-user | tr -d '\r')"
  [[ "$user" =~ ^[0-9]+$ ]] || die "ActivityManager did not resolve the current user."
  log "system_server=$system current_user=$user"
  adb_ci shell -T am get-config | tr -d '\r' | awk '/^config: [^[:space:]]/ { found++ } END { exit found != 1 }'
  log "framework config=ready"
fi

# The shard pilot uses the exact Android 10 guest setup above before installing its APKs.
if [[ "${1:-}" == "--pilot-guest-only" ]]; then
  exit 0
fi

ordinary_status=0
if gradle --no-daemon --stacktrace :app:connectedDebugAndroidTest; then
  echo "Android instrumentation suite: PASS"
else
  ordinary_status=$?
  echo "=== Failed Android test XML receipts (redacted to first 220 lines per file) ==="
  while IFS= read -r -d '' file; do
    echo "==== Test receipt: ${file} ===="
    sed -n '1,220p' "$file"
  done < <(find app/build/outputs/androidTest-results/connected -type f -name '*.xml' -print0 2>/dev/null)
fi

# Process recovery is an independent verification. A runtime failure above
# must not discard this evidence when the exact instrumentation APK was built.
if [[ -s app/build/outputs/apk/debug/app-debug.apk &&
      -s app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk ]]; then
  apk="app/build/outputs/apk/debug/app-debug.apk"
  test_apk="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  aapt="${ANDROID_HOME}/build-tools/36.0.0/aapt"
  app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
  test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
  [[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]]
  adb install -r "$apk"
  adb install -r "$test_apk"
  adb shell pm clear "$app_id" | grep -Fx Success

  receipt_dir=app/build/outputs/androidTest-results/connected
  bash "$(dirname -- "${BASH_SOURCE[0]}")/android-process-recovery.sh" "$app_id" "$test_id" "$receipt_dir"
elif [[ "$ordinary_status" == 0 ]]; then
  echo "Missing built APKs for process recovery" >&2
  exit 1
fi
exit "$ordinary_status"
