#!/usr/bin/env bash
set -euo pipefail
receipt=regular-compact-catalog-xmp-and-wide-preview
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'aa1033fa28fdaf3beb869ad65f8df7c2913829c1' "$receipt/application-commit.txt"
grep -Fx 'b9225d449d68ba71d4778a6633de0f631146bb0a' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularCatalogXmpTest' --tests '*RegularCatalogCodecTest' --tests '*RegularOpticsTest' --tests '*PrecisionWorkingProfilesTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
  timeout 720s adb shell am instrument -w -r -e catalogRouteTrace true -e class "$classes" "$runner" | tee "$log" || suite_status=1
  local test_word=tests
  if [[ "$count" == 1 ]]; then test_word=test; fi
  grep -Fx "OK ($count $test_word)" "$log" || suite_status=1
  grep -Fx "INSTRUMENTATION_CODE: -1" "$log" || suite_status=1
}
run_group catalog 11 'com.greenezone.gzphotoeditor.AndroidRegularCatalogRouteTest'
run_group panel 4 'com.greenezone.gzphotoeditor.AndroidRegularCatalogPanelTest'
run_group wide 2 'com.greenezone.gzphotoeditor.AndroidRegularWidePreviewTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
