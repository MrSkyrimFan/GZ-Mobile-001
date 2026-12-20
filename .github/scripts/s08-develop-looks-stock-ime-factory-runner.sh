#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: s08-develop-looks-stock-ime-factory-runner.sh --methods FILE --receipts DIR --with-recovery false --apk FILE --test-apk FILE --durable-guest true|false" >&2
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
# Reserve time for receipts before the outer 48-minute full-shard driver expires.
durable_deadline=$((SECONDS + 46 * 60 + 30))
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
duplicates="$(printf '%s\n' "${selectors[@]}" | LC_ALL=C sort | uniq -d)"
[[ -z "$duplicates" ]] || fail "Duplicate instrumentation selectors: $duplicates"
[[ "$selector_kind" == methods && "$selector_csv" == 'com.greenezone.gzphotoeditor.AndroidRegularWhiteBalanceRouteTest#savedNeutralDevelopLookResetsOnlyChosenWhiteBalanceAndDetail' &&
   "$with_recovery" == false && "${GZ_RUN_PHOTO_RECOVERY:-}" != true ]] ||
  fail "Expected the one ordinary Develop Looks IME method."

mkdir -p -- "$receipts"
printf '%s\n' "$selector_csv" > "$receipts/$selector_kind.csv"
script_dir="$(dirname -- "${BASH_SOURCE[0]}")"
sdk_tools="${ANDROID_HOME:?ANDROID_HOME must identify the installed SDK}/build-tools/36.0.0"

"$sdk_tools/apksigner" verify --verbose --print-certs "$apk" > "$receipts/app-signature.txt" 2>&1
"$sdk_tools/apksigner" verify --verbose --print-certs "$test_apk" > "$receipts/test-signature.txt" 2>&1
sha256sum -- "$apk" "$test_apk" | tee "$receipts/apks.sha256"
app_id="$("$sdk_tools/aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$sdk_tools/aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]] ||
  fail "APK package identities do not match the phone test app and its instrumentation."
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
printf '%s\n' "$app_id" "$test_id" "$runner" > "$receipts/packages.txt"

export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
# The canonical Android 10 guest setup is explicitly bound to this runner's emulator.
[[ "$ANDROID_SERIAL" == emulator-5554 ]] || fail "Expected the CI emulator at emulator-5554."
guest_prop() {
  timeout 15s adb shell getprop "$1" | tr -d '\r'
}
[[ "$(guest_prop ro.kernel.qemu)" == 1 ]] || fail "The shard runner requires the CI emulator."
api="$(guest_prop ro.build.version.sdk)"
printf '%s\n' "$api" > "$receipts/api-level.txt"
[[ ( "$api" == 29 && "$durable_guest" == false ) || ( "$api" == 35 && "$durable_guest" == true ) ]] ||
  fail "Develop Looks IME requires direct API29 or durable API35."
if [[ "$durable_guest" == true && ( "$api" != 35 || "$with_recovery" != false ) ]]; then
  fail "Durable guest capture requires an ordinary-only API35 shard."
fi
if [[ -n "${GZ_SHARD_API:-}" ]]; then
  [[ "$api" == "$GZ_SHARD_API" ]] || fail "Expected API $GZ_SHARD_API, emulator reported $api."
fi

# The check-only wrapper disables emulator-action animation overrides until this observation.
[[ "$(guest_prop sys.boot_completed)" == 1 ]] || fail "Factory observation requires completed guest boot."
initial_user="$(timeout 15s adb -s "$ANDROID_SERIAL" shell -T cmd activity get-current-user | tr -d '\r')" ||
  fail "Could not determine the factory guest user."
[[ "$initial_user" == 0 ]] || fail "Factory observation requires user 0."

ime_avd_config="${ANDROID_AVD_HOME:-$HOME/.android/avd}/test.avd/config.ini"
ime_prelaunch="$receipts/stock-ime-prelaunch.json"
ime_factory="$receipts/stock-ime-factory.json"
ime_factory_stdout="$receipts/stock-ime-factory-preflight.stdout.txt"
ime_setup_dir="$receipts/stock-ime-setup"
ime_setup_stdout="$receipts/stock-ime-preflight.stdout.txt"
[[ -s "$ime_prelaunch" && ! -L "$ime_prelaunch" ]] || fail "A verified prelaunch IME record is required."
ime_setup_tool="${RUNNER_TEMP:?RUNNER_TEMP must identify the verified IME staging directory}/gz-s08-develop-looks-stock-ime-factory-guest-setup.py"
[[ -f "$ime_setup_tool" && ! -L "$ime_setup_tool" ]] &&
  [[ "$(sha256sum -- "$ime_setup_tool" | awk '{print $1}')" == '38462f57dca1bb6dc40325ed1440aa678f6ce607fd2c89dc3ee429ed4901436e' ]] ||
  fail "The verified staged stock IME setup tool is missing or changed."
run_ime_phase() {
  local logs=$1 phase_dir=$2 status=0
  shift 2
  timeout --kill-after=5s 50s python3 "$ime_setup_tool" \
    --api "$api" --serial "$ANDROID_SERIAL" --sdk-root "$ANDROID_HOME" --avd-config "$ime_avd_config" \
    --prelaunch "$ime_prelaunch" --receipts "$phase_dir" "$@" \
    > "$logs.stdout.txt" 2> "$logs.stderr.txt" || status=$?
  printf '%s\n' "$status" > "$logs.exit-code.txt" || {
    (( status == 0 )) || return "$status"
    fail "Could not retain IME phase exit status."
  }
  return "$status"
}

run_ime_phase "$receipts/stock-ime-factory-preflight" "$receipts/stock-ime-factory" \
  --capture-factory --factory-receipt "$ime_factory"
ime_factory_sha="$(cat -- "$ime_factory_stdout")"
[[ "$ime_factory_sha" =~ ^[a-f0-9]{64}$ ]] &&
  cmp -s "$ime_factory_stdout" <(printf '%s\n' "$ime_factory_sha") &&
  [[ -s "$ime_factory" && ! -L "$ime_factory" ]] &&
  [[ "$(sha256sum -- "$ime_factory" | awk '{print $1}')" == "$ime_factory_sha" ]] ||
  fail "Factory stdout and retained exact receipt differ."
{
  for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
    printf 'Applying stock animation setting after factory observation: %s=0.0\n' "$setting"
    timeout 10s adb -s "$ANDROID_SERIAL" shell -T settings put global "$setting" 0.0
  done
} > "$receipts/stock-ime-post-factory-animation.txt" 2>&1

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

adb install "$apk" 2>&1 | tee "$receipts/app-install.txt"
adb install "$test_apk" 2>&1 | tee "$receipts/test-install.txt"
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

# Final IME admission joins the factory bytes after installs and final stock readiness.
run_ime_phase "$receipts/stock-ime-preflight" "$ime_setup_dir" \
  --factory-receipt "$ime_factory" --factory-sha256 "$ime_factory_sha"

ime_component="$(python3 - "$ime_setup_stdout" "$ime_setup_dir/stock-ime-setup.json" "$api" "$ANDROID_SERIAL" \
  "$ime_factory" "$ime_setup_dir/factory-before-install.json" "$ime_factory_sha" "$ime_prelaunch" \
  2> "$receipts/stock-ime-binding.stderr.txt" <<'IME'
import hashlib
import json
from pathlib import Path
import re
import sys


def unique_fields(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError("Duplicate setup receipt field")
        obj[key] = value
    return obj


def require(ok, message):
    if not ok:
        raise ValueError(message)


try:
    raw = Path(sys.argv[1]).read_bytes()
    valid = re.fullmatch(rb"([A-Za-z_][A-Za-z_0-9]*(?:\.[A-Za-z_][A-Za-z_0-9]*)+)/"
                         rb"(\.?[A-Za-z_][A-Za-z_0-9]*(?:\.[A-Za-z_][A-Za-z_0-9]*)*)\n", raw)
    require(valid is not None and len(raw) <= 512, "Expected one safe flattened IME component and final LF")
    component = raw[:-1].decode("ascii")
    package = valid[1].decode("ascii")
    service = valid[2].decode("ascii")
    if service.startswith("."):
        service = package + service
    proof_bytes = Path(sys.argv[2]).read_bytes()
    proof = json.loads(proof_bytes, object_pairs_hook=unique_fields)
    api = int(sys.argv[3])
    serial = sys.argv[4]
    factory_bytes = Path(sys.argv[5]).read_bytes()
    factory_hash = sys.argv[7]
    prelaunch_hash = hashlib.sha256(Path(sys.argv[8]).read_bytes()).hexdigest()
    factory = json.loads(factory_bytes, object_pairs_hook=unique_fields)
    require(hashlib.sha256(factory_bytes).hexdigest() == factory_hash == proof["factoryReceiptSha256"]
            and Path(sys.argv[6]).read_bytes() == factory_bytes,
            "Canonical setup did not bind the exact early factory bytes and digest")
    require(proof_bytes == (json.dumps(proof, sort_keys=True, indent=2) + "\n").encode("utf-8"),
            "Pre-dispatch setup receipt does not have the canonical byte representation")
    require(proof["version"] == factory["version"] == 3 and proof["phase"] == "pre-dispatch"
            and factory["phase"] == "factory-before-install"
            and proof["api"] == factory["api"] == api and proof["serial"] == serial == "emulator-5554"
            and type(proof["user"]) is int and type(factory["user"]) is int
            and proof["user"] == factory["user"] == 0
            and type(proof["display"]) is int and proof["display"] == 0
            and proof["sizePx"] == [640, 1120] and proof["densityDpi"] == 320 and proof["fontScale"] == 2.0,
            "Stock IME receipt belongs to a different phase, guest, user or display")
    stable_image = {key: value for key, value in proof["image"].items() if key != "avdConfigSha256"}
    require(stable_image == factory["image"]
            and stable_image["package"] == f"system-images;android-{api};google_apis;x86_64"
            and proof["hostBoot"] == factory["hostBoot"]
            and proof["hostBoot"]["prelaunchSha256"] == prelaunch_hash
            and proof["kernelBootId"] == factory["kernelBootId"]
            and proof["factoryFrameworkPid"] == factory["frameworkPid"]
            and proof["factoryTransport"] == factory["transport"],
            "Host, kernel, factory framework or stock image custody differs")
    require((api == 29 and proof["frameworkPid"] != factory["frameworkPid"])
            or (api == 35 and proof["frameworkPid"] == factory["frameworkPid"]
                and proof["transport"] == factory["transport"]),
            "The observed framework transition contradicts this stock tier")
    require(proof["ime"] == factory["ime"], "Stock IME differs across factory and pre-dispatch observations")
    require(proof["instrumentationArgument"] == {"key": "developLooksStockIme", "value": component}
            and (proof["ime"]["component"], proof["ime"]["package"], proof["ime"]["service"])
            == (component, package, service), "Stock IME stdout and receipt disagree")
except (OSError, ValueError, KeyError, TypeError) as exc:
    raise SystemExit(str(exc)) from None

print(component)
IME
)" || fail "Could not bind the proven stock IME. See stock-ime-binding.stderr.txt."
printf 'key=developLooksStockIme\nvalue=%s\n' "$ime_component" > "$receipts/stock-ime-instrumentation-argument.txt"

adb logcat -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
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
  if [[ -n "$guest_selectors" ]]; then
    timeout 8s adb shell -T rm -f "$guest_selectors" >/dev/null 2>&1 || true
  fi
}
trap cleanup_ordinary EXIT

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
if [ "$#" -ne 3 ]; then
  echo 'Expected selector file, runner and one stock IME component.' >&2
  exit 2
fi
ime_component=$3
case "$ime_component" in
  ''|*[!A-Za-z0-9_./]*) echo 'Invalid stock IME component.' >&2; exit 2 ;;
esac
if [ "${#ime_component}" -gt 511 ] ||
   ! printf '%s\n' "$ime_component" | LC_ALL=C grep -Eq '^[A-Za-z_][A-Za-z_0-9]*(\.[A-Za-z_][A-Za-z_0-9]*)+(/\.?[A-Za-z_][A-Za-z_0-9]*(\.[A-Za-z_][A-Za-z_0-9]*)*)$'; then
  echo 'Invalid flattened stock IME component.' >&2
  exit 2
fi
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
result=1
{
  printf 'GZ_SHARD_INSTRUMENTATION_START\n'
  if selectors=$(cat "$1") && [ -n "$selectors" ]; then
    /system/bin/am instrument -w -r -e class "$selectors" -e developLooksStockIme "$ime_component" "$2"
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

  # Dispatch once. An ambiguous transport result cannot authorize a second invocation.
  timeout 10s adb shell -T -n \
    "setsid /system/bin/sh '$remote/instrument.sh' '$guest_selectors' '$runner' '$ime_component' </dev/null >'$remote/launcher.txt' 2>&1 &" \
    > "$receipts/guest-dispatch.txt" 2>&1 || dispatch_status=$?
  printf '%s\n' "$dispatch_status" > "$receipts/guest-dispatch.exit-code.txt"

  while ((SECONDS < durable_deadline)); do
    if timeout 6s adb shell -T -n "test -s '$remote/terminal.txt'" >/dev/null 2>&1; then
      break
    fi
    sleep 4
  done

  timeout 15s adb exec-out cat "$remote/ordinary.instrumentation.txt" \
    2> "$receipts/guest-stdout-retrieval.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
  timeout 10s adb exec-out cat "$remote/ordinary.launch.stderr.txt" \
    > "$receipts/ordinary.launch.stderr.txt" 2> "$receipts/guest-stderr-retrieval.stderr.txt" || stderr_status=$?
  timeout 8s adb exec-out cat "$remote/launcher.txt" > "$receipts/guest-launcher.txt" 2>&1 || true
  timeout 8s adb logcat -d -b main -b system -b crash -v threadtime -t 1500 \
    > "$receipts/ordinary.logcat-tail.txt" 2> "$receipts/ordinary.logcat-tail.stderr.txt" || true

  if timeout 8s adb exec-out cat "$remote/terminal.txt" \
      > "$receipts/guest-terminal.txt" 2> "$receipts/guest-terminal-retrieval.stderr.txt" &&
      cmp -s "$receipts/guest-terminal.txt" <(printf '0\n'); then
    terminal_status=0
  fi
  printf 'stdout_adb=%s\nstdout_tee=%s\nstderr_adb=%s\nterminal_zero=%s\n' \
    "${pipeline_status[0]}" "${pipeline_status[1]}" "$stderr_status" "$terminal_status" \
    > "$receipts/guest-capture-status.txt"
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
else
  adb shell am instrument -w -r -e class "$selector_csv" -e developLooksStockIme "$ime_component" "$runner" \
    2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
fi
set -e
stop_logcat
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
if [[ "$adb_status" == 0 && "$capture_status" == 0 && "$guest_status" == 0 ]] &&
   awk '
     { sub(/\r$/, "") }
     /^OK \([1-9][0-9]* tests?\)$/ { passed = 1 }
     /^INSTRUMENTATION_CODE: -1$/ { finished = 1 }
     END { exit !(passed && finished) }
   ' "$receipts/ordinary.instrumentation.txt"; then
  ordinary_status=0
fi

# A red ordinary run must not discard independent recovery. Keep the installed
# APKs and clear ordinary test state before the U1 seed.
recovery_status=not-requested
if [[ "$with_recovery" == true ]]; then
  if ! adb shell pm clear "$app_id" 2>&1 | tr -d '\r' | tee "$receipts/recovery.pre-u1-clear.txt" ||
      ! grep -Fxq Success "$receipts/recovery.pre-u1-clear.txt"; then
    echo "U1 recovery did not start: could not clear the app after ordinary instrumentation." |
      tee -a "$receipts/recovery.pre-u1-clear.txt" >&2
    recovery_status=1
  elif bash "$script_dir/android-process-recovery.sh" "$app_id" "$test_id" "$receipts/recovery" \
      2>&1 | tee "$receipts/recovery.console.txt"; then
    recovery_status=0
  else
    recovery_status=1
  fi
fi

run_photo_recovery() {
  local case='com.greenezone.gzphotoeditor.AndroidGifProjectRecoveryTest#editablePhotoSequenceResumesRealNamedTimelineWithoutRestoringChangedSource'
  local dir="$receipts/gif-photo-recovery"
  local seed host resume resume_seed
  mkdir -p "$dir" || return 1
  adb shell pm clear "$app_id" | tr -d '\r' | tee "$dir/pre-seed-clear.txt" || return 1
  grep -Fxq Success "$dir/pre-seed-clear.txt" || return 1

  timeout 720s adb shell am instrument -w -r -e class "$case" -e gzGifRootPhase seed "$runner" |
    tr -d '\r' | tee "$dir/seed.instrumentation.txt" || return 1
  grep -Fxq 'OK (1 test)' "$dir/seed.instrumentation.txt" || return 1
  grep -Fxq 'INSTRUMENTATION_CODE: -1' "$dir/seed.instrumentation.txt" || return 1

  adb shell am force-stop "$test_id" || return 1
  adb shell am start -W -f 0x10008000 -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" |
    tr -d '\r' | tee "$dir/host.before-stop.txt" || return 1
  grep -Fxq -e "Activity: $app_id/.MainActivity" \
    -e "Activity: $app_id/com.greenezone.gzphotoeditor.MainActivity" "$dir/host.before-stop.txt" || return 1
  host=$(adb shell pidof "$app_id" | tr -d '\r') || return 1
  [[ "$host" =~ ^[0-9]+$ ]] || return 1
  adb shell am force-stop "$app_id" || return 1
  adb shell "if pidof '$app_id' >/dev/null; then exit 1; fi; echo app-pid-absent" |
    tr -d '\r' | tee "$dir/host.force-stop.txt" || return 1
  grep -Fxq app-pid-absent "$dir/host.force-stop.txt" || return 1

  timeout 720s adb shell am instrument -w -r -e class "$case" -e gzGifRootPhase resume "$runner" |
    tr -d '\r' | tee "$dir/resume.instrumentation.txt" || return 1
  grep -Fxq 'OK (1 test)' "$dir/resume.instrumentation.txt" || return 1
  grep -Fxq 'INSTRUMENTATION_CODE: -1' "$dir/resume.instrumentation.txt" || return 1

  adb logcat -d -s GzGifRootProcess:I '*:S' > "$dir/acknowledgements.txt" || return 1
  seed=$(sed -nE 's/.* seed pid=([0-9]+) version=.*/\1/p' "$dir/acknowledgements.txt" | tail -n 1)
  resume=$(sed -nE 's/.* resume pid=([0-9]+) oldPid=[0-9]+.*/\1/p' "$dir/acknowledgements.txt" | tail -n 1)
  resume_seed=$(sed -nE 's/.* resume pid=[0-9]+ oldPid=([0-9]+).*/\1/p' "$dir/acknowledgements.txt" | tail -n 1)
  [[ "$seed" =~ ^[0-9]+$ && "$resume" =~ ^[0-9]+$ && "$seed" == "$resume_seed" &&
    "$seed" != "$host" && "$seed" != "$resume" && "$host" != "$resume" ]] || return 1
  printf 'seed=%s stoppedHost=%s reopen=%s\n' "$seed" "$host" "$resume" > "$dir/pid-chain.txt"
}

photo_recovery_status=not-requested
if [[ "${GZ_RUN_PHOTO_RECOVERY:-}" == "true" ]]; then
  photo_recovery_status=0
  run_photo_recovery || photo_recovery_status=1
  printf '%s\n' "$photo_recovery_status" > "$receipts/gif-photo-recovery.exit-code.txt"
fi

printf 'ordinary=%s\nrecovery=%s\n' "$ordinary_status" "$recovery_status" | tee "$receipts/runner-status.txt"
[[ "$ordinary_status" == 0 && "$recovery_status" != 1 && "$photo_recovery_status" != 1 ]]
