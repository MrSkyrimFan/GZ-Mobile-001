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
pro_main="$app_id/com.greenezone.gzphotoeditor.MainActivity"

pro_host_pid() {
  adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }'
}

wait_for_pro_stop() {
  local attempt pid
  for ((attempt = 0; attempt < 20; attempt++)); do
    if ! pid="$(pro_host_pid)"; then
      printf '%s' unknown
      return 1
    fi
    [[ -n "$pid" ]] || return 0
    sleep .25
  done
  printf '%s' "$pid"
  return 1
}

pro_main_is_resumed() {
  adb shell dumpsys activity activities | tr -d '\r' | awk -v component="$pro_main" '
    /[Rr]esumedActivity[:=]/ {
      for (i = 1; i <= NF; i++) if ($i == component) resumed = 1
    }
    END { exit !resumed }'
}

pro_launch_diagnostics() {
  adb logcat -d -b system -v threadtime -t 120 -s ActivityManager:I ActivityTaskManager:I \
    | tee "$receipt_dir/pro01-native-process-launch-system.txt" || true
  adb logcat -d -b crash -v threadtime -t 80 \
    | tee "$receipt_dir/pro01-native-process-launch-crash.txt" || true
}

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
      if ! seed_pid="$(adb logcat -d -v raw -s GzPro01Process:I | tr -d '\r' | sed -nE \
        's/^seed pid=([1-9][0-9]*) actualShape=true actualBlend=true roundTrip=true namedSave=true$/\1/p')" \
        || [[ ! "$seed_pid" =~ ^[1-9][0-9]*$ ]]; then
        echo 'Expected one successful Pro seed PID marker.'
        pro_status=1
        break
      fi
      # Android can report the test result before completing target process teardown.
      if ! wait_for_pro_stop >/dev/null; then
        echo 'Pro seed target did not exit after instrumentation.'
        pro_launch_diagnostics
        pro_status=1
        break
      fi
      if ! adb shell am start -S -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$pro_main" \
        | tr -d '\r' | tee "$receipt_dir/pro01-native-process-start.txt" \
        || ! grep -Fxq 'Status: ok' "$receipt_dir/pro01-native-process-start.txt"; then
        pro_launch_diagnostics
        pro_status=1
        break
      fi
      before_pid=
      for ((attempt = 0; attempt < 20; attempt++)); do
        if observed="$(pro_host_pid)" && [[ "$observed" =~ ^[1-9][0-9]*$ && "$observed" != "$seed_pid" ]] \
          && pro_main_is_resumed && [[ "$(pro_host_pid)" == "$observed" ]]; then
          before_pid="$observed"
          break
        fi
        sleep .25
      done
      if [[ -z "$before_pid" ]]; then
        printf 'Expected resumed Pro host %s with a fresh live PID, observed %s\n' "$pro_main" "$observed"
        pro_launch_diagnostics
        pro_status=1
        break
      fi
      printf 'resumed component=%s pid=%s seed=%s\n' "$pro_main" "$before_pid" "$seed_pid" \
        | tee -a "$receipt_dir/pro01-native-process-start.txt"
      adb shell am force-stop "$app_id"
      after_pid="$(wait_for_pro_stop)" || pro_status=1
      printf 'external force-stop package=%s before=%s after=%s\n' \
        "$app_id" "$before_pid" "${after_pid:-absent}" \
        | tee "$receipt_dir/pro01-native-process-force-stop.txt"
      if [[ "$pro_status" != 0 ]]; then
        pro_launch_diagnostics
        break
      fi
    fi
  done
else
  pro_status=1
fi
adb logcat -d -v threadtime -s GzPro01Process:I | tee "$receipt_dir/pro01-native-process-logcat.txt"
if [[ "$pro_status" == 0 ]]; then
  reopen_pid="$(sed -nE "s/^.*GzPro01Process: reopen seedPid=$seed_pid pid=([1-9][0-9]*) nativeShape=true actualNamedOpen=true durableReopenEdit=true opacity=52 blend=HARD_LIGHT originalSource=true[[:space:]]*$/\1/p" \
    "$receipt_dir/pro01-native-process-logcat.txt")"
  if [[ ! "$reopen_pid" =~ ^[1-9][0-9]*$ || "$reopen_pid" == "$seed_pid" || "$reopen_pid" == "$before_pid" ]]; then
    printf 'Expected one Pro reopen PID distinct from seed %s and stopped host %s, observed %s\n' \
      "$seed_pid" "$before_pid" "$reopen_pid"
    pro_status=1
  fi
fi
if [[ "$recovery_status" != 0 || "$standalone_status" != 0 || "$pro_status" != 0 ]]; then exit 1; fi
