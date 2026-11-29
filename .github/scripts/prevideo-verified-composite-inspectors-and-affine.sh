#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-verified-composite-inspectors-and-affine
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'afb6c8cb846d934de83b3dfa1b53a5becefee22f' "$receipt/application-commit.txt"
grep -Fx 'a51701585e2631c061c00870adf5f3af59343685' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularPanoramaDevelopTest' --tests '*RegularPanoramaMergeTest' --tests '*RegularFocusStackTest' --tests '*RegularHdrDevelopTest' --tests '*ProSampledSelectionTest' --tests '*ProPrecisionProjectionTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
run_group regular 3 'com.greenezone.gzphotoeditor.AndroidRegularPanoramaRouteTest,com.greenezone.gzphotoeditor.AndroidRegularFocusRouteTest,com.greenezone.gzphotoeditor.AndroidRegularHdrRouteTest'
run_group pro 5 'com.greenezone.gzphotoeditor.AndroidProColorRangeGestureTest,com.greenezone.gzphotoeditor.AndroidProAdvancedTransformTest,com.greenezone.gzphotoeditor.AndroidProCompoundMaskGestureTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
