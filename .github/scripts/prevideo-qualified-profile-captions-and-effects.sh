#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-qualified-profile-captions-and-effects
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'd9ad394fb08d7f65598830bd3c37d8cc9c6238ea' "$receipt/application-commit.txt"
grep -Fx 'd751e18ea2abb136931ecc5e28ff5760d03c01fe' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularWorkingProfileTest' --tests '*RegularDetailTest' --tests '*RegularOutputProofTest' --tests '*GifTimedCaptionsTest' --tests '*GifPhotoTrackTest' --tests '*ProGroupMaskTest' --tests '*ProLayerTreeTest' --tests '*ProEffectStackTest' --tests '*RegularCatalogTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
run_group profile 5 'com.greenezone.gzphotoeditor.AndroidRegularWorkingProfileTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest'
run_group regular 2 'com.greenezone.gzphotoeditor.AndroidRegularJpegMetadataTest'
run_group groups 5 'com.greenezone.gzphotoeditor.AndroidProPassThroughGroupGestureTest,com.greenezone.gzphotoeditor.AndroidProPassThroughGroupRasterTest,com.greenezone.gzphotoeditor.AndroidProGroupMaskRasterTest'
run_group pro 6 'com.greenezone.gzphotoeditor.AndroidProPaintedEffectMaskGestureTest,com.greenezone.gzphotoeditor.AndroidProPaintedEffectMaskRasterTest,com.greenezone.gzphotoeditor.AndroidProOrderedEffectsPanelTest'
run_group gif 15 'com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest,com.greenezone.gzphotoeditor.AndroidGifExportRecoveryTest,com.greenezone.gzphotoeditor.AndroidGifBorrowedArgbParityTest'
run_group collage 7 'com.greenezone.gzphotoeditor.AndroidCollageTwentyTileCustodyTest,com.greenezone.gzphotoeditor.CollageExportUiTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
