#!/usr/bin/env bash
set -euo pipefail
receipt=p80-gif-matched-default-b2
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'cae4e310d4537d8c0bfe8cbb29643575913de338' "$receipt/application-commit.txt"
grep -Fx 'eba4f6a9a2ae3c33ae77a8e5f5b1f5118436e989' "$receipt/application-tree.txt"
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

  rooted=false
  for attempt in 1 2 3; do
    adb_ci root || true
    if adb_ci wait-for-device && [[ "$(adb_ci shell id -u | tr -d '\r')" == "0" ]]; then
      rooted=true
      break
    fi
    sleep 1
  done
  [[ "$rooted" == "true" ]] || {
    echo "The CI emulator did not return with root after reconnecting." >&2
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

main_dir="$PWD"
baseline_sha=c819db57bc7fb33d0c46d83019cb5d9e7c428caa
baseline_tree=fcb0fa77548fec194762545cc8fc473a58097fca
historical="$(mktemp -d "$RUNNER_TEMP/gz-gif-b2-reference-XXXXXX")"
git worktree add --detach "$historical" "$baseline_sha"
git -C "$historical" rev-parse HEAD | tee "$receipt/reference-commit.txt"
git -C "$historical" rev-parse 'HEAD^{tree}' | tee "$receipt/reference-tree.txt"
grep -Fx "$baseline_sha" "$receipt/reference-commit.txt"
grep -Fx "$baseline_tree" "$receipt/reference-tree.txt"
asset=app/src/androidTest/assets/gif_portrait_motion_fixture.mp4
profile=app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifPreparationProfileTest.kt
for root in "$main_dir" "$historical"; do
  [[ "$(git -C "$root" hash-object "$asset")" == d60943ab9182ed3458fe86dc99c219a31538ca21 ]]
  sha256sum "$root/$asset" | cut -d' ' -f1
done | tee "$receipt/identical-source-sha256.txt"
[[ "$(sort -u "$receipt/identical-source-sha256.txt" | wc -l)" == 1 ]]
python3 "$main_dir/.github/scripts/p80-gif-matched-default-b2-verify.py" instrument \
  "$historical/$profile" "$main_dir/$profile"
work="$main_dir/$receipt"
build_role() {
  local root="$1" role="$2"
  (cd "$root"; gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest)
  local apk="$root/app/build/outputs/apk/debug/app-debug.apk"
  local test_apk="$root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  sha256sum "$apk" "$test_apk" > "$work/$role-apks.sha256"
}
build_role "$historical" reference
build_role "$main_dir" current
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
package_of() { "$aapt" dump badging "$1" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p"; }
measure() {
  local root="$1" role="$2" apk test_apk app_id test_id runner
  apk="$root/app/build/outputs/apk/debug/app-debug.apk"
  test_apk="$root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  app_id="$(package_of "$apk")"
  test_id="$(package_of "$test_apk")"
  [[ "$test_id" == "$app_id.test" ]]
  runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
  adb install -r "$apk"
  adb install -r "$test_apk"
  adb shell pm clear "$app_id" | grep -Fx Success
  adb shell am force-stop "$app_id"
  adb logcat -c
  local prefix='com.greenezone.gzphotoeditor.AndroidGifPreparationProfileTest'
  timeout 450s adb shell am instrument -w -r -e class "$prefix#b2Cold,$prefix#b2WarmFirst,$prefix#b2WarmSecond" "$runner" \
    | tee "$work/$role-instrumentation.txt"
  adb logcat -d -v brief -s GzGifB2Pair:I GzGifDefaultProfile:I GzGifExportStage:D GzGifEncodeStage:D GzGifJobStage:D \
    > "$work/$role-observations.txt"
  grep -Fx 'OK (3 tests)' "$work/$role-instrumentation.txt"
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$work/$role-instrumentation.txt"
  if [[ "$role" == current ]]; then
    adb logcat -c
    timeout 280s adb shell am instrument -w -r \
      -e class "$prefix#cancellationDuringOriginalSizePreparationStopsBeforeThePickerAndKeepsEdits" "$runner" \
      | tee "$work/current-cancel-instrumentation.txt"
    adb logcat -d -v brief -s GzGifCancellationProfile:I GzGifJobStage:D \
      > "$work/current-cancel-observations.txt"
    grep -Fx 'OK (1 test)' "$work/current-cancel-instrumentation.txt"
    grep -Fx 'INSTRUMENTATION_CODE: -1' "$work/current-cancel-instrumentation.txt"
  fi
}
api="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
if [[ "$api" == "29" ]]; then
  roles=(reference current)
else
  roles=(current reference)
fi
printf '%s\n' "${roles[@]}" > "$work/sequence.txt"
for role in "${roles[@]}"; do
  if [[ "$role" == "reference" ]]; then
    measure "$historical" "$role"
  else
    measure "$main_dir" "$role"
  fi
done
python3 "$main_dir/.github/scripts/p80-gif-matched-default-b2-verify.py" compare "$work" "$api"
