#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "$*" >&2
  exit 1
}
receipt=next-slices-receipts
mkdir -p "$receipt"
printf '%s\n' 'Verify listed DNG repairs, clone donors, shot placement, and paired RAW previews' > "$receipt/proof-name.txt"
adb shell getprop ro.build.version.sdk | tr -d '\r' | tee "$receipt/api-level.txt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx "$EXACT_APP" "$receipt/application-commit.txt"
grep -Fx "$EXACT_TREE" "$receipt/application-tree.txt"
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

adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi "${GZ_CI_HEAP_MIB:-192}m" "$receipt/heap.txt"

(cd focus-input && sha256sum -c apks.sha256)
cp focus-input/apks.sha256 "$receipt/"
cmp focus-input/application-commit.txt "$receipt/application-commit.txt"
cmp focus-input/application-tree.txt "$receipt/application-tree.txt"
apk=focus-input/app.apk
test_apk=focus-input/test.apk
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]]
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
} 2>&1 | tee "$receipt/preinstall-package-absence.txt"

adb install "$apk" 2>&1 | tee "$receipt/app-install.txt"
adb install "$test_apk" 2>&1 | tee "$receipt/test-install.txt"
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
case "$(cat "$receipt/api-level.txt")" in
  29) count=2 ;;
  35) count=3 ;;
  *) fail "Expected Android API 29 or 35." ;;
esac
head -n "$count" focus-input/methods.txt > "$receipt/methods.txt"
[[ "$(wc -l < "$receipt/methods.txt")" -eq "$count" ]]
methods="$(paste -sd, "$receipt/methods.txt")"
set +e
timeout 720s adb shell am instrument -w -r -e class "$methods" "$runner" 2>&1 |
  tee "$receipt/instrumentation.txt"
statuses=("${PIPESTATUS[@]}")
set -e
adb logcat -d -v threadtime > "$receipt/logcat.txt"
[[ "${statuses[0]}" == 0 && "${statuses[1]}" == 0 ]]
python3 .github/scripts/android-instrumentation-receipt.py \
  --raw "$receipt/instrumentation.txt" --output "$receipt/TEST-focused-android.xml"
python3 - "$receipt/TEST-focused-android.xml" "$receipt/methods.txt" "$count" <<'PY'
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

case_ids = [
    f"{case.get('classname')}#{case.get('name')}"
    for case in ET.parse(sys.argv[1]).iter('testcase')
]
expected = Path(sys.argv[2]).read_text().splitlines()
if len(expected) != int(sys.argv[3]) or sorted(case_ids) != sorted(expected):
    raise SystemExit(f"Wrong focused Android method set: {case_ids}")
PY
