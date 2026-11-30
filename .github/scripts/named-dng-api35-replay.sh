#!/usr/bin/env bash
set -euo pipefail

receipts=pilot-receipts
mkdir -p "$receipts"
export ANDROID_SERIAL=emulator-5554
adb_ci() { timeout 15s adb -s "$ANDROID_SERIAL" "$@"; }
prop() { adb_ci shell -T getprop "$1" | tr -d '\r'; }
die() { printf '%s\n' "$*" >&2; exit 1; }
trap 'timeout 25s adb -s "$ANDROID_SERIAL" logcat -d -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" || true' EXIT

printf '%s\n' "$DNG_METHOD" > "$receipts/methods.csv"
[[ "$(prop ro.kernel.qemu)" == 1 && "$(prop ro.build.version.sdk)" == 35 ]] ||
  die "Replay requires the Android 15 emulator."
printf '35\n' > "$receipts/api-level.txt"
heap="$(prop dalvik.vm.heapgrowthlimit)"
printf '%s\n' "$heap" > "$receipts/heap.txt"
[[ "$heap" == 192m ]] || die "Expected 192m guest heap, got $heap."
[[ "$(adb_ci get-state)" == device && "$(prop sys.boot_completed)" == 1 ]] ||
  die "The emulator is not booted and reachable."

sdk="$ANDROID_HOME/build-tools/36.0.0"
apk=pilot-input/app.apk
test_apk=pilot-input/test.apk
app_id="$("$sdk/aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$sdk/aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v29 && "$test_id" == "$app_id.test" ]] ||
  die "Unexpected exact signed package IDs."
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
printf '%s\n' "$app_id" "$test_id" "$runner" > "$receipts/packages.txt"

user="$(adb_ci shell -T cmd activity get-current-user | tr -d '\r')"
[[ "$user" == 0 ]] || die "ActivityManager did not confirm the owner user."
inventory="$(adb_ci shell -T pm list packages -u --user "$user" | tr -d '\r')"
grep -Fxq 'package:android' <<< "$inventory"
for id in "$app_id" "$test_id"; do
  if grep -Fxq "package:$id" <<< "$inventory"; then die "The clean guest already contains $id."; fi
  printf '%s: absent for user %s\n' "$id" "$user"
done | tee "$receipts/preinstall-package-absence.txt"

timeout 120s adb -s "$ANDROID_SERIAL" install "$apk" 2>&1 | tee "$receipts/app-install.txt"
timeout 120s adb -s "$ANDROID_SERIAL" install "$test_apk" 2>&1 | tee "$receipts/test-install.txt"
grep -Fxq Success "$receipts/app-install.txt"
grep -Fxq Success "$receipts/test-install.txt"

{
  adb_ci shell -T service check activity | tr -d '\r' | grep -Fx 'Service activity: found'
  adb_ci shell -T cmd activity get-current-user | tr -d '\r' | grep -Fx 0
  adb_ci shell -T pm path "$app_id" | tr -d '\r' | grep -E '^package:.+\.apk$'
  adb_ci shell -T pm path "$test_id" | tr -d '\r' | grep -E '^package:.+\.apk$'
  adb_ci shell -T pm list instrumentation "$app_id" | tr -d '\r' | grep -F "$runner"
} | tee "$receipts/launch-readiness.txt"
for i in 1 2; do
  focus="$(adb_ci shell -T dumpsys window windows | tr -d '\r' | awk '/mCurrentFocus=/ && !found { print; found=1 }')"
  printf 'Home sample %s: %s\n' "$i" "$focus" | tee -a "$receipts/home-readiness.txt"
  [[ "$focus" =~ com\.google\.android\.apps\.nexuslauncher/(com\.google\.android\.apps\.nexuslauncher)?\.?NexusLauncherActivity ]] ||
    die "Stock Home does not own input focus before instrumentation."
  if [[ "$i" == 1 ]]; then sleep 1; fi
done

# Verify the exact transport mode in which the adb client cannot report guest exit
# codes. A deliberate guest exit of 37 must reach stdout while host adb returns 0.
probe='user=$(am get-current-user) || exit 90; printf "GZ_DNG_RAW_TRANSPORT uid=%s\n" "$user"; printf "GZ_DNG_RAW_PROBE_EXIT 37\n"; exit 37'
adb_ci shell -T -x -n "$probe" \
  > "$receipts/raw-transport-preflight.txt" 2> "$receipts/raw-transport-preflight.stderr.txt"
grep -Fxq 'GZ_DNG_RAW_TRANSPORT uid=0' "$receipts/raw-transport-preflight.txt"
grep -Fxq 'GZ_DNG_RAW_PROBE_EXIT 37' "$receipts/raw-transport-preflight.txt"

[[ "$DNG_METHOD" == 'com.greenezone.gzphotoeditor.AndroidRegularDngDefaultCropTest#actualListedStageOneBadPixelRepairsTheNamedDngAndNativePng16' ]] ||
  die "Unexpected replay selector."
remote_code="$(cat <<'REMOTE'
user=$(am get-current-user) || exit 90
printf 'GZ_DNG_GUEST_LAUNCH uid=%s\n' "$user"
am instrument -w -r -e class '__METHOD__' '__RUNNER__'
result=$?
printf 'GZ_DNG_GUEST_EXIT %s\n' "$result"
exit "$result"
REMOTE
)"
remote_code="${remote_code//__METHOD__/$DNG_METHOD}"
remote_code="${remote_code//__RUNNER__/$runner}"

# Issue the test once. An incomplete transport receipt cannot authorize another launch.
set +e
timeout 720s adb -s "$ANDROID_SERIAL" shell -T -x -n "$remote_code" \
  2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
statuses=("${PIPESTATUS[@]}")
set -e
printf '%s\n' "${statuses[0]}" > "$receipts/ordinary.exit-code.txt"
printf '%s\n' "${statuses[1]}" > "$receipts/ordinary.capture-exit-code.txt"
ordinary=1
if [[ "${statuses[0]}" == 0 && "${statuses[1]}" == 0 ]] &&
    [[ "$(grep -c '^GZ_DNG_GUEST_LAUNCH ' "$receipts/ordinary.instrumentation.txt")" == 1 ]] &&
    [[ "$(grep -c '^GZ_DNG_GUEST_EXIT ' "$receipts/ordinary.instrumentation.txt")" == 1 ]] &&
    grep -Fxq 'GZ_DNG_GUEST_LAUNCH uid=0' "$receipts/ordinary.instrumentation.txt" &&
    grep -Fxq 'GZ_DNG_GUEST_EXIT 0' "$receipts/ordinary.instrumentation.txt"; then
  ordinary=0
fi
printf 'ordinary=%s\nrecovery=not-requested\n' "$ordinary" | tee "$receipts/runner-status.txt"
python3 .github/scripts/android-instrumentation-receipt.py \
  --raw "$receipts/ordinary.instrumentation.txt" --output "$receipts/ordinary/TEST-android-shard.xml"
python3 - "$receipts/ordinary/TEST-android-shard.xml" "$DNG_METHOD" <<'PY'
import sys
import xml.etree.ElementTree as ET

suite = ET.parse(sys.argv[1]).getroot()
ids = [f"{item.get('classname')}#{item.get('name')}" for item in suite.iter("testcase")]
if ids != [sys.argv[2]] or any(suite.get(field) != "0" for field in ("errors", "failures", "skipped")):
    raise SystemExit(f"Unexpected Android 15 DNG result: {ids}; {suite.attrib}")
PY
[[ "$ordinary" == 0 ]]
