#!/usr/bin/env bash
set -euo pipefail
receipt=regular-png16-cold-host
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^{tree}' | tee "$receipt/checkout-tree.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '7ffa63c8d3ee1e4c6d1f69f00a372a8b9041a57c' "$receipt/application-commit.txt"
grep -Fx 'c3196694df78323f4c72047e92ac83185fbc29ec' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
bash -n .github/scripts/android-test-with-receipts.sh
gradle --no-daemon --stacktrace :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$test_apk" | tee "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
adb install -r "$apk"
adb install -r "$test_apk"
adb shell pm clear "$app_id" | grep -Fx Success
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
test_class='com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest#precisionEntryExposureHistoryNamedReopenAndExportKeepTheExactSource'
adb logcat -c
trap 'adb logcat -d -s GzR04PrecisionProcess:I > "$receipt/process-logcat.txt" || true' EXIT
adb shell am instrument -w -r -e class "$test_class" -e precisionProcessPhase seed "$runner" | tee "$receipt/seed.txt"
grep -Fx 'OK (1 test)' "$receipt/seed.txt"
adb shell am start -W -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" | tee "$receipt/host.txt"
before_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
[[ "$before_pid" =~ ^[1-9][0-9]*$ ]]
adb shell am force-stop "$app_id"
after_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
printf 'external force-stop package=%s before=%s after=%s\n' "$app_id" "$before_pid" "${after_pid:-absent}" | tee "$receipt/force-stop.txt"
[[ -z "$after_pid" ]]
reopen_status=0
adb shell am instrument -w -r -e class "$test_class" -e precisionProcessPhase reopen "$runner" | tee "$receipt/reopen.txt" || reopen_status=1
adb logcat -d -s GzR04PrecisionProcess:I | tee "$receipt/process-logcat.txt"
grep -Fx 'OK (1 test)' "$receipt/reopen.txt" || reopen_status=1
exit "$reopen_status"
