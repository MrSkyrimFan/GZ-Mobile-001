#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-same-id-upgrade
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'f895952aa09a858a4ec4e8ff360011f060122623' "$receipt/application-commit.txt"
grep -Fx '27c259c44ebd268081a974d7088754e6c27b9742' "$receipt/application-tree.txt"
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
baseline='d5f64951875f8a858a8bdad78be7f020a0988890'
baseline_tree='888b1cad5585709064fe07c872546509286b83bb'
stage_root="$RUNNER_TEMP/gz-native-upgrade-fixtures"
old="$stage_root/old"
mkdir -p "$stage_root"
git fetch --depth=1 --no-tags origin "$baseline"
git worktree add --detach "$old" "$baseline"
[[ "$(git -C "$old" rev-parse 'HEAD^{tree}')" == "$baseline_tree" ]]
printf '%s\n' "$baseline" "$baseline_tree" > "$receipt/old-application.txt"
for f in AndroidU1ProcessRecoveryTest AndroidGifExportStageProcessTest; do
  p="app/src/androidTest/java/com/greenezone/gzphotoeditor/$f.kt"
  [[ "$(git rev-parse "HEAD:$p")" == "$(git -C "$old" rev-parse "HEAD:$p")" ]]
  git rev-parse "HEAD:$p" >> "$receipt/retained-process-fixtures.txt"
done

build_variant() {
  local dir="$1" name="$2"
  (
    cd "$dir"
    if [[ "$name" == candidate ]]; then
      python3 - <<'PY'
from pathlib import Path
f=Path('app/build.gradle.kts')
s=f.read_text()
old='val appVersionCode = 28\n'
assert s.count(old)==1
f.write_text(s.replace(old,'val appVersionCode = 29\n',1))
PY
      [[ "$(git diff --name-only)" == 'app/build.gradle.kts' ]]
      git diff -- 'app/build.gradle.kts' > "$GITHUB_WORKSPACE/$receipt/candidate-version-code-only.diff"
    fi
    gradle --no-daemon --stacktrace -PgzPhoneTestInstall=false :app:assembleDebug :app:assembleDebugAndroidTest
    cp app/build/outputs/apk/debug/app-debug.apk "$stage_root/$name.apk"
    cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$stage_root/$name-test.apk"
    if [[ "$name" == candidate ]]; then git restore -- 'app/build.gradle.kts'; fi
    git diff --quiet
  )
}
build_variant "$old" baseline
build_variant "$GITHUB_WORKSPACE" candidate
tools="$ANDROID_HOME/build-tools/36.0.0"
app='com.greenezone.gzphotoeditor'
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
for variant in baseline candidate; do
  "$tools/aapt" dump badging "$stage_root/$variant.apk" > "$receipt/$variant-package.txt"
  "$tools/aapt" dump badging "$stage_root/$variant-test.apk" > "$receipt/$variant-test-package.txt"
  grep -Fx "sdkVersion:'29'" "$receipt/$variant-package.txt"
  grep -Eq "^package: name='$app\\.test' " "$receipt/$variant-test-package.txt"
  "$tools/apksigner" verify --verbose --print-certs --min-sdk-version 29 "$stage_root/$variant.apk" \
    > "$receipt/$variant-signing.txt"
  grep -Fx 'Verified using v2 scheme (APK Signature Scheme v2): true' "$receipt/$variant-signing.txt"
done
grep -F "package: name='$app' versionCode='28'" "$receipt/baseline-package.txt"
grep -F "package: name='$app' versionCode='29'" "$receipt/candidate-package.txt"
old_cert="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' "$receipt/baseline-signing.txt")"
new_cert="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' "$receipt/candidate-signing.txt")"
[[ "$old_cert" =~ ^[0-9a-f]{64}$ && "$old_cert" == "$new_cert" ]]
sha256sum "$stage_root/"*.apk | tee "$receipt/apks.sha256"

pid_of_app() {
  adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app" '$2 == app { print $1 }'
}
file_inventory() {
  adb shell "run-as $app sh -c 'find files -type f -exec sha256sum {} \; | sort'" | tr -d '\r'
}
measure_upgrade() {
  local lane="$1" test_case="$2" argument="$3" seed="$4" reopen="$5"
  adb install -r "$stage_root/baseline.apk"
  adb install -r "$stage_root/baseline-test.apk"
  adb shell pm clear "$app" | grep -Fx Success
  adb logcat -c
  timeout 300s adb shell am instrument -w -r -e class "$test_case" -e "$argument" "$seed" "$runner" |
    tee "$receipt/$lane-seed.txt"
  grep -Fx 'OK (1 test)' "$receipt/$lane-seed.txt"
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/$lane-seed.txt"
  # Clear the residual InstrumentationActivityInvoker task without touching installed data.
  # Android intent flags are NEW_TASK (0x10000000) and CLEAR_TASK (0x00008000).
  # Instrumentation's empty finishing Activity is a different package. Stop it before explicit Main launch.
  adb shell am force-stop "$app.test"
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10008000 \
    -n "$app/com.greenezone.gzphotoeditor.MainActivity" | tr -d '\r' | tee "$receipt/$lane-old-host.txt"
  grep -Fx -e "Activity: $app/.MainActivity" -e "Activity: $app/com.greenezone.gzphotoeditor.MainActivity" \
    "$receipt/$lane-old-host.txt"
  local live
  live="$(pid_of_app)"
  [[ "$live" =~ ^[1-9][0-9]*$ ]]
  adb shell am force-stop "$app"
  [[ -z "$(pid_of_app)" ]]
  printf 'stopped old host pid=%s, observed absent before upgrade\n' "$live" > "$receipt/$lane-stop.txt"
  file_inventory > "$receipt/$lane-before.txt"
  [[ -s "$receipt/$lane-before.txt" ]]
  adb install -r "$stage_root/candidate.apk" | tee "$receipt/$lane-install.txt"
  grep -Fx 'Success' "$receipt/$lane-install.txt"
  adb shell dumpsys package "$app" | grep -E 'versionCode=29([[:space:]]|$)' > "$receipt/$lane-installed-version.txt"
  file_inventory > "$receipt/$lane-after.txt"
  cmp "$receipt/$lane-before.txt" "$receipt/$lane-after.txt"
  adb install -r "$stage_root/candidate-test.apk"
  timeout 300s adb shell am instrument -w -r -e class "$test_case" -e "$argument" "$reopen" "$runner" |
    tee "$receipt/$lane-reopen.txt"
  grep -Fx 'OK (1 test)' "$receipt/$lane-reopen.txt"
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/$lane-reopen.txt"
  adb logcat -d -s GzU1Process:I GzR12Process:I GzPro01Process:I GzGifStageProcess:I > "$receipt/$lane-process-logcat.txt"
  adb uninstall "$app.test" | grep -Fx Success
  adb uninstall "$app" | grep -Fx Success
}
native='com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest#verifyNativeRecovery'
measure_upgrade pro "$native" u1ProcessPhase pro01-seed pro01-reopen
measure_upgrade gif 'com.greenezone.gzphotoeditor.AndroidGifExportStageProcessTest#verifyRetainedGifRetry' processPhase seed reopen
