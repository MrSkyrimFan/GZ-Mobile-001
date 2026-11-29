#!/usr/bin/env bash
set -euo pipefail
receipt=p79-gif-api35-direct-codec-diag
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '5eb44088f0901aabc22c739af161143fdf37f6a6' "$receipt/application-commit.txt"
grep -Fx '781d79c67ae6189cfb7bb0715b5493aff55fc273' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*GifYuvColorCacheTest' --tests '*GifPausedFrameRequestsTest' :app:assembleDebug :app:assembleDebugAndroidTest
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
adb shell getprop ro.build.fingerprint > "$receipt/build-fingerprint.txt"
adb shell dumpsys media.codec > "$receipt/media-codecs-before.txt"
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
run_group route 1 'com.greenezone.gzphotoeditor.AndroidGifCodecRouteDiagnosticTest'
run_group borrowed 3 'com.greenezone.gzphotoeditor.AndroidGifBorrowedArgbParityTest'
run_group bulk 3 'com.greenezone.gzphotoeditor.AndroidGifBulkRowEquivalenceTest'
run_group playback 7 'com.greenezone.gzphotoeditor.AndroidGifWorkspacePlaybackTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d -s GzGifCodecDiag GzGifReaderStage GzGifPreview GzGifExportStage > "$receipt/gif-codec-log.txt"
adb shell dumpsys media.codec > "$receipt/media-codecs-after.txt"
adb logcat -d | tail -n 1400 > "$receipt/logcat.txt"
exit "$suite_status"
