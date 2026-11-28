#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-a-ui-baseline
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
expected_parent=d70c5b827ed754f14f59f74070715051f0687e9f
git rev-parse HEAD^ | tee "$receipt/baseline.txt"
grep -Fx "$expected_parent" "$receipt/baseline.txt"
git diff --exit-code "$expected_parent" HEAD -- app/src/main app/build.gradle.kts gradle gradle.properties settings.gradle.kts build.gradle.kts .github/scripts/android-test-with-receipts.sh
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
test_class='com.greenezone.gzphotoeditor.AndroidPro01SharedAnchorsTest#baselineRegularToolsInlineAndProToolsAndStackAreModal'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt"
grep -Fx 'OK (1 test)' "$receipt/instrumentation.txt"
for name in regular-inline pro-modal-tools pro-modal-stack; do
  adb exec-out run-as "$app_id" cat "files/pre-video-a-ui/$name.png" > "$receipt/$name.png"
  test -s "$receipt/$name.png"
done
adb logcat -d -s GzPreVideoA:I | tee "$receipt/navigation.txt"
