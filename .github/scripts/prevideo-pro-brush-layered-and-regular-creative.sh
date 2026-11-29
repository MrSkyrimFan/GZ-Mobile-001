#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-pro-brush-layered-and-regular-creative
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'd54696272ee5b3f33607a9d6f72ab3f7dc5c7b39' "$receipt/application-commit.txt"
grep -Fx '4cc7a3e129c51bfe9e2a2e0ad2ee89bf0c2f4fa8' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*ProBrushDynamicsTest' --tests '*ProStrokeSamplingTest' --tests '*ProPsdCodecTest' --tests '*RegularTextParagraphTest' --tests '*RegularFrameCodecTest' --tests '*RegularStickerCodecTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
run_group pro 8 'com.greenezone.gzphotoeditor.AndroidProBrushDynamicsTest,com.greenezone.gzphotoeditor.ProCanvasInteractionTest'
run_group layered 8 'com.greenezone.gzphotoeditor.AndroidProOraArchiveTest,com.greenezone.gzphotoeditor.AndroidProOraInteropTest,com.greenezone.gzphotoeditor.AndroidProOraRouteTest,com.greenezone.gzphotoeditor.AndroidProOraExportOwnershipTest'
run_group regular 8 'com.greenezone.gzphotoeditor.AndroidRegularTextParagraphPixelsTest,com.greenezone.gzphotoeditor.AndroidRegularTextParagraphRouteTest,com.greenezone.gzphotoeditor.AndroidRegularFramePixelsTest,com.greenezone.gzphotoeditor.AndroidRegularFrameRouteTest'
run_group creative 7 'com.greenezone.gzphotoeditor.AndroidRegularStickerLibraryTest,com.greenezone.gzphotoeditor.AndroidRegularStickerRouteTest,com.greenezone.gzphotoeditor.AndroidRegularCustomStickerStoreTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
