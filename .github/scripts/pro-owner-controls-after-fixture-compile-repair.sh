#!/usr/bin/env bash
set -euo pipefail
receipt=pro-owner-controls-after-fixture-compile-repair
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '539a531b3a176ca8913dbc9f7b697aebc06a47ca' "$receipt/application-commit.txt"
grep -Fx '528eec19ceca2b50142dcc74242f1795d200247f' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*ProCubicPathTest' --tests '*ProBrushDynamicsTest' --tests '*ProStylusTiltTest' --tests '*ProLiquifyModesTest' --tests '*ProLiquifyWarpTest' --tests '*ProColorRangeSetOperationsTest' --tests '*ProArtboardGuidesTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
  local test_word=tests
  if [[ "$count" == 1 ]]; then test_word=test; fi
  grep -Fx "OK ($count $test_word)" "$log" || suite_status=1
  grep -Fx "INSTRUMENTATION_CODE: -1" "$log" || suite_status=1
}
run_group vector 1 'com.greenezone.gzphotoeditor.AndroidProCubicStrokeGestureTest'
run_group input 3 'com.greenezone.gzphotoeditor.AndroidProStylusTiltTest'
run_group liquify 3 'com.greenezone.gzphotoeditor.AndroidProLiquifyGestureTest,com.greenezone.gzphotoeditor.AndroidProMaterialRetextureModelTest'
run_group selection 2 'com.greenezone.gzphotoeditor.AndroidProColorRangeGestureTest'
run_group guides 3 'com.greenezone.gzphotoeditor.AndroidProAdvancedTransformTest'
run_group existing 6 'com.greenezone.gzphotoeditor.AndroidProWorkspaceToolsTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
