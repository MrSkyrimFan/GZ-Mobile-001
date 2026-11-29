#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-native-corrected-owner-routes
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'b99d6e92ad244bf47bacd19b4b5e4a1dae1de909' "$receipt/application-commit.txt"
grep -Fx 'a8a65e6c318a3248796048c14fb57ac265a9b16b' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularPanoramaDevelopTest' --tests '*RegularFocusStackTest' --tests '*RegularHdrDevelopTest' --tests '*RegularTextArcTest' --tests '*ProSampledSelectionTest' --tests '*ProSampledHealingTest' --tests '*ProCloneRetouchTest' --tests '*GifTimedCaptionsTest' --tests '*GifPhotoTrackTest' --tests '*RegularWorkingProfileTest' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*.xml "$receipt/"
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
suite_status=0
run_group() {
  local name="$1" count="$2" classes="$3"
  local log="$receipt/instrumentation-$name.txt"
  timeout 720s adb shell am instrument -w -r -e class "$classes" "$runner" | tee "$log" || suite_status=1
  grep -Fx "OK ($count tests)" "$log" || suite_status=1
  grep -Fx "INSTRUMENTATION_CODE: -1" "$log" || suite_status=1
}
run_group precision 3 'com.greenezone.gzphotoeditor.AndroidRegularPanoramaRouteTest,com.greenezone.gzphotoeditor.AndroidRegularFocusRouteTest,com.greenezone.gzphotoeditor.AndroidRegularHdrRouteTest'
run_group profile 5 'com.greenezone.gzphotoeditor.AndroidRegularWorkingProfileTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest'
run_group transforms 5 'com.greenezone.gzphotoeditor.AndroidProColorRangeGestureTest,com.greenezone.gzphotoeditor.AndroidProAdvancedTransformTest,com.greenezone.gzphotoeditor.AndroidProCompoundMaskGestureTest'
run_group regular 4 'com.greenezone.gzphotoeditor.AndroidRegularTextArcRouteTest,com.greenezone.gzphotoeditor.AndroidRegularTextArcPixelsTest'
run_group pro 2 'com.greenezone.gzphotoeditor.AndroidProSampledHealGestureTest,com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest'
run_group gif 13 'com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest,com.greenezone.gzphotoeditor.AndroidGifExportRecoveryTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
