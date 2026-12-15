#!/usr/bin/env bash
set -euo pipefail

fail() {
  printf 'Collage held-Done installer: %s\n' "$*" >&2
  exit 1
}

[[ $# == 4 ]] || fail 'usage: android-shard-runner.sh METHODS_FILE RECEIPTS_DIR APP_APK TEST_APK'
methods=$1
receipts=$2
apk=$3
test_apk=$4
[[ -s "$methods" && -n "$receipts" && -s "$apk" && -s "$test_apk" ]] ||
  fail 'an exact method, receipts directory and both signed APKs are required'
selector='com.greenezone.gzphotoeditor.AndroidCollageChildCheckpointTest#unfinishedTileRestoresItsOwnEditHistoryBeforeAnyParentApply'
cmp -s "$methods" <(printf '%s\n' "$selector") || fail 'the installer only accepts the exact Collage held-Done selector'
mkdir -p -- "$receipts"
cp -- "$methods" "$receipts/methods.csv"

sdk_tools="${ANDROID_HOME:?ANDROID_HOME must identify the installed SDK}/build-tools/36.0.0"
"$sdk_tools/apksigner" verify --verbose --print-certs --min-sdk-version 29 "$apk" > "$receipts/app-signature.txt"
"$sdk_tools/apksigner" verify --verbose --print-certs --min-sdk-version 29 "$test_apk" > "$receipts/test-signature.txt"
grep -Fq 'Verified using v2 scheme (APK Signature Scheme v2): true' "$receipts/app-signature.txt" ||
  fail 'the GZ app v2 signature was not verified'
sha256sum -- "$apk" "$test_apk" | tee "$receipts/apks.sha256"
app_id="$("$sdk_tools/aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$sdk_tools/aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v29 && "$test_id" == "$app_id.test" ]] ||
  fail 'the exact v29 phone-test app and paired instrumentation are required'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
printf '%s\n' "$app_id" "$test_id" "$runner" > "$receipts/packages.txt"

export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
[[ "$ANDROID_SERIAL" == emulator-5554 ]] || fail 'the pinned test emulator is required'
guest_prop() {
  timeout 15s adb shell getprop "$1" | tr -d '\r'
}
[[ "$(guest_prop ro.kernel.qemu)" == 1 ]] || fail 'the pinned target is not the test emulator'
api="$(guest_prop ro.build.version.sdk)"
[[ "$api" == "${GZ_SHARD_API:?Set the expected Android tier}" ]] || fail 'the guest does not match the requested Android tier'
printf '%s\n' "$api" > "$receipts/api-level.txt"

setup_android10_heap() (
  export GZ_CI_HEAP_MIB=256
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
)
case "$api" in
  29)
    setup_android10_heap 2>&1 | tee "$receipts/guest-setup.txt"
    expected_heap=256m
    ;;
  35) expected_heap=192m ;;
  *) fail "unsupported Android API: $api" ;;
esac
[[ "$(guest_prop ro.build.version.sdk)" == "$api" ]] || fail 'the API changed during guest setup'
heap="$(guest_prop dalvik.vm.heapgrowthlimit)"
printf '%s\n' "$heap" | tee "$receipts/heap.txt"
[[ "$heap" == "$expected_heap" ]] || fail "expected API $api heap growth limit $expected_heap, got $heap"

# A fresh guest needs no initial reset. MediaProvider can process the data-cleared
# broadcast after instrumentation starts and orphan media created by early tests.
{
  current_user="$(timeout 15s adb shell cmd activity get-current-user | tr -d '\r')" ||
    fail "Could not determine the emulator user before APK installation."
  [[ "$current_user" == 0 ]] || fail "The held-Done fixture requires the test emulator on user 0."
  printf 'preinstall package query: pm list packages -u --user %s\n' "$current_user"
  package_inventory="$(timeout 15s adb shell pm list packages -u --user "$current_user" | tr -d '\r')" ||
    fail "Could not verify fresh emulator packages before installation."
  grep -Fxq 'package:android' <<< "$package_inventory" ||
    fail "The preinstall package inventory is missing the Android platform package."
  fresh=true
  for package_id in "$app_id" "$test_id"; do
    if grep -Fxq "package:$package_id" <<< "$package_inventory"; then
      printf '%s: present\n' "$package_id"
      fresh=false
    else
      printf '%s: absent\n' "$package_id"
    fi
  done
  [[ "$fresh" == true ]] || fail "Both APK packages must be absent before installing on the shard emulator."
} 2>&1 | tee "$receipts/preinstall-package-absence.txt"

timeout 90s adb install "$apk" 2>&1 | tee "$receipts/app-install.txt"
timeout 90s adb install "$test_apk" 2>&1 | tee "$receipts/test-install.txt"
for installation in "$receipts/app-install.txt" "$receipts/test-install.txt"; do
  grep -Fxq Success "$installation" || fail "The signed APK installation was not acknowledged: $installation."
done
if [[ "$api" == "29" ]]; then
  # Complete the stock verify filter for the exact installed packages before UI timing starts.
  for installed_package in "$test_id" "$app_id"; do
    result="$(timeout 180s adb shell cmd package compile -m verify "$installed_package" | tr -d '\r')"
    printf 'Package verifier %s: %s\n' "$installed_package" "$result" | tee -a "$receipts/pre-instrumentation-dex-verification.txt"
    grep -Fxq Success <<< "$result" || fail "Package DEX verification was not acknowledged: $installed_package"
  done
fi
if [[ "$api" == "35" ]]; then
  # Verify the package and activity services before invoking any test method.
  {
    timeout 30s adb wait-for-device
    test "$(timeout 15s adb get-state)" = device
    test "$(guest_prop sys.boot_completed)" = 1
    timeout 15s adb shell pm path "$app_id" | tr -d '\r' | grep -E '^package:.+\.apk$'
    timeout 15s adb shell pm path "$test_id" | tr -d '\r' | grep -E '^package:.+\.apk$'
    timeout 15s adb shell cmd activity get-current-user | tr -d '\r' | grep -E '^[0-9]+$'
    timeout 15s adb shell pm list instrumentation "$app_id" | tr -d '\r' | grep -F "$runner"
  } 2>&1 | tee "$receipts/launch-readiness.txt"
  # The stock launcher can report boot complete while its ANR dialog owns input focus.
  verify_stock_home() {
    local launcher=com.google.android.apps.nexuslauncher
    local short_home="$launcher/.NexusLauncherActivity"
    local full_home="$launcher/$launcher.NexusLauncherActivity"
    local home_attempt focus previous_home_focus= relaunched=false resolved_home
    resolved_home="$(timeout 7s adb shell -T cmd package resolve-activity --components --user current \
      -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r')" ||
      fail "Could not resolve the API 35 emulator Home activity."
    printf 'Resolved Home: %s\n' "$resolved_home"
    [[ "$resolved_home" == "$short_home" || "$resolved_home" == "$full_home" ]] ||
      fail "Expected the stock NexusLauncher Home activity on the API 35 emulator."

    for home_attempt in {1..6}; do
      focus="$(timeout 4s adb shell -T dumpsys -t 2 window displays | tr -d '\r' | awk '
        /^[[:space:]]*Display: mDisplayId=/ {
          default_display = ($0 ~ /mDisplayId=0([[:space:]]|$)/)
        }
        default_display && /^[[:space:]]*mCurrentFocus=/ {
          sub(/^[[:space:]]*mCurrentFocus=/, "")
          print
        }
      ')" || focus=
      printf 'Home focus sample %s: %s\n' "$home_attempt" "${focus:-unavailable}"
      if [[ "$focus" == *"Application Not Responding: $launcher}" ]]; then
        [[ "$relaunched" == false ]] || fail "The stock launcher ANR still owns input focus after recovery."
        relaunched=true
        previous_home_focus=
        echo "Recovering the stock launcher ANR before instrumentation."
        timeout 4s adb logcat -d -b events -v threadtime -s am_anr | grep -F "$launcher" | tail -n 8 || true
        timeout 5s adb shell -T am force-stop --user current "$launcher"
        timeout 8s adb shell -T am start -W --user current \
          -a android.intent.action.MAIN -c android.intent.category.HOME -n "$resolved_home"
      elif [[ "$focus" == *" $short_home}" || "$focus" == *" $full_home}" ]]; then
        if [[ "$focus" == "$previous_home_focus" ]]; then
          printf 'Stock Home input focus verified. Launcher restarted: %s\n' "$relaunched"
          return
        fi
        previous_home_focus="$focus"
      else
        previous_home_focus=
      fi
      sleep 1
    done
    fail "The API 35 emulator did not reach stable stock Home input focus before instrumentation."
  }
  verify_stock_home 2>&1 | tee "$receipts/home-readiness.txt"
  # Prove the same non-PTY shell and ActivityManager route after launcher startup.
  installed_user="$(sed -nE 's/^preinstall package query: pm list packages -u --user ([0-9]+)$/\1/p' \
    "$receipts/preinstall-package-absence.txt")"
  [[ "$installed_user" =~ ^[0-9]+$ ]] || fail "The preinstall receipt has no unique numeric active user."
  {
    for sample in 1 2 3; do
      shell_witness="$(timeout 10s adb shell -T echo gz-shell-ready | tr -d '\r')"
      shell_user="$(timeout 10s adb shell -T cmd activity get-current-user | tr -d '\r')"
      [[ "$shell_witness" == gz-shell-ready && "$shell_user" == "$installed_user" ]] ||
        fail "The non-PTY shell or ActivityManager state changed before instrumentation."
      printf 'Non-PTY shell and ActivityManager sample %s: user %s\n' "$sample" "$shell_user"
      if [[ "$sample" != 3 ]]; then sleep 2; fi
    done
  } 2>&1 | tee "$receipts/ordinary-shell-readiness.txt"
  legacy_witness="$(timeout 15s adb shell -T -x -n \
    'printf "GZ_SHARD_PROBE\n"; cmd activity get-current-user; printf "GZ_SHARD_PROBE_EXIT=%s\n" "$?"; exit 37' |
    tr -d '\r')"
  printf '%s\n' "$legacy_witness" | tee "$receipts/ordinary-legacy-shell-readiness.txt"
  expected_legacy="$(printf 'GZ_SHARD_PROBE\n%s\nGZ_SHARD_PROBE_EXIT=0' "$installed_user")"
  [[ "$legacy_witness" == "$expected_legacy" ]] || fail "The no-PTY legacy shell did not prove guest ActivityManager readiness."
fi

printf '0\n' > "$receipts/collage-held-done-install.txt"
