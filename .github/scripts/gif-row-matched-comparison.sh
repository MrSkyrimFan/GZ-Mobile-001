#!/usr/bin/env bash
set -euo pipefail
receipt=gif-row-matched-comparison
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'c962065cfed957cd4bbecad2d08ff74e62315035' "$receipt/application-commit.txt"
grep -Fx 'f309568a652388ab646661ed88f07a52e3765f4d' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
source_path='app/src/main/java/com/greenezone/gzphotoeditor/editor/EditedVideoPreviewReader.kt'
[[ "$(git hash-object "$source_path")" == 'da8571dac2ac2b47a39f14e08b3ae7ab7bf04d45' ]]
printf 'baseline %s\ncandidate %s\n' 'faeb4869de36a4fda19734b4ae52e0b2afdf6236' 'da8571dac2ac2b47a39f14e08b3ae7ab7bf04d45' > "$receipt/reader-sources.txt"
temp="$RUNNER_TEMP/gz-gif-row-match"
mkdir -p "$temp"
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
cp "$apk" "$temp/candidate.apk"
cp "$test_apk" "$temp/instrumentation.apk"
git show 'faeb4869de36a4fda19734b4ae52e0b2afdf6236' > "$source_path"
[[ "$(git hash-object "$source_path")" == 'faeb4869de36a4fda19734b4ae52e0b2afdf6236' ]]
[[ "$(git diff --name-only)" == "$source_path" ]]
gradle --no-daemon --stacktrace :app:assembleDebug
cp "$apk" "$temp/baseline.apk"
git show "HEAD:$source_path" > "$source_path"
[[ "$(git hash-object "$source_path")" == 'da8571dac2ac2b47a39f14e08b3ae7ab7bf04d45' ]]
sha256sum "$temp/"*.apk | tee "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$temp/candidate.apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$temp/instrumentation.apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
adb install -r "$temp/instrumentation.apk"
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
profile='com.greenezone.gzphotoeditor.AndroidGifPreparationProfileTest#originalSizeNeutralPortraitTrimMeasuresPreparationBeforeDestinationPicker'
profile_one() {
  local variant="$1" run="$2"
  adb install -r "$temp/$variant.apk"
  adb shell pm clear "$app_id" | grep -Fx Success
  adb logcat -c
  set +e
  adb shell am instrument -w -r -e class "$profile" "$runner" | tee "$receipt/$run-$variant.txt"
  local status="${PIPESTATUS[0]}"
  set -e
  adb logcat -d -s GzGifDefaultProfile:I GzGifJobStage:D GzGifExportStage:D GzGifReaderStage:D GzGifEncodeStage:D GzGifExportRoute:D > "$receipt/$run-$variant-logcat.txt"
  [[ "$status" == 0 ]]
  grep -Fx 'OK (1 test)' "$receipt/$run-$variant.txt"
  grep -F 'preparationToPickerMs=' "$receipt/$run-$variant-logcat.txt"
}
profile_one baseline 1
profile_one candidate 1
profile_one candidate 2
profile_one baseline 2
profile_one baseline 3
profile_one candidate 3
