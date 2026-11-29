#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-focus-affine-photo-details-api35
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'ce93e8314f26ee339244ffd143316f6731663398' "$receipt/application-commit.txt"
grep -Fx '8a4577de155bf8780b0d2163173498d23ae2a869' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularFocusStackTest' --tests '*RegularHdrDevelopTest' --tests '*RegularHdrMergeTest' --tests '*RegularOutputProofTest' --tests '*ProPrecisionProjectionTest' --tests '*ProCubicPathTest' --tests '*RegularCatalogCodecTest' --tests '*RegularDetailTest' --tests '*DngLosslessJpegTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
run_group precision 6 'com.greenezone.gzphotoeditor.AndroidRegularHdrRouteTest,com.greenezone.gzphotoeditor.AndroidRegularFocusRouteTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest'
run_group catalog 8 'com.greenezone.gzphotoeditor.AndroidRegularCatalogRouteTest,com.greenezone.gzphotoeditor.AndroidRegularCatalogPanelTest'
run_group pro 11 'com.greenezone.gzphotoeditor.AndroidProAdvancedTransformTest,com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest,com.greenezone.gzphotoeditor.AndroidProCubicPathGestureTest,com.greenezone.gzphotoeditor.AndroidProDepartureContractTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
