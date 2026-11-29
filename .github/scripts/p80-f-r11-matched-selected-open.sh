#!/usr/bin/env bash
set -euo pipefail
receipt=p80-f-r11-matched-selected-open
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'b5c808b1b5dc2412984917329406bcef493fedd1' "$receipt/application-commit.txt"
grep -Fx '9af7fa0c91dd7187c3b0441184d2aebca3d3da7b' "$receipt/application-tree.txt"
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

main="$PWD"
work="$main/$receipt"
ref_commit='03fffd3be673d4cff62020c23f68a2ca7c40b598'
ref_tree='fc57d9809c97d7ffd83897f924d802e626111ff1'
reference="$(mktemp -d "$RUNNER_TEMP/gz-r11-reference-XXXXXX")"
git worktree add --detach "$reference" "$ref_commit"
git -C "$reference" rev-parse HEAD | tee "$work/reference-commit.txt"
git -C "$reference" rev-parse 'HEAD^{tree}' | tee "$work/reference-tree.txt"
grep -Fx "$ref_commit" "$work/reference-commit.txt"
grep -Fx "$ref_tree" "$work/reference-tree.txt"
test_source=app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidRegularProjectListAcceptanceTest.kt
for root in "$main" "$reference"; do
  [[ "$(git -C "$root" hash-object "$test_source")" == 296fc483d22522eca9be2ba6c5e04da7729db7d1 ]]
done
(cd "$reference"; gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest)
gradle --no-daemon --stacktrace :app:testDebugUnitTest \
  --tests '*SelectedRecipeRangesTest' --tests '*CreativeAndCropTest' \
  :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*.xml "$work/"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
package_of() { "$aapt" dump badging "$1" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p"; }
profile() {
  local root="$1" role="$2" apk test_apk app_id test_id runner result
  apk="$root/app/build/outputs/apk/debug/app-debug.apk"
  test_apk="$root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  sha256sum "$apk" "$test_apk" > "$work/$role-apks.sha256"
  app_id="$(package_of "$apk")"
  test_id="$(package_of "$test_apk")"
  [[ "$test_id" == "$app_id.test" ]]
  runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
  adb install -r "$apk"
  adb install -r "$test_apk"
  adb shell pm clear "$app_id" | grep -Fx Success
  adb shell am force-stop "$app_id"
  adb logcat -c
  set +e
  timeout 180s adb shell am instrument -w -r -e gzR11PhaseProbe true \
    -e class 'com.greenezone.gzphotoeditor.AndroidRegularProjectListAcceptanceTest' "$runner" \
    | tee "$work/$role-instrumentation.txt"
  result=$?
  set -e
  echo "$result" > "$work/$role-status.txt"
  adb logcat -d -v brief -s GzR11Acceptance:I > "$work/$role-observations.txt"
}
api="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
if [[ "$api" == "29" ]]; then
  printf 'current\nreference\n' > "$work/sequence.txt"
  profile "$main" current
  profile "$reference" reference
else
  printf 'reference\ncurrent\n' > "$work/sequence.txt"
  profile "$reference" reference
  profile "$main" current
fi
python3 "$main/.github/scripts/p80-f-r11-matched-selected-open-verify.py" "$work" "$api"
grep -Fx '0' "$work/current-status.txt"
grep -Fx 'OK (1 test)' "$work/current-instrumentation.txt"
grep -Fx 'INSTRUMENTATION_CODE: -1' "$work/current-instrumentation.txt"
