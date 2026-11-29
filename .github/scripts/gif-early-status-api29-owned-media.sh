#!/usr/bin/env bash
set -euo pipefail
receipt=gif-early-status-api29-owned-media
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '025a1ec81aa718f7ae7efc6a0fcc0d2617828324' "$receipt/application-commit.txt"
grep -Fx 'aefd624eb68a1f40c8fa7e8789612ac11f4d8c7c' "$receipt/application-tree.txt"
# Only the Android 10 CI job opts in. These are emulator properties, not app flags.
if [[ -n "${GZ_CI_HEAP_MIB:-}" ]]; then
  [[ "$GZ_CI_HEAP_MIB" == "256" ]] || {
    echo "Unsupported CI heap budget: $GZ_CI_HEAP_MIB" >&2
    exit 1
  }
  adb_ci() { timeout 15s adb -s emulator-5554 "$@"; }
  guest_prop() { adb_ci shell getprop "$1" | tr -d '\r'; }
  # pidof can include other processes temporarily sharing the zygote64 name.
  # The framework VM owner is the single zygote64 whose parent is init (PID 1).
  zygote_owner() {
    adb_ci shell ps -A -o PID,PPID,NAME | tr -d '\r' |
      awk '$2 == 1 && $3 == "zygote64" { print $1 }'
  }
  [[ "$(guest_prop ro.kernel.qemu)" == "1" ]] || {
    echo "Heap setup requires the CI emulator." >&2
    exit 1
  }
  [[ "$(guest_prop ro.build.version.sdk)" == "29" ]] || {
    echo "Heap setup is restricted to the Android 10 CI job." >&2
    exit 1
  }
  echo "Android 10 heap before setup:"
  echo "dalvik.vm.heapsize=$(guest_prop dalvik.vm.heapsize)"
  echo "dalvik.vm.heapgrowthlimit=$(guest_prop dalvik.vm.heapgrowthlimit)"
  old_zygote=$(zygote_owner)
  [[ "$old_zygote" =~ ^[0-9]+$ ]] || {
    echo "Expected one running Android 10 zygote64." >&2
    exit 1
  }

  adb_ci root
  adb_ci wait-for-device
  [[ "$(adb_ci shell id -u | tr -d '\r')" == "0" ]] || {
    echo "The CI image must allow adb root to set its heap properties." >&2
    exit 1
  }
  # AndroidRuntime reads these when the zygote starts. Setting them after boot
  # alone cannot change heaps inherited by subsequently launched applications.
  adb_ci shell stop
  stop_deadline=$((SECONDS + 30))
  while [[ "$(guest_prop init.svc.zygote)" != "stopped" ]]; do
    (( SECONDS < stop_deadline )) || {
      echo "Android zygote did not stop within 30 seconds." >&2
      exit 1
    }
    sleep 1
  done
  adb_ci shell setprop dalvik.vm.heapsize 256m
  adb_ci shell setprop dalvik.vm.heapgrowthlimit 256m
  adb_ci shell setprop sys.boot_completed 0
  adb_ci shell start

  deadline=$((SECONDS + 120))
  booted=false
  while (( SECONDS < deadline )); do
    if [[ "$(guest_prop sys.boot_completed)" == "1" ]]; then
      booted=true
      break
    fi
    sleep 2
  done
  [[ "$booted" == "true" ]] || {
    echo "Android framework did not restart within 120 seconds." >&2
    exit 1
  }
  new_zygote=$(zygote_owner)
  zygote_state=$(guest_prop init.svc.zygote)
  heap=$(guest_prop dalvik.vm.heapsize)
  growth=$(guest_prop dalvik.vm.heapgrowthlimit)
  echo "Android 10 heap after framework restart:"
  echo "init-owned zygote64=$old_zygote -> $new_zygote; state=$zygote_state"
  echo "dalvik.vm.heapsize=$heap"
  echo "dalvik.vm.heapgrowthlimit=$growth"
  [[ "$new_zygote" =~ ^[0-9]+$ && "$new_zygote" != "$old_zygote" && "$zygote_state" == "running" ]] || {
    echo "A fresh zygote64 was not verified." >&2
    exit 1
  }
  [[ "$heap" == "256m" && "$growth" == "256m" ]] || {
    echo "Android 10 guest heap preflight failed." >&2
    exit 1
  }
  # The framework restart can re-enable the keyguard; retain runner behavior.
  adb_ci shell input keyevent 82
fi

adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi "${GZ_CI_HEAP_MIB:-192}m" "$receipt/heap.txt"
source_paths=(
  'app/src/main/java/com/greenezone/gzphotoeditor/ui/GifExportRecovery.kt'
  'app/src/main/java/com/greenezone/gzphotoeditor/ui/VideoGifProgress.kt'
  'app/src/main/java/com/greenezone/gzphotoeditor/ui/VideoGifScreen.kt'
)
printf 'baseline-app %s\ncandidate-app %s\n' '63d152d2d23ce8fdde2a842903a1f52b5c0597c9' '025a1ec81aa718f7ae7efc6a0fcc0d2617828324' > "$receipt/source-variants.txt"
temp="$RUNNER_TEMP/gz-gif-argb-match"
mkdir -p "$temp"
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
cp "$apk" "$temp/candidate.apk"
cp "$test_apk" "$temp/instrumentation.apk"
git diff --quiet
for source_path in "${source_paths[@]}"; do
  baseline_blob="$(git rev-parse '63d152d2d23ce8fdde2a842903a1f52b5c0597c9:'"$source_path" 2>/dev/null || true)"
  if git cat-file -e '63d152d2d23ce8fdde2a842903a1f52b5c0597c9:'"$source_path" 2>/dev/null; then
    git show '63d152d2d23ce8fdde2a842903a1f52b5c0597c9:'"$source_path" > "$source_path"
    [[ "$(git hash-object "$source_path")" == "$baseline_blob" ]]
  else
    baseline_blob=absent
    rm -- "$source_path"
  fi
  printf '%s %s %s\n' "$source_path" "$baseline_blob" "$(git rev-parse 'HEAD:'"$source_path")" >> "$receipt/source-variants.txt"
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
  if [[ "$variant" == "candidate" || "$variant" == "baseline" ]]; then
    grep -E 'GzGifJobStage.*requestPublicationMs=[0-9]+.*' "$receipt/$run-$variant-logcat.txt" | grep -F 'startUiAcknowledgementMs=' | grep -F 'startProgressLayoutMs=' | grep -F 'startProgressDrawMs=' | grep -F 'startFrameGateMs='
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

grep -Fx '1 candidate 6361c5ad399d5b97753d15019e4ea2adfae3d0a78d3c7cb06ccaac95c4306a4c' "$receipt/stage-digests.txt"
adb install -r "$temp/candidate.apk"
adb shell pm clear "$app_id" | grep -Fx Success
adb logcat -c
cancel='com.greenezone.gzphotoeditor.AndroidGifPreparationProfileTest#cancellationDuringOriginalSizePreparationStopsBeforeThePickerAndKeepsEdits'
timeout 120s adb shell am instrument -w -r -e class "$cancel" "$runner" | tee "$receipt/instrumentation-cancel.txt"
adb logcat -d -s GzGifCancellationProfile:I GzGifJobStage:D > "$receipt/cancel-logcat.txt"
grep -Fx 'OK (1 test)' "$receipt/instrumentation-cancel.txt"
grep -F 'observedStopMs=' "$receipt/cancel-logcat.txt"
