#!/usr/bin/env bash
set -euo pipefail
receipt=pro-01-owner-path
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tee "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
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
status=0
adb shell am instrument -w -r -e class 'com.greenezone.gzphotoeditor.AndroidU1ProBaselineTest#newShapeMovesImmediatelyFromItsStylePanel' "$test_id/androidx.test.runner.AndroidJUnitRunner" | tee "$receipt/instrumentation.txt" || status=1
adb logcat -d -s GzProComposition:I | tee "$receipt/events.txt"
adb logcat -d | tail -n 400 > "$receipt/logcat.txt"
grep -F 'OK (1 test)' "$receipt/instrumentation.txt" || status=1
exit "$status"
