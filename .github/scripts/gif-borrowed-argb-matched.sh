#!/usr/bin/env bash
set -euo pipefail
receipt=gif-borrowed-argb-matched
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '1038b8110692e1ac510cde87d9a0519823a78d2c' "$receipt/application-commit.txt"
grep -Fx 'add930cc404ff910cdb9f29c16e5830d7b7e8828' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
source_paths=(
  'app/src/main/java/com/greenezone/gzphotoeditor/editor/EditedVideoPreviewReader.kt'
  'app/src/main/java/com/greenezone/gzphotoeditor/editor/GifEncoder.kt'
  'app/src/main/java/com/greenezone/gzphotoeditor/editor/GifPalette.kt'
  'app/src/main/java/com/greenezone/gzphotoeditor/editor/VideoGifSource.kt'
)
printf 'baseline-app %s\ncandidate-app %s\n' 'e3d86fe62c5bc0974b04bfb38a40c994724d15e4' '1038b8110692e1ac510cde87d9a0519823a78d2c' > "$receipt/source-variants.txt"
temp="$RUNNER_TEMP/gz-gif-argb-match"
mkdir -p "$temp"
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
cp "$apk" "$temp/candidate.apk"
cp "$test_apk" "$temp/instrumentation.apk"
git diff --quiet
for source_path in "${source_paths[@]}"; do
  printf '%s %s %s\n' "$source_path" "$(git rev-parse 'e3d86fe62c5bc0974b04bfb38a40c994724d15e4:'"$source_path")" "$(git rev-parse 'HEAD:'"$source_path")" >> "$receipt/source-variants.txt"
  git show 'e3d86fe62c5bc0974b04bfb38a40c994724d15e4:'"$source_path" > "$source_path"
  [[ "$(git hash-object "$source_path")" == "$(git rev-parse 'e3d86fe62c5bc0974b04bfb38a40c994724d15e4:'"$source_path")" ]]
done
diff <(printf '%s\n' "${source_paths[@]}" | sort) <(git diff --name-only | sort)
gradle --no-daemon --stacktrace :app:assembleDebug
cp "$apk" "$temp/baseline.apk"
for source_path in "${source_paths[@]}"; do
  git show "HEAD:$source_path" > "$source_path"
done
git diff --quiet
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
  timeout 120s adb shell am instrument -w -r -e gifStageBenchmark true -e class "$profile" "$runner" | tee "$receipt/$run-$variant.txt"
  local status="${PIPESTATUS[0]}"
  set -e
  adb logcat -d -s GzGifDefaultProfile:I GzGifJobStage:D GzGifExportStage:D GzGifReaderStage:D GzGifEncodeStage:D GzGifExportRoute:D > "$receipt/$run-$variant-logcat.txt"
  [[ "$status" == 0 ]]
  grep -Fx 'OK (1 test)' "$receipt/$run-$variant.txt"
  grep -F 'preparationToPickerMs=' "$receipt/$run-$variant-logcat.txt"
  local stage provider
  stage="$(sed -n 's/.*stageSha256=\([0-9a-f]\{64\}\).*/\1/p' "$receipt/$run-$variant-logcat.txt")"
  provider="$(sed -n 's/.*providerSha256=\([0-9a-f]\{64\}\).*/\1/p' "$receipt/$run-$variant-logcat.txt")"
  [[ "$stage" =~ ^[0-9a-f]{64}$ && "$stage" == "$provider" ]]
  printf '%s %s %s\n' "$run" "$variant" "$stage" >> "$receipt/stage-digests.txt"
  if [[ "$variant" == "candidate" ]]; then
    grep -E 'GzGifEncodeStage.*borrowedArgbFrames=[1-9][0-9]*' "$receipt/$run-$variant-logcat.txt"
  fi
}
profile_one baseline 1
profile_one candidate 1
profile_one candidate 2
profile_one baseline 2
profile_one baseline 3
profile_one candidate 3
[[ "$(wc -l < "$receipt/stage-digests.txt")" == 6 ]]
[[ "$(cut -d' ' -f3 "$receipt/stage-digests.txt" | sort -u | wc -l)" == 1 ]]
