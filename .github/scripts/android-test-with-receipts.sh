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
  adb_ci root 2>&1 || root_request=$?
  root_deadline=$((SECONDS + 40))
  until [[ "$(adb_ci shell -T id -u 2>/dev/null | tr -d '\r' || true)" == 0 ]]; do
    (( SECONDS < root_deadline )) || die "No confirmed root transport after adb root (exit $root_request)."
    sleep 1
  done
  log "root uid=0; adb root exit=$root_request"

  mode="$(guest_prop ro.zygote)"
  old_ps="$(guest_ps)"
  old_zygote="$(primary_pid <<< "$old_ps")"
  old_system="$(system_pid "$old_zygote" <<< "$old_ps")"
  old_secondary=""
  case "$mode" in
    zygote64) restart_service=zygote ;;
    zygote64_32)
      old_secondary="$(secondary_pid <<< "$old_ps")"
      [[ "$old_secondary" =~ ^[0-9]+$ && "$(guest_prop init.svc.zygote_secondary)" == running ]] ||
        die "Could not identify the original secondary zygote."
      # Android 10 init.zygote64_32.rc explicitly restarts the primary on secondary restart.
      restart_service=zygote_secondary
      ;;
    *) die "Unexpected emulator ro.zygote=$mode." ;;
  esac
  [[ "$old_zygote" =~ ^[0-9]+$ && "$old_system" =~ ^[0-9]+$ &&
      "$(guest_prop init.svc.zygote)" == running ]] || die "Could not identify the original framework."
  log "before ro.zygote=$mode primary=$old_zygote secondary=${old_secondary:-none} system_server=$old_system primary_state=$(guest_prop init.svc.zygote) secondary_state=$(guest_prop init.svc.zygote_secondary) heap=$(guest_prop dalvik.vm.heapsize) growth=$(guest_prop dalvik.vm.heapgrowthlimit)"
  [[ "$(adb_ci shell -T service check activity | tr -d '\r')" == 'Service activity: found' ]] ||
    die "The initial Android ActivityManager service is unavailable."

  adb_ci shell -T setprop dalvik.vm.heapsize 256m
  adb_ci shell -T setprop dalvik.vm.heapgrowthlimit 256m
  [[ "$(guest_prop dalvik.vm.heapsize)" == 256m && "$(guest_prop dalvik.vm.heapgrowthlimit)" == 256m ]] ||
    die "The 256m properties did not take effect before restart."
  log "request ctl.restart=$restart_service after both heap properties read back 256m"
  adb_ci shell -T setprop ctl.restart "$restart_service"

  deadline=$((SECONDS + 120))
  stable=0
  previous=""
  while (( SECONDS < deadline )); do
    ps_snapshot="$(guest_ps 2>/dev/null || true)"
    primary="$(primary_pid <<< "$ps_snapshot")"
    system="$(system_pid "$primary" <<< "$ps_snapshot")"
    secondary="$(secondary_pid <<< "$ps_snapshot")"
    primary_state="$(guest_prop init.svc.zygote 2>/dev/null || true)"
    secondary_state="$(guest_prop init.svc.zygote_secondary 2>/dev/null || true)"
    heap="$(guest_prop dalvik.vm.heapsize 2>/dev/null || true)"
    growth="$(guest_prop dalvik.vm.heapgrowthlimit 2>/dev/null || true)"
    activity="$(adb_ci shell -T service check activity 2>/dev/null | tr -d '\r' || true)"
    boot="$(guest_prop sys.boot_completed 2>/dev/null || true)"
    log "after primary=${primary:-none} secondary=${secondary:-none} system_server=${system:-none} primary_state=$primary_state secondary_state=$secondary_state heap=$heap growth=$growth boot=$boot activity=$activity"
    if [[ "$primary" =~ ^[0-9]+$ && "$primary" != "$old_zygote" && "$primary_state" == running &&
          "$system" =~ ^[0-9]+$ && "$system" != "$old_system" && "$boot" == 1 &&
          "$heap" == 256m && "$growth" == 256m && "$activity" == 'Service activity: found' ]] &&
        { [[ "$mode" == zygote64 ]] ||
          [[ "$secondary" =~ ^[0-9]+$ && "$secondary" != "$old_secondary" && "$secondary_state" == running ]]; }; then
      identity="$primary/$system/$secondary"
      if [[ "$identity" == "$previous" ]]; then
        stable=$((stable + 1))
      else
        stable=1
        previous="$identity"
      fi
      if (( stable >= 2 )); then break; fi
    else
      stable=0
      previous=""
    fi
    sleep 2
  done
  (( stable >= 2 )) || die "No stable fresh framework at the required 256m tier within 120 seconds."
  adb_ci shell -T input keyevent 82
  user="$(adb_ci shell -T cmd activity get-current-user | tr -d '\r')"
  [[ "$user" =~ ^[0-9]+$ ]] || die "ActivityManager did not resolve the current user."
  log "system_server=$system current_user=$user"
  adb_ci shell -T am get-config | tr -d '\r' | awk '/^config: / { found = 1; print } END { exit !found }'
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
