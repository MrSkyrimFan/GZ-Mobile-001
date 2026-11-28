#!/usr/bin/env bash
set -euo pipefail
receipt=gif-original-row-reuse
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'c962065cfed957cd4bbecad2d08ff74e62315035' "$receipt/application-commit.txt"
grep -Fx 'f309568a652388ab646661ed88f07a52e3765f4d' "$receipt/application-tree.txt"
source <(sed '/^ordinary_status=0/,$d' .github/scripts/android-test-with-receipts.sh)
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi "$GZ_EXPECTED_GUEST_HEAP" "$receipt/heap.txt"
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
test_class='com.greenezone.gzphotoeditor.AndroidGifOriginalRowReuseTest,com.greenezone.gzphotoeditor.AndroidGifPreparationProfileTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (3 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d > "$receipt/logcat.txt"
exit "$suite_status"
