#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: android-shard-runner.sh (--classes FILE | --methods FILE) --receipts DIR --with-recovery true|false --apk FILE --test-apk FILE [--durable-guest true|false]" >&2
}

fail() {
  echo "$*" >&2
  exit 1
}

classes_file=
methods_file=
receipts=
with_recovery=
apk=
test_apk=
durable_guest=false
runner_start=$SECONDS
# S01 admits exactly the frozen 15-method CSV, never class discovery or recovery.
[[ $# == 12 && "$1" == --methods && "$2" == pilot-input/precheck-methods.csv &&
   "$3" == --receipts && "$4" == pilot-receipts && "$5" == --with-recovery && "$6" == false &&
   "$7" == --durable-guest && "$8" == "${DURABLE_GUEST:-}" &&
   "$9" == --apk && "${10}" == pilot-input/app.apk &&
   "${11}" == --test-apk && "${12}" == pilot-input/test.apk ]] ||
  fail "Expected the exact ordinary S01 runner arguments."
while [[ $# -gt 0 ]]; do
  [[ $# -ge 2 ]] || { usage; exit 2; }
  case "$1" in
    --classes)
      [[ -z "$classes_file" && -z "$methods_file" && -n "$2" ]] || fail "Expected one nonempty selector option."
      classes_file=$2
      ;;
    --methods)
      [[ -z "$classes_file" && -z "$methods_file" && -n "$2" ]] || fail "Expected one nonempty selector option."
      methods_file=$2
      ;;
    --receipts) receipts=$2 ;;
    --with-recovery) with_recovery=$2 ;;
    --apk) apk=$2 ;;
    --test-apk) test_apk=$2 ;;
    --durable-guest) durable_guest=$2 ;;
    *) usage; exit 2 ;;
  esac
  shift 2
done
if [[ -z "$receipts" || ! -s "$apk" || ! -s "$test_apk" ||
      ( "$with_recovery" != true && "$with_recovery" != false ) ||
      ( "$durable_guest" != true && "$durable_guest" != false ) ]]; then
  usage
  exit 2
fi

selector_pattern='com\.greenezone\.gzphotoeditor(\.[A-Za-z_][A-Za-z0-9_]*)+'
if [[ -n "$classes_file" && -z "$methods_file" ]]; then
  selectors_file="$classes_file"
  selector_kind=classes
elif [[ -n "$methods_file" && -z "$classes_file" && "$with_recovery" == false ]]; then
  selectors_file="$methods_file"
  selector_kind=methods
  selector_pattern+='#([A-Za-z_][A-Za-z0-9_]*)'
else
  usage
  exit 2
fi

[[ -s "$selectors_file" ]] || fail "The instrumentation selector file is empty."
mapfile -t lines < "$selectors_file"
[[ ${#lines[@]} == 1 && -n "${lines[0]}" ]] || fail "Expected exactly one nonempty instrumentation selector CSV line."
selector_csv="${lines[0]}"
[[ "$selector_csv" != ,* && "$selector_csv" != *, && "$selector_csv" != *,,* ]] ||
  fail "Empty instrumentation selector entries are not allowed."
IFS=, read -r -a selectors <<< "$selector_csv"
for selector in "${selectors[@]}"; do
  [[ "$selector" =~ ^${selector_pattern}$ ]] || fail "Invalid instrumentation selector: $selector"
done
# The exact ASCII CSV ends with one LF. Match the complete file
# bytes too, since Bash discards NUL while reading a selector.
protection_csv="com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#distinctReadButOriginalWriterRefusesThenColdRetryUsesOnlyTheNewSibling,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#sameUriNeverOpensAFile,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#readableAliasStopsBeforeWriterOpen,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#sameInodeSameLengthDifferentPixelsAfterStagingFailDigest,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#identicalBytesOnReboundOriginalFailFileKey,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#mismatchedIndependentWriterDoesNotOverwriteEitherSibling,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#deniedRwIsNotAnAliasProofAndNeverFallsBackToTruncation,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#readOnlyDescriptorReturnedForRwStopsBeforeCopying,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#independentAppendSiblingPreservesOrReplacesAllBytesAccordingToApi,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#writeOnlyDescriptorReturnedForRwStopsBeforeCopying,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#streamOnlyOriginalGivesSourceGuidanceAndDoesNotOpenDestination,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#nonRegularWriterGivesDestinationGuidanceAndCloses,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#noSeparateReadProbeStillRequiresVerifiedRwAndRecheck,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#cancellationAfterProofPreservesPreparingAndAllowsColdRetry,com.greenezone.gzphotoeditor.AndroidRegularStandalonePng16ProtectionTest#supersededPreparingClaimCannotTruncateOrRetireTheNewAttempt"
[[ "$selector_kind" == methods && "${#selectors[@]}" == 15 &&
   "$selector_csv" == "${METHOD:-}" && "$with_recovery" == false &&
   -z "${GZ_RUN_PHOTO_RECOVERY:-}" &&
   "$selector_csv" == "$protection_csv" && "${GITHUB_REF:-}" == "refs/heads/codex/gz-s01-png16-protection-check" ]] ||
  fail "Expected the exact S01 protection CSV and branch without recovery."
cmp -s -- "$selectors_file" <(printf '%s\n' "$selector_csv") || fail "S01 CSV differs."
[[ ( "${GZ_SHARD_API:-}" == 29 && "$durable_guest" == false && "${GZ_CI_HEAP_MIB:-}" == 256 ) ||
   ( "${GZ_SHARD_API:-}" == 35 && "$durable_guest" == true && -z "${GZ_CI_HEAP_MIB:-}" ) ]] ||
  fail "Unsupported S01 API, heap request or capture mode."

# The S01 PNG16 check uses the 34-minute host shell, never the general shard deadline.
# Keep 120s for outer cleanup, plus 90s for capture and shutdown. The concurrent
# stdout/tee pair takes at most 20s, then stderr 12s, launcher/tail/terminal 30s.
receipt_34=false
receipt_complete=true
receipt_pending=false
capture_timeout=(timeout)
capture_tee=(tee)
if [[ "$durable_guest" == true ]]; then
  receipt_34=true
  receipt_complete=false
  capture_deadline=$((runner_start + 34 * 60 - 120))
  durable_deadline=$((capture_deadline - 90))
  capture_timeout+=(--kill-after=2s)
  capture_tee=(timeout --kill-after=2s 18s tee)
fi

mkdir -p -- "$receipts"
# Left is always measured on one Bash SECONDS clock with the outer 120s excluded.
phase_log="$receipts/host-phases.tsv"
[[ ! -e "$phase_log" && ! -L "$phase_log" ]] || fail "Occupied phase receipt."
printf 'host_phase\tleft_s\n' > "$phase_log"
phase() {
  local left="$2"
  printf '%s\t%d\n' "$1" "$left" >> "$phase_log" && (( left > 0 && left <= 1920 ))
}
# Reserve remaining bounded serial work. Host seal/hash/badging are
# 2*22 + 12 + 2*12 = 80. Recheck every admission, including both installs.
admit() {
  local required=$3
  if [[ "$GZ_SHARD_API" == 29 ]]; then required=$2; fi
  local left=$((runner_start + 1920 - SECONDS))
  phase "$1" "$left" && (( left >= required )) || fail "Insufficient S01 host budget at $1."
}
admit runner 1871 1691
printf '%s\n' "$selector_csv" > "$receipts/$selector_kind.csv"
script_dir="$(dirname -- "${BASH_SOURCE[0]}")"
sdk_tools="${ANDROID_HOME:?ANDROID_HOME must identify the installed SDK}/build-tools/36.0.0"

timeout --kill-after=2s 20s "$sdk_tools/apksigner" verify --verbose --print-certs "$apk" > "$receipts/app-signature.txt" 2>&1
timeout --kill-after=2s 20s "$sdk_tools/apksigner" verify --verbose --print-certs "$test_apk" > "$receipts/test-signature.txt" 2>&1
timeout --kill-after=2s 10s sha256sum -- "$apk" "$test_apk" | tee "$receipts/apks.sha256"
app_id="$(timeout --kill-after=2s 10s "$sdk_tools/aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$(timeout --kill-after=2s 10s "$sdk_tools/aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v29 && "$test_id" == "$app_id.test" ]] ||
  fail "APK package identities do not match the phone test app and its instrumentation."
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
printf '%s\n' "$app_id" "$test_id" "$runner" > "$receipts/packages.txt"

admit identities 1791 1611
export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
# The canonical Android 10 guest setup is explicitly bound to this runner's emulator.
[[ "$ANDROID_SERIAL" == emulator-5554 ]] || fail "Expected the CI emulator at emulator-5554."
guest_prop() {
  timeout 15s adb shell getprop "$1" | tr -d '\r'
}
[[ "$(guest_prop ro.kernel.qemu)" == 1 ]] || fail "The shard runner requires the CI emulator."
api="$(guest_prop ro.build.version.sdk)"
printf '%s\n' "$api" > "$receipts/api-level.txt"
if [[ "$durable_guest" == true && ( "$api" != 35 || "$with_recovery" != false ) ]]; then
  fail "Durable guest capture requires an ordinary-only API35 shard."
fi
if [[ -n "${GZ_SHARD_API:-}" ]]; then
  [[ "$api" == "$GZ_SHARD_API" ]] || fail "Expected API $GZ_SHARD_API, emulator reported $api."
fi
direct_29=false
if [[ "$api" == 29 && "$durable_guest" == false ]]; then
  direct_29=true
  direct_deadline=$((runner_start + 34 * 60 - 120))
fi
[[ ( "$api" == 29 && "$direct_29" == true && "$receipt_34" == false ) ||
   ( "$api" == 35 && "$direct_29" == false && "$receipt_34" == true ) ]] ||
  fail "No S01 capture budget for this tier."
admit guest_prepare 1761 1581
case "$api" in
  29)
    GZ_CI_HEAP_MIB=256 bash "$script_dir/android-test-with-receipts.sh" --pilot-guest-only \
      2>&1 | tee "$receipts/guest-setup.txt"
    expected_heap=256m
    ;;
  35) expected_heap=192m ;;
  *) fail "Unsupported shard API: $api" ;;
esac
[[ "$(guest_prop ro.build.version.sdk)" == "$api" ]] || fail "Guest API changed during setup."
heap="$(guest_prop dalvik.vm.heapgrowthlimit)"
printf '%s\n' "$heap" | tee "$receipts/heap.txt"
[[ "$heap" == "$expected_heap" ]] || fail "Expected API $api heap growth limit $expected_heap, got $heap."
admit guest_ready 1527 1551

# A fresh guest needs no initial reset. MediaProvider can process the data-cleared
# broadcast after instrumentation starts and orphan media created by early tests.
{
  current_user="$(timeout 15s adb shell cmd activity get-current-user | tr -d '\r')" ||
    fail "Could not determine the emulator user before APK installation."
  [[ "$current_user" =~ ^[0-9]+$ ]] || fail "The emulator did not report a numeric current user."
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

verify_install_result() {
  python3 -I -B -c 'import re, sys
from pathlib import Path
out, err = map(Path, sys.argv[1:])
valid = (out.is_file() and err.is_file() and not out.is_symlink() and not err.is_symlink()
         and out.stat().st_size <= 64 and err.stat().st_size == 0 and err.read_bytes() == b""
         and re.fullmatch(rb"Performing Streamed Install\r?\nSuccess(?:\r?\n)?", out.read_bytes()))
sys.exit(0 if valid else 1)' "$receipts/$1-install.txt" "$receipts/$1-install.stderr.txt" ||
    fail "Missing or contradictory install acknowledgment for $1."
}
admit app_install 1497 1521
timeout --kill-after=2s 60s adb install "$apk" 2> "$receipts/app-install.stderr.txt" | tee "$receipts/app-install.txt"
verify_install_result app
admit test_install 1435 1459
timeout --kill-after=2s 60s adb install "$test_apk" 2> "$receipts/test-install.stderr.txt" | tee "$receipts/test-install.txt"
verify_install_result test
admit installed 1373 1397
if [[ "$api" == "29" ]]; then
  # Complete the stock verify filter for the exact installed packages before UI timing starts.
  for installed_package in "$test_id" "$app_id"; do
    if [[ "$direct_29" == true ]]; then
      role=test
      if [[ "$installed_package" == "$app_id" ]]; then role=app; fi
      if [[ "$role" == test ]]; then admit verify_test 1373 0; else admit verify_app 1191 0; fi
      printf 'verify %s started\n' "$role" >> "$receipts/direct-verification.txt"
      # A single acknowledgment only. Keep both exits even if the command timed out.
      set +e
      timeout --kill-after=2s 180s adb shell cmd package compile -m verify "$installed_package" 2>&1 |
        python3 -B -c 'import sys; sys.exit(0 if sys.stdin.buffer.read(1025) in (b"Success", b"Success\n", b"Success\r\n") else 1)'
      dex_status=("${PIPESTATUS[@]}")
      set -e
      printf 'verify %s command=%s acknowledgment=%s\n' "$role" "${dex_status[0]}" "${dex_status[1]}" >> "$receipts/direct-verification.txt"
      [[ "${dex_status[0]}" == 0 && "${dex_status[1]}" == 0 ]] || fail "API29 verifier failed at $role."
      result=Success
    else
      result="$(timeout 180s adb shell cmd package compile -m verify "$installed_package" | tr -d '\r')"
    fi
    printf 'Package verifier %s: %s\n' "$installed_package" "$result" | tee -a "$receipts/pre-instrumentation-dex-verification.txt"
    grep -Fxq Success <<< "$result" || fail "Package DEX verification was not acknowledged: $installed_package"
  done
  admit dex_checked 1008 0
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
admit ready 1008 1145
if [[ "$direct_29" == true ]]; then
  # End logging before the outer reserve, including kill grace and clock rounding.
  log_seconds=$((direct_deadline - SECONDS - 10))
  if (( log_seconds < 998 )); then
    printf 'not-started reason=logging-budget\n' > "$receipts/direct-timing.txt"
    fail "No capture budget before API29 logging."
  fi
  timeout --kill-after=2s "${log_seconds}s" adb logcat -v threadtime \
    > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
elif [[ "$receipt_34" == true ]]; then
  # Bound the background logger even when normal termination is ignored.
  log_seconds=$((capture_deadline - SECONDS - 15))
  (( log_seconds > 0 )) || fail "Host capture window exhausted before logging."
  timeout --kill-after=2s "${log_seconds}s" adb logcat -v threadtime \
    > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
else
  adb logcat -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
fi
logcat_pid=$!
stop_logcat() {
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    logcat_pid=
  fi
}
guest_selectors=
cleanup_ordinary() {
  stop_logcat
  if [[ -n "$guest_selectors" && "$receipt_pending" == false ]]; then
    "${capture_timeout[@]}" 8s adb shell -T rm -f "$guest_selectors" >/dev/null 2>&1 || true
  fi
}
trap cleanup_ordinary EXIT
admit logging 1008 1145

# The ADB shell request has a transport length limit even when ActivityManager
# can handle all selectors. Keep long lists out of the shell service request.
if (( ${#selector_csv} > 3500 )) || [[ "$durable_guest" == true ]]; then
  candidate_selectors="$(timeout 10s adb shell -T mktemp /data/local/tmp/gz-shard-selectors.XXXXXXXX | tr -d '\r')"
  [[ "$candidate_selectors" =~ ^/data/local/tmp/gz-shard-selectors\.[A-Za-z0-9]{8}$ ]] ||
    fail "Could not create the guest instrumentation selector file."
  guest_selectors="$candidate_selectors"
  timeout 15s adb push "$receipts/$selector_kind.csv" "$guest_selectors" > "$receipts/ordinary.selector-transfer.txt"
  host_digest="$(sha256sum -- "$receipts/$selector_kind.csv" | awk '{print $1}')"
  guest_digest="$(timeout 10s adb shell -T sha256sum "$guest_selectors" | awk '{print $1}')"
  [[ "$guest_digest" == "$host_digest" ]] || fail "The guest instrumentation selector file differs from its receipt."
  printf 'selector SHA-256: %s\n' "$guest_digest" >> "$receipts/ordinary.selector-transfer.txt"
  instrument_command="selectors=\$(cat '$guest_selectors') && test -n \"\$selectors\" && am instrument -w -r -e class \"\$selectors\" '$runner'"
else
  instrument_command="am instrument -w -r -e class '$selector_csv' '$runner'"
fi

capture_durable_ordinary() {
  local remote dispatch_status=0 stderr_status=0 terminal_status=1
  pipeline_status=(1 1)
  : > "$receipts/ordinary.instrumentation.txt"
  : > "$receipts/ordinary.launch.stderr.txt"
  remote="$(timeout 10s adb shell -T -n mktemp -d /data/local/tmp/gz-shard-run.XXXXXXXX | tr -d '\r')" || return 1
  [[ "$remote" =~ ^/data/local/tmp/gz-shard-run\.[A-Za-z0-9]{8}$ ]] || return 1
  timeout 10s adb shell -T -n "command -v setsid && command -v am" \
    > "$receipts/guest-launch-readiness.txt" 2>&1 || return 1

  cat > "$receipts/guest-instrumentation.sh" <<'GUEST'
#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
result=1
{
  printf 'GZ_SHARD_INSTRUMENTATION_START\n'
  if selectors=$(cat "$1") && [ -n "$selectors" ]; then
    /system/bin/am instrument -w -r -e class "$selectors" "$2"
    result=$?
  else
    echo 'Could not read the assigned instrumentation selectors.' >&2
  fi
  printf '\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\n' "$result"
} > "$folder/ordinary.instrumentation.txt" 2> "$folder/ordinary.launch.stderr.txt"
printf '%s\n' "$result" > "$folder/terminal.partial" && mv "$folder/terminal.partial" "$folder/terminal.txt"
GUEST
  timeout 15s adb push "$receipts/guest-instrumentation.sh" "$remote/instrument.sh" \
    > "$receipts/guest-script-push.txt" 2>&1 || return 1

  local observed=0 probe_exit=none attempts=0 left probe_limit delay
  local budget_ok=1 dispatch_saved=1 status_saved=1 launcher_status=0 tail_status=0
  if [[ "$receipt_34" == true ]]; then
    # 10s dispatch plus 2s kill grace, 960s for the suite and 12s for
    # a poll cycle (6s probe, 2s kill grace and 4s sleep).
    left=$((durable_deadline - SECONDS))
    if (( left <= 12 + 960 + 12 )); then
      printf 'dispatch=not-started remaining=%d reason=budget\n' "$left" > "$receipts/guest-capture-timing.txt"
      return 1
    fi
    phase durable_dispatch "$((left + 90))" || return 1
    (( durable_deadline - SECONDS > 984 )) || return 1
    receipt_pending=true
  fi
  # Dispatch once. An ambiguous transport result cannot authorize a second invocation.
  "${capture_timeout[@]}" 10s adb shell -T -n \
    "setsid /system/bin/sh '$remote/instrument.sh' '$guest_selectors' '$runner' </dev/null >'$remote/launcher.txt' 2>&1 &" \
    > "$receipts/guest-dispatch.txt" 2>&1 || dispatch_status=$?
  printf '%s\n' "$dispatch_status" > "$receipts/guest-dispatch.exit-code.txt" || dispatch_saved=0

  if [[ "$receipt_34" == true ]]; then
    local after_dispatch=$((durable_deadline - SECONDS))
    phase durable_sent "$((after_dispatch + 90))" || status_saved=0
    if (( after_dispatch <= 960 + 12 )); then budget_ok=0; fi
    # After any dispatch, including a transport error, collect each stream once.
    # A terminal retrieved after expiry cannot make an expired poll successful.
    while (( SECONDS < durable_deadline )); do
      left=$((durable_deadline - SECONDS))
      if (( left <= 2 )); then break; fi
      probe_limit=$((left - 2))
      if (( probe_limit > 6 )); then probe_limit=6; fi
      attempts=$((attempts + 1))
      probe_exit=0
      timeout --kill-after=2s "${probe_limit}s" adb shell -T -n "test -s '$remote/terminal.txt'" \
        >/dev/null 2>&1 || probe_exit=$?
      if (( probe_exit == 0 )); then
        local terminal_left=$((durable_deadline - SECONDS))
        if (( terminal_left > 0 )); then
          observed=1
          phase durable_terminal "$((terminal_left + 90))" || status_saved=0
        fi
        break
      fi
      delay=$((durable_deadline - SECONDS - 2))
      if (( delay <= 0 )); then break; fi
      if (( delay > 4 )); then delay=4; fi
      sleep "$delay"
    done
  else
    while ((SECONDS < durable_deadline)); do
      if timeout 6s adb shell -T -n "test -s '$remote/terminal.txt'" >/dev/null 2>&1; then
        break
      fi
      sleep 4
    done
  fi

  "${capture_timeout[@]}" 15s adb exec-out cat "$remote/ordinary.instrumentation.txt" \
    2> "$receipts/guest-stdout-retrieval.stderr.txt" | "${capture_tee[@]}" "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
  "${capture_timeout[@]}" 10s adb exec-out cat "$remote/ordinary.launch.stderr.txt" \
    > "$receipts/ordinary.launch.stderr.txt" 2> "$receipts/guest-stderr-retrieval.stderr.txt" || stderr_status=$?
  "${capture_timeout[@]}" 8s adb exec-out cat "$remote/launcher.txt" > "$receipts/guest-launcher.txt" 2>&1 || launcher_status=$?
  "${capture_timeout[@]}" 8s adb logcat -d -b main -b system -b crash -v threadtime -t 1500 \
    > "$receipts/ordinary.logcat-tail.txt" 2> "$receipts/ordinary.logcat-tail.stderr.txt" || tail_status=$?

  if "${capture_timeout[@]}" 8s adb exec-out cat "$remote/terminal.txt" \
      > "$receipts/guest-terminal.txt" 2> "$receipts/guest-terminal-retrieval.stderr.txt" &&
      cmp -s "$receipts/guest-terminal.txt" <(printf '0\n'); then
    terminal_status=0
  fi
  printf 'stdout_adb=%s\nstdout_tee=%s\nstderr_adb=%s\nterminal_zero=%s\n' \
    "${pipeline_status[0]}" "${pipeline_status[1]}" "$stderr_status" "$terminal_status" \
    > "$receipts/guest-capture-status.txt" || status_saved=0
  if [[ "$receipt_34" == true ]]; then
    if (( observed == 1 && terminal_status == 0 )); then receipt_pending=false; fi
    left=$((capture_deadline - SECONDS))
    phase durable_capture "$left" || status_saved=0
    if printf 'dispatch=%s budget_ok=%d polls=%d probe=%s observed_in_time=%d capture_left=%d launcher=%d tail=%d\n' \
         "$dispatch_status" "$budget_ok" "$attempts" "$probe_exit" "$observed" "$left" "$launcher_status" "$tail_status" \
         > "$receipts/guest-capture-timing.txt" &&
       (( dispatch_saved && status_saved && budget_ok && observed &&
          dispatch_status == 0 && terminal_status == 0 && stderr_status == 0 &&
          pipeline_status[0] == 0 && pipeline_status[1] == 0 &&
          SECONDS < capture_deadline )); then
      receipt_complete=true
    fi
  fi
  if [[ "$stderr_status" != 0 || "$terminal_status" != 0 ]]; then pipeline_status[1]=1; fi
}

# AndroidJUnitRunner can exit normally even when a testcase is red. Preserve
# the raw Android protocol and independently retain the adb and capture codes.
set +e
if [[ "$durable_guest" == true ]]; then
  capture_durable_ordinary || true
elif [[ "$api" == "35" ]]; then
  # The SDK legacy protocol keeps one stream. The guest markers preserve
  # actual launch and command status independently of the host ADB exit.
  adb shell -T -x -n \
    "printf 'GZ_SHARD_INSTRUMENTATION_START\\n'; $instrument_command; status=\$?; printf '\\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\\n' \"\$status\"" \
    2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
elif [[ -n "$guest_selectors" ]]; then
  adb shell -T "$instrument_command" \
    2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
elif [[ "$direct_29" == true ]]; then
  # One direct 15-method invocation. Keep 960s plus 25s for transport, 5s more for
  # the parallel tee and 2s kill grace. Leave 16s for clock rounding and logging.
  direct_left=$((direct_deadline - SECONDS))
  if (( direct_left < 1008 || direct_left > 1920 )); then
    printf 'not-started reason=dispatch-budget left=%d\n' "$direct_left" > "$receipts/direct-timing.txt"
    fail "No direct API29 transport budget."
  fi
  phase direct_dispatch "$direct_left" || fail "Missing dispatch stamp."
  (( direct_deadline - SECONDS >= 1008 )) || fail "Late direct dispatch."
  timeout --kill-after=2s 985s adb shell am instrument -w -r -e class "$selector_csv" "$runner" \
    2> "$receipts/ordinary.launch.stderr.txt" |
    timeout --kill-after=2s 990s tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
  direct_after=$((direct_deadline - SECONDS))
  phase direct_terminal "$direct_after" || receipt_complete=false
else
  adb shell am instrument -w -r -e class "$selector_csv" "$runner" \
    2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
fi
set -e
stop_logcat
if [[ "$direct_29" == true ]]; then
  # The API29 guest proof file is a compatibility placeholder, not a second exit.
  direct_done=$((direct_deadline - SECONDS))
  phase direct_logged "$direct_done" || receipt_complete=false
  if (( direct_after <= 0 || direct_done <= 0 || direct_done > direct_after ||
        direct_after > direct_left || direct_left - direct_after > 990 )); then
    receipt_complete=false
  fi
  printf 'direct left=%d after=%d done=%d transport=%s capture=%s timely=%s\n' \
    "$direct_left" "$direct_after" "$direct_done" "${pipeline_status[0]}" "${pipeline_status[1]}" \
    "$receipt_complete" > "$receipts/direct-timing.txt" || receipt_complete=false
fi
if [[ "$receipt_34" == true ]] && (( SECONDS >= capture_deadline )); then
  receipt_complete=false
  printf 'capture-expired\n' >> "$receipts/guest-capture-timing.txt"
fi
adb_status="${pipeline_status[0]}"
capture_status="${pipeline_status[1]}"
printf '%s\n' "$adb_status" > "$receipts/ordinary.exit-code.txt"
printf '%s\n' "$capture_status" > "$receipts/ordinary.capture-exit-code.txt"
ordinary_status=1
guest_status=0
if [[ "$api" == "35" ]]; then
  guest_status=1
  if awk '
    { sub(/\r$/, "") }
    /^GZ_SHARD_INSTRUMENTATION_START$/ { started++ }
    /^GZ_SHARD_INSTRUMENTATION_EXIT=/ { finished++; if ($0 == "GZ_SHARD_INSTRUMENTATION_EXIT=0") success++ }
    END { exit !(started == 1 && finished == 1 && success == 1) }
  ' "$receipts/ordinary.instrumentation.txt"; then
    guest_status=0
  fi
fi
printf '%s\n' "$guest_status" > "$receipts/ordinary.guest-exit-proof.txt"
if [[ "$adb_status" == 0 && "$capture_status" == 0 && "$guest_status" == 0 &&
      "$receipt_complete" == true ]] &&
   awk '
     { sub(/\r$/, "") }
     /^OK \(15 tests\)$/ { passed++ }
     /^INSTRUMENTATION_CODE: -1$/ { finished++ }
     END { exit !(passed == 1 && finished == 1) }
   ' "$receipts/ordinary.instrumentation.txt"; then
  ordinary_status=0
fi
# This isolated ordinary runner does not clear packages or dispatch recovery.
recovery_status=not-requested
printf 'ordinary=%s\nrecovery=%s\n' "$ordinary_status" "$recovery_status" | tee "$receipts/runner-status.txt"
if [[ "$direct_29" == true ]]; then
  finish=$((direct_deadline - SECONDS))
  printf 'finish=%d\n' "$finish" > "$receipts/direct-finish.txt"
  phase finish "$finish"
  (( finish <= direct_done && finish > 2 && direct_deadline - SECONDS > 1 )) || exit 1
else
  phase finish "$((capture_deadline - SECONDS))"
fi
[[ "$ordinary_status" == 0 && "$recovery_status" != 1 ]]
