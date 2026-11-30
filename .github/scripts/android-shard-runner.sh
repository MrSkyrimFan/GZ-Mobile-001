#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: android-shard-runner.sh --classes FILE --receipts DIR --with-recovery true|false --apk FILE --test-apk FILE" >&2
}

fail() {
  echo "$*" >&2
  exit 1
}

classes_file=
receipts=
with_recovery=
apk=
test_apk=
while [[ $# -gt 0 ]]; do
  [[ $# -ge 2 ]] || { usage; exit 2; }
  case "$1" in
    --classes) classes_file=$2 ;;
    --receipts) receipts=$2 ;;
    --with-recovery) with_recovery=$2 ;;
    --apk) apk=$2 ;;
    --test-apk) test_apk=$2 ;;
    *) usage; exit 2 ;;
  esac
  shift 2
done
if [[ -z "$receipts" || ! -s "$classes_file" || ! -s "$apk" || ! -s "$test_apk" ||
      ( "$with_recovery" != true && "$with_recovery" != false ) ]]; then
  usage
  exit 2
fi

mapfile -t lines < "$classes_file"
[[ ${#lines[@]} == 1 && -n "${lines[0]}" ]] || fail "Expected exactly one nonempty class CSV line."
class_csv="${lines[0]}"
[[ "$class_csv" != ,* && "$class_csv" != *, && "$class_csv" != *,,* ]] ||
  fail "Empty class entries are not allowed."
IFS=, read -r -a shard_classes <<< "$class_csv"
class_pattern='^com\.greenezone\.gzphotoeditor(\.[A-Za-z_][A-Za-z0-9_]*)+$'
for class_name in "${shard_classes[@]}"; do
  [[ "$class_name" =~ $class_pattern ]] || fail "Invalid instrumentation class name: $class_name"
done
duplicate_classes="$(printf '%s\n' "${shard_classes[@]}" | LC_ALL=C sort | uniq -d)"
[[ -z "$duplicate_classes" ]] || fail "Duplicate instrumentation classes: $duplicate_classes"

mkdir -p -- "$receipts"
printf '%s\n' "$class_csv" > "$receipts/classes.csv"
script_dir="$(dirname -- "${BASH_SOURCE[0]}")"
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

adb install -r "$apk" 2>&1 | tee "$receipts/app-install.txt"
adb install -r "$test_apk" 2>&1 | tee "$receipts/test-install.txt"
adb shell pm clear "$app_id" | grep -Fx Success
# The failed original launch returned 255 with no protocol after both installs.
# Establish that package and activity services answer before starting any tests.
{
  timeout 30s adb wait-for-device
  test "$(timeout 15s adb get-state)" = device
  test "$(guest_prop sys.boot_completed)" = 1
  timeout 15s adb shell pm path "$app_id" | tr -d '\r' | grep -E '^package:.+\.apkadb logcat -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
logcat_pid=$!
stop_logcat() {
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    logcat_pid=
  fi
}
trap stop_logcat EXIT

# AndroidJUnitRunner can exit normally even when a testcase is red. Preserve
# the raw Android protocol and independently retain the adb and capture codes.
set +e
adb shell -T am instrument -w -r -e class "$class_csv" "$runner" \
  2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
pipeline_status=("${PIPESTATUS[@]}")
set -e
stop_logcat
adb_status="${pipeline_status[0]}"
capture_status="${pipeline_status[1]}"
printf '%s\n' "$adb_status" > "$receipts/ordinary.exit-code.txt"
printf '%s\n' "$capture_status" > "$receipts/ordinary.capture-exit-code.txt"
ordinary_status=1
if [[ "$adb_status" == 0 && "$capture_status" == 0 ]] &&
   awk '
     { sub(/\r$/, "") }
     /^OK \([1-9][0-9]* tests?\)$/ { passed = 1 }
     /^INSTRUMENTATION_CODE: -1$/ { finished = 1 }
     END { exit !(passed && finished) }
   ' "$receipts/ordinary.instrumentation.txt"; then
  ordinary_status=0
fi

# A red ordinary run must not discard independent recovery. The helper starts
# from the same already installed APKs and retains its own force-stop receipts.
recovery_status=not-requested
if [[ "$with_recovery" == true ]]; then
  if bash "$script_dir/android-process-recovery.sh" "$app_id" "$test_id" "$receipts/recovery" \
      2>&1 | tee "$receipts/recovery.console.txt"; then
    recovery_status=0
  else
    recovery_status=1
  fi
fi
printf 'ordinary=%s\nrecovery=%s\n' "$ordinary_status" "$recovery_status" | tee "$receipts/runner-status.txt"
[[ "$ordinary_status" == 0 && "$recovery_status" != 1 ]]

  timeout 15s adb shell pm path "$test_id" | tr -d '\r' | grep -E '^package:.+\.apkadb logcat -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
logcat_pid=$!
stop_logcat() {
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    logcat_pid=
  fi
}
trap stop_logcat EXIT

# AndroidJUnitRunner can exit normally even when a testcase is red. Preserve
# the raw Android protocol and independently retain the adb and capture codes.
set +e
adb shell am instrument -w -r -e class "$class_csv" "$runner" \
  2>&1 | tee "$receipts/ordinary.instrumentation.txt"
pipeline_status=("${PIPESTATUS[@]}")
set -e
stop_logcat
adb_status="${pipeline_status[0]}"
capture_status="${pipeline_status[1]}"
printf '%s\n' "$adb_status" > "$receipts/ordinary.exit-code.txt"
printf '%s\n' "$capture_status" > "$receipts/ordinary.capture-exit-code.txt"
ordinary_status=1
if [[ "$adb_status" == 0 && "$capture_status" == 0 ]] &&
   awk '
     { sub(/\r$/, "") }
     /^OK \([1-9][0-9]* tests?\)$/ { passed = 1 }
     /^INSTRUMENTATION_CODE: -1$/ { finished = 1 }
     END { exit !(passed && finished) }
   ' "$receipts/ordinary.instrumentation.txt"; then
  ordinary_status=0
fi

# A red ordinary run must not discard independent recovery. The helper starts
# from the same already installed APKs and retains its own force-stop receipts.
recovery_status=not-requested
if [[ "$with_recovery" == true ]]; then
  if bash "$script_dir/android-process-recovery.sh" "$app_id" "$test_id" "$receipts/recovery" \
      2>&1 | tee "$receipts/recovery.console.txt"; then
    recovery_status=0
  else
    recovery_status=1
  fi
fi
printf 'ordinary=%s\nrecovery=%s\n' "$ordinary_status" "$recovery_status" | tee "$receipts/runner-status.txt"
[[ "$ordinary_status" == 0 && "$recovery_status" != 1 ]]

  timeout 15s adb shell cmd activity get-current-user | tr -d '\r' | grep -E '^[0-9]+adb logcat -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
logcat_pid=$!
stop_logcat() {
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    logcat_pid=
  fi
}
trap stop_logcat EXIT

# AndroidJUnitRunner can exit normally even when a testcase is red. Preserve
# the raw Android protocol and independently retain the adb and capture codes.
set +e
adb shell am instrument -w -r -e class "$class_csv" "$runner" \
  2>&1 | tee "$receipts/ordinary.instrumentation.txt"
pipeline_status=("${PIPESTATUS[@]}")
set -e
stop_logcat
adb_status="${pipeline_status[0]}"
capture_status="${pipeline_status[1]}"
printf '%s\n' "$adb_status" > "$receipts/ordinary.exit-code.txt"
printf '%s\n' "$capture_status" > "$receipts/ordinary.capture-exit-code.txt"
ordinary_status=1
if [[ "$adb_status" == 0 && "$capture_status" == 0 ]] &&
   awk '
     { sub(/\r$/, "") }
     /^OK \([1-9][0-9]* tests?\)$/ { passed = 1 }
     /^INSTRUMENTATION_CODE: -1$/ { finished = 1 }
     END { exit !(passed && finished) }
   ' "$receipts/ordinary.instrumentation.txt"; then
  ordinary_status=0
fi

# A red ordinary run must not discard independent recovery. The helper starts
# from the same already installed APKs and retains its own force-stop receipts.
recovery_status=not-requested
if [[ "$with_recovery" == true ]]; then
  if bash "$script_dir/android-process-recovery.sh" "$app_id" "$test_id" "$receipts/recovery" \
      2>&1 | tee "$receipts/recovery.console.txt"; then
    recovery_status=0
  else
    recovery_status=1
  fi
fi
printf 'ordinary=%s\nrecovery=%s\n' "$ordinary_status" "$recovery_status" | tee "$receipts/runner-status.txt"
[[ "$ordinary_status" == 0 && "$recovery_status" != 1 ]]

  timeout 15s adb shell pm list instrumentation "$app_id" | tr -d '\r' | grep -F "$runner"
} 2>&1 | tee "$receipts/launch-readiness.txt"
adb logcat -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
logcat_pid=$!
stop_logcat() {
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    logcat_pid=
  fi
}
trap stop_logcat EXIT

# AndroidJUnitRunner can exit normally even when a testcase is red. Preserve
# the raw Android protocol and independently retain the adb and capture codes.
set +e
adb shell am instrument -w -r -e class "$class_csv" "$runner" \
  2>&1 | tee "$receipts/ordinary.instrumentation.txt"
pipeline_status=("${PIPESTATUS[@]}")
set -e
stop_logcat
adb_status="${pipeline_status[0]}"
capture_status="${pipeline_status[1]}"
printf '%s\n' "$adb_status" > "$receipts/ordinary.exit-code.txt"
printf '%s\n' "$capture_status" > "$receipts/ordinary.capture-exit-code.txt"
ordinary_status=1
if [[ "$adb_status" == 0 && "$capture_status" == 0 ]] &&
   awk '
     { sub(/\r$/, "") }
     /^OK \([1-9][0-9]* tests?\)$/ { passed = 1 }
     /^INSTRUMENTATION_CODE: -1$/ { finished = 1 }
     END { exit !(passed && finished) }
   ' "$receipts/ordinary.instrumentation.txt"; then
  ordinary_status=0
fi

# A red ordinary run must not discard independent recovery. The helper starts
# from the same already installed APKs and retains its own force-stop receipts.
recovery_status=not-requested
if [[ "$with_recovery" == true ]]; then
  if bash "$script_dir/android-process-recovery.sh" "$app_id" "$test_id" "$receipts/recovery" \
      2>&1 | tee "$receipts/recovery.console.txt"; then
    recovery_status=0
  else
    recovery_status=1
  fi
fi
printf 'ordinary=%s\nrecovery=%s\n' "$ordinary_status" "$recovery_status" | tee "$receipts/runner-status.txt"
[[ "$ordinary_status" == 0 && "$recovery_status" != 1 ]]
