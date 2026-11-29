#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-encoded-palette-and-native-reopen
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'e862e9e8e706ef02ef0c0636fc3651213be8c16a' "$receipt/application-commit.txt"
grep -Fx '70d1ace0bed3ea95579eacb24926d214f363a87b' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*GifFixedColorsTest' --tests '*GifPhotoTrackTest' --tests '*GifTimedCaptionsTest' --tests '*RegularTextArcTest' --tests '*RegularStickerCodecTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
run_group gif 11 'com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest'
run_group precision 3 'com.greenezone.gzphotoeditor.AndroidRegularPanoramaRouteTest,com.greenezone.gzphotoeditor.AndroidRegularFocusRouteTest,com.greenezone.gzphotoeditor.AndroidRegularHdrRouteTest'
run_group regular 4 'com.greenezone.gzphotoeditor.AndroidRegularTextArcRouteTest,com.greenezone.gzphotoeditor.AndroidRegularTextArcPixelsTest'
run_group pro 1 'com.greenezone.gzphotoeditor.AndroidProArrangementGestureTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
