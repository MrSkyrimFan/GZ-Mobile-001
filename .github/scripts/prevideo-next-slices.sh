#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "$*" >&2
  exit 1
}
receipt=next-slices-receipts
mkdir -p "$receipt"
printf '%s\n' 'Measure the Regular source-picker DEX extraction and mount both picker routes' > "$receipt/proof-name.txt"
adb shell getprop ro.build.version.sdk | tr -d '\r' | tee "$receipt/api-level.txt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx "$EXACT_APP" "$receipt/application-commit.txt"
grep -Fx "$EXACT_TREE" "$receipt/application-tree.txt"
if [[ -n "${GZ_CI_HEAP_MIB:-}" ]]; then
  bash .github/scripts/android-test-with-receipts.sh --pilot-guest-only 2>&1 | tee "$receipt/guest-setup.txt"
fi

adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi "${GZ_CI_HEAP_MIB:-192}m" "$receipt/heap.txt"

(cd focus-input && sha256sum -c apks.sha256)
cp focus-input/apks.sha256 "$receipt/"
cmp focus-input/application-commit.txt "$receipt/application-commit.txt"
cmp focus-input/application-tree.txt "$receipt/application-tree.txt"
apk=focus-input/app.apk
test_apk=focus-input/test.apk
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]]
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
} 2>&1 | tee "$receipt/preinstall-package-absence.txt"

adb install "$apk" 2>&1 | tee "$receipt/app-install.txt"
adb install "$test_apk" 2>&1 | tee "$receipt/test-install.txt"
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
methods="$(paste -sd, focus-input/methods.txt)"
set +e
timeout 720s adb shell am instrument -w -r -e class "$methods" "$runner" 2>&1 |
  tee "$receipt/instrumentation.txt"
statuses=("${PIPESTATUS[@]}")
set -e
adb logcat -d -v threadtime > "$receipt/logcat.txt"
[[ "${statuses[0]}" == 0 && "${statuses[1]}" == 0 ]]
python3 .github/scripts/android-instrumentation-receipt.py \
  --raw "$receipt/instrumentation.txt" --output "$receipt/TEST-focused-android.xml"
python3 - "$receipt/TEST-focused-android.xml" focus-input/methods.txt <<'PY'
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

case_ids = [
    f"{case.get('classname')}#{case.get('name')}"
    for case in ET.parse(sys.argv[1]).iter('testcase')
]
expected = Path(sys.argv[2]).read_text().splitlines()
if len(expected) != 2 or sorted(case_ids) != sorted(expected):
    raise SystemExit(f"Wrong focused Android method set: {case_ids}")
PY
