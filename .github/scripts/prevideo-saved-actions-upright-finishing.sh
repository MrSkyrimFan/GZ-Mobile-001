#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-saved-actions-upright-finishing
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '8c9380ae79bc3422bde4d8c0660b42ece8c3dbd4' "$receipt/application-commit.txt"
grep -Fx '7cfd244610c426c296f308264440fc6184f2cdf6' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularHorizontalPerspectiveTest' --tests '*RegularVerticalPerspectiveTest' --tests '*ProEffectActionsTest' --tests '*RegularFrameCodecTest' --tests '*RegularTextParagraphTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
run_group upright 6 'com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest'
run_group actions 1 'com.greenezone.gzphotoeditor.AndroidProEffectActionRouteTest'
run_group finish 8 'com.greenezone.gzphotoeditor.AndroidRegularTextParagraphTest,com.greenezone.gzphotoeditor.AndroidRegularTextParagraphRouteTest,com.greenezone.gzphotoeditor.AndroidRegularFrameTest,com.greenezone.gzphotoeditor.AndroidRegularFrameRouteTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
