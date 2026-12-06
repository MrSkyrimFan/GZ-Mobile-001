#!/usr/bin/env bash
set -euo pipefail

# Exercise the exact mounted Display P3 retry across a separate app process.
[[ $# == 1 ]]
receipt_dir=$1
mkdir -p "$receipt_dir"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging pilot-input/app.apk | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging pilot-input/test.apk | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]]
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
method='com.greenezone.gzphotoeditor.AndroidRegularTiffSharpeningRouteTest#pngOutputSharpeningSurvivesNamedReopenAndColdRetryWithoutChangingTheSource'

adb shell pm clear "$app_id" | tr -d '\r' | grep -Fx Success
phase() {
  local name=$1
  adb shell am instrument -w -r -e class "$method" -e r08P3RetryPhase "$name" "$runner" \
    | tee "$receipt_dir/r08-p3-retry-$name.txt"
  grep -F 'OK (1 test)' "$receipt_dir/r08-p3-retry-$name.txt"
}
phase seed

pid_for_app() {
  adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }'
}

adb shell am start -W -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" \
  | tee "$receipt_dir/r08-p3-retry-activity.txt"
before="$(pid_for_app)"
[[ -n "$before" ]]
adb shell am force-stop "$app_id"
after="$(pid_for_app)"
[[ -z "$after" ]]
printf 'external force-stop package=%s before=%s after=%s\n' "$app_id" "$before" "${after:-absent}" \
  | tee "$receipt_dir/r08-p3-retry-force-stop.txt"

adb logcat -c
phase reopen
adb logcat -d -s GzR08P3Retry:I | tee "$receipt_dir/r08-p3-retry-pids.txt"
grep -E 'Verified process transition [0-9]+ to [0-9]+' "$receipt_dir/r08-p3-retry-pids.txt"
