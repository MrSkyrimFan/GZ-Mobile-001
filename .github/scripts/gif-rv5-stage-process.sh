#!/usr/bin/env bash
set -euo pipefail
receipt=gif-rv5-stage-process
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^{tree}' | tee "$receipt/checkout-tree.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'd1ebe3e3fb3284604fd5c85d8a35b3faec316eeb' "$receipt/application-commit.txt"
grep -Fx 'adc5f2cf3eacd01c8c8c3cc9155008b3219e7b03' "$receipt/application-tree.txt"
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
test_class='com.greenezone.gzphotoeditor.AndroidGifExportStageProcessTest#verifyRetainedGifRetry'
adb logcat -c
adb shell am instrument -w -r -e class "$test_class" -e processPhase seed "$runner" | tee "$receipt/seed.txt"
grep -Fx 'OK (1 test)' "$receipt/seed.txt"
adb shell am start -W -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" | tee "$receipt/host.txt"
before_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
[[ "$before_pid" =~ ^[1-9][0-9]*$ ]]
adb shell am force-stop "$app_id"
after_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
printf 'external force-stop package=%s before=%s after=%s\n' "$app_id" "$before_pid" "${after_pid:-absent}" | tee "$receipt/force-stop.txt"
[[ -z "$after_pid" ]]
reopen_status=0
adb shell am instrument -w -r -e class "$test_class" -e processPhase reopen "$runner" | tee "$receipt/reopen.txt" || reopen_status=1
adb logcat -d -s GzGifStageProcess:I | tee "$receipt/process-logcat.txt"
grep -Fx 'OK (1 test)' "$receipt/reopen.txt" || reopen_status=1
grep -E 'seed pid=[0-9]+ request=.* stageSha=[0-9a-f]{64} phase=RETRY refusedPublication=true' "$receipt/process-logcat.txt" || reopen_status=1
grep -E 'reopen seedPid=[0-9]+ pid=[0-9]+ request=.* stageSha=[0-9a-f]{64} freshPicker=true decoded=true oldDestinationKept=true cleanup=true' "$receipt/process-logcat.txt" || reopen_status=1
exit "$reopen_status"
