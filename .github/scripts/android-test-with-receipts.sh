#!/usr/bin/env bash
set -euo pipefail

# Only the Android 10 CI job opts in. These are emulator properties, not app flags.
if [[ -n "${GZ_CI_HEAP_MIB:-}" ]]; then
  [[ "$GZ_CI_HEAP_MIB" == "256" ]] || {
    echo "Unsupported CI heap budget: $GZ_CI_HEAP_MIB" >&2
    exit 1
  }
  adb_ci() { timeout 15s adb -s emulator-5554 "$@"; }
  guest_prop() { adb_ci shell getprop "$1" | tr -d '\r'; }
  # pidof can include other processes temporarily sharing the zygote64 name.
  # The framework VM owner is the single zygote64 whose parent is init (PID 1).
  zygote_owner() {
    adb_ci shell ps -A -o PID,PPID,NAME | tr -d '\r' |
      awk '$2 == 1 && $3 == "zygote64" { print $1 }'
  }
  [[ "$(guest_prop ro.kernel.qemu)" == "1" ]] || {
    echo "Heap setup requires the CI emulator." >&2
    exit 1
  }
  [[ "$(guest_prop ro.build.version.sdk)" == "29" ]] || {
    echo "Heap setup is restricted to the Android 10 CI job." >&2
    exit 1
  }
  echo "Android 10 heap before setup:"
  echo "dalvik.vm.heapsize=$(guest_prop dalvik.vm.heapsize)"
  echo "dalvik.vm.heapgrowthlimit=$(guest_prop dalvik.vm.heapgrowthlimit)"
  old_zygote=$(zygote_owner)
  [[ "$old_zygote" =~ ^[0-9]+$ ]] || {
    echo "Expected one running Android 10 zygote64." >&2
    exit 1
  }

  if ! adb_ci root; then
    echo "ADB root lost its transport. Checking guest readiness before one eligible reconnect."
    root_deadline=$((SECONDS + 30))
    root_uid=""
    until [[ "$(adb_ci get-state 2>/dev/null)" == "device" ]] &&
        root_uid="$(adb_ci shell id -u 2>/dev/null | tr -d '\r')" &&
        [[ "$root_uid" =~ ^[0-9]+$ ]]; do
      (( SECONDS < root_deadline )) || {
        echo "ADB could not verify guest identity after the root transport closed." >&2
        exit 1
      }
      sleep 1
    done
    if [[ "$root_uid" != 0 ]]; then
      adb_ci root
    fi
  fi
  adb_ci wait-for-device
  [[ "$(adb_ci shell id -u | tr -d '\r')" == "0" ]] || {
    echo "The CI image must allow adb root to set its heap properties." >&2
    exit 1
  }
  # AndroidRuntime reads these when the zygote starts. Setting them after boot
  # alone cannot change heaps inherited by subsequently launched applications.
  adb_ci shell stop
  stop_deadline=$((SECONDS + 30))
  while [[ "$(guest_prop init.svc.zygote)" != "stopped" ]]; do
    (( SECONDS < stop_deadline )) || {
      echo "Android zygote did not stop within 30 seconds." >&2
      exit 1
    }
    sleep 1
  done
  adb_ci shell setprop dalvik.vm.heapsize 256m
  adb_ci shell setprop dalvik.vm.heapgrowthlimit 256m
  adb_ci shell setprop sys.boot_completed 0
  adb_ci shell start

  deadline=$((SECONDS + 120))
  booted=false
  while (( SECONDS < deadline )); do
    if [[ "$(guest_prop sys.boot_completed)" == "1" ]]; then
      booted=true
      break
    fi
    sleep 2
  done
  [[ "$booted" == "true" ]] || {
    echo "Android framework did not restart within 120 seconds." >&2
    exit 1
  }
  new_zygote=$(zygote_owner)
  zygote_state=$(guest_prop init.svc.zygote)
  heap=$(guest_prop dalvik.vm.heapsize)
  growth=$(guest_prop dalvik.vm.heapgrowthlimit)
  echo "Android 10 heap after framework restart:"
  echo "init-owned zygote64=$old_zygote -> $new_zygote; state=$zygote_state"
  echo "dalvik.vm.heapsize=$heap"
  echo "dalvik.vm.heapgrowthlimit=$growth"
  [[ "$new_zygote" =~ ^[0-9]+$ && "$new_zygote" != "$old_zygote" && "$zygote_state" == "running" ]] || {
    echo "A fresh zygote64 was not verified." >&2
    exit 1
  }
  [[ "$heap" == "256m" && "$growth" == "256m" ]] || {
    echo "Android 10 guest heap preflight failed." >&2
    exit 1
  }
  # The framework restart can re-enable the keyguard; retain runner behavior.
  adb_ci shell input keyevent 82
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
