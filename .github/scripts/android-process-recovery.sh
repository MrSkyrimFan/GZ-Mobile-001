#!/usr/bin/env bash
set -euo pipefail

# Run the canonical process recovery routes on the already installed test APK pair.
if [[ $# != 3 ]]; then
  echo "Usage: android-process-recovery.sh APP_ID TEST_ID RECEIPTS_DIR" >&2
  exit 2
fi
app_id=$1
test_id=$2
receipt_dir=$3
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]]
mkdir -p "$receipt_dir"
test_class='com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest#verifyNativeRecovery'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
recovery_status=0
for phase in seed reopen; do
  if ! adb shell am instrument -w -r -e class "$test_class" -e u1ProcessPhase "$phase" "$runner" \
    | tee "$receipt_dir/u1-native-process-$phase.txt"; then
    recovery_status=1
    break
  fi
  if ! grep -F 'OK (1 test)' "$receipt_dir/u1-native-process-$phase.txt"; then
    recovery_status=1
    break
  fi
  if [[ "$phase" == seed ]]; then
    adb shell am force-stop "$app_id"
  fi
done
adb logcat -d -s GzU1Process:I | tee "$receipt_dir/u1-native-process-logcat.txt"
standalone_status=0
if adb shell pm clear "$app_id" | grep -Fx Success; then
  for phase in standalone-seed standalone-reopen; do
    if ! adb shell am instrument -w -r -e class "$test_class" -e u1ProcessPhase "$phase" "$runner" \
      | tee "$receipt_dir/r12-regular-process-$phase.txt"; then
      standalone_status=1
      break
    fi
    if ! grep -F 'OK (1 test)' "$receipt_dir/r12-regular-process-$phase.txt"; then
      standalone_status=1
      break
    fi
    if [[ "$phase" == standalone-seed ]]; then
      # Record whether instrumentation left a live target before the external stop.
      before_pid="$(adb shell ps -A -o PID,NAME | awk -v app="$app_id" '$2 == app { print $1 }')"
      adb shell am force-stop "$app_id"
      after_pid="$(adb shell ps -A -o PID,NAME | awk -v app="$app_id" '$2 == app { print $1 }')"
      printf 'external force-stop package=%s before=%s after=%s\n' \
        "$app_id" "${before_pid:-absent}" "${after_pid:-absent}" \
        | tee "$receipt_dir/r12-regular-process-force-stop.txt"
      if [[ -n "$after_pid" ]]; then
        standalone_status=1
        break
      fi
    fi
  done
else
  standalone_status=1
fi
adb logcat -d -s GzR12Process:I | tee "$receipt_dir/r12-regular-process-logcat.txt"
pro_status=0
if adb shell pm clear "$app_id" | grep -Fx Success; then
  for phase in pro01-seed pro01-reopen; do
    if ! adb shell am instrument -w -r -e class "$test_class" -e u1ProcessPhase "$phase" "$runner" \
      | tee "$receipt_dir/pro01-native-process-$phase.txt"; then
      pro_status=1
      break
    fi
    if ! grep -F 'OK (1 test)' "$receipt_dir/pro01-native-process-$phase.txt"; then
      pro_status=1
      break
    fi
    if [[ "$phase" == pro01-seed ]]; then
      # Instrumentation can exit its process. Start a real host, verify it is
      # alive, then exercise external force-stop before the cold reopen.
      if ! adb shell am start -W -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" \
           | tee "$receipt_dir/pro01-native-process-start.txt"; then
        pro_status=1
        break
      fi
      before_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
      if [[ ! "$before_pid" =~ ^[1-9][0-9]*$ ]]; then
        printf 'Expected one live Pro host before force-stop, observed %s\n' "$before_pid"
        pro_status=1
        break
      fi
      adb shell am force-stop "$app_id"
      after_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
      printf 'external force-stop package=%s before=%s after=%s\n' \
        "$app_id" "$before_pid" "${after_pid:-absent}" \
        | tee "$receipt_dir/pro01-native-process-force-stop.txt"
      if [[ -n "$after_pid" ]]; then
        pro_status=1
        break
      fi
    fi
  done
else
  pro_status=1
fi
adb logcat -d -s GzPro01Process:I | tee "$receipt_dir/pro01-native-process-logcat.txt"
if [[ "$recovery_status" != 0 || "$standalone_status" != 0 || "$pro_status" != 0 ]]; then exit 1; fi
