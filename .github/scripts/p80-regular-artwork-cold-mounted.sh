#!/usr/bin/env bash
set -euo pipefail
receipt=p80-regular-artwork-cold-mounted
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '839387cd9a500c95361938956a3a505ca2091403' "$receipt/application-commit.txt"
grep -Fx '4a6d5acc893b3d2142bd57f41a3d044ac8656a0b' "$receipt/application-tree.txt"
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

  adb_ci wait-for-device
  adb_ci shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx 29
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
build_status=0
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularStickerCodecTest' --tests '*RegularStickerCanvasGeometryTest' :app:assembleDebug :app:assembleDebugAndroidTest || build_status=$?
for result in app/build/test-results/testDebugUnitTest/TEST-*.xml; do
  if [[ -f "$result" ]]; then cp "$result" "$receipt/"; fi
done
(( build_status == 0 )) || exit "$build_status"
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
  shift 3
  local log="$receipt/instrumentation-$name.txt"
  timeout 720s adb shell am instrument -w -r -e class "$classes" "$@" "$runner" | tee "$log" || suite_status=1
  local test_word=tests
  if [[ "$count" == 1 ]]; then test_word=test; fi
  grep -Fx "OK ($count $test_word)" "$log" || suite_status=1
  grep -Fx "INSTRUMENTATION_CODE: -1" "$log" || suite_status=1
}
run_group cold-seed 1 'com.greenezone.gzphotoeditor.AndroidRegularArtworkPackageProcessTest#seedAcknowledgedArtworkPackageBeforeAnExternalProcessStop' -e regularArtworkPackageProcess seed
adb shell run-as "$app_id" cat files/regular-artwork-package-process-fixture.json > "$receipt/regular-artwork-package-seed.json"
test -s "$receipt/regular-artwork-package-seed.json"
adb shell am force-stop "$test_id"
adb shell am start -W -f 0x10008000 -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" | tr -d '\r' | tee "$receipt/regular-artwork-package-cold-host.txt"
grep -Fx -e "Activity: $app_id/.MainActivity" -e "Activity: $app_id/com.greenezone.gzphotoeditor.MainActivity" "$receipt/regular-artwork-package-cold-host.txt"
adb shell pidof "$app_id" | tr -d '\r' | tee "$receipt/regular-artwork-package-old-pid.txt"
grep -Ex '[0-9]+' "$receipt/regular-artwork-package-old-pid.txt"
adb shell am force-stop "$app_id"
if adb shell pidof "$app_id"; then echo "Old Regular process survived" >&2; exit 1; fi
printf '%s\n' "External force-stop confirmed app PID absent" > "$receipt/regular-artwork-package-cold-stop.txt"
run_group cold-reopen 1 'com.greenezone.gzphotoeditor.AndroidRegularArtworkPackageProcessTest#aFreshProcessPromotesOnlyTheAcknowledgedArtworkAndExportsTheNativePixels' -e regularArtworkPackageProcess reopen
adb logcat -d -s GzRegularArtworkPackageProcess:I '*:S' | tee "$receipt/regular-artwork-package-cold-witness.txt"
grep -F "seed pid=" "$receipt/regular-artwork-package-cold-witness.txt"
grep -F "reopen pid=" "$receipt/regular-artwork-package-cold-witness.txt"
timeout 180s adb exec-out run-as "$app_id" cat files/regular-artwork-package-process-export.png > "$receipt/regular-artwork-package-native-export.png"
test -s "$receipt/regular-artwork-package-native-export.png"
export_hash=$(sha256sum "$receipt/regular-artwork-package-native-export.png" | cut -d ' ' -f 1)
grep -F "pngSha=$export_hash" "$receipt/regular-artwork-package-cold-witness.txt"
python3 .github/scripts/p80-regular-artwork-cold-mounted-png.py "$receipt/regular-artwork-package-native-export.png" > "$receipt/independent-artwork-png.json"
rm "$receipt/regular-artwork-package-native-export.png"
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
