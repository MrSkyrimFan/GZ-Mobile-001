#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-catalog-proof-and-clone
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'de68bf63a72f08583a5d466e072fb7f5f8a1c335' "$receipt/application-commit.txt"
grep -Fx '5bfe63e640b49558670c586e48d48d72cdbffa07' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularCatalogCodecTest' --tests '*RegularCatalogTest' --tests '*RegularOutputProofTest' --tests '*RegularDetailTest' --tests '*ProCubicPathTest' --tests '*ProCloneRetouchTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
run_group catalog 13 'com.greenezone.gzphotoeditor.AndroidRegularCatalogRouteTest,com.greenezone.gzphotoeditor.AndroidRegularCatalogPanelTest,com.greenezone.gzphotoeditor.AndroidRegularBatchExportStoreTest'
run_group develop 11 'com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionExportTest,com.greenezone.gzphotoeditor.AndroidRegularTiffNativeCodecTest'
run_group clone 6 'com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest,com.greenezone.gzphotoeditor.AndroidProCubicPathGestureTest,com.greenezone.gzphotoeditor.AndroidProSubjectPanelTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
