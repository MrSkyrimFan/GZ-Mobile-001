#!/usr/bin/env bash
set -euo pipefail

out=gif-relink-receipts
tools="$ANDROID_HOME/build-tools/36.0.0"
package_name() {
  "$tools/aapt" dump badging "$1" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p"
}
app="$(package_name pilot-input/app.apk)"
test="$(package_name pilot-input/test.apk)"
[[ "$app" == com.greenezone.gzphotoeditor.phonetest.v* && "$test" == "$app.test" ]]
"$tools/apksigner" verify --min-sdk-version 29 --verbose --print-certs pilot-input/app.apk > "$out/app-signature.txt"
"$tools/apksigner" verify --verbose --print-certs pilot-input/test.apk > "$out/test-signature.txt"
adb shell getprop ro.build.version.sdk | tr -d '\r' > "$out/api-level.txt"
adb install -t pilot-input/app.apk
adb install -t pilot-input/test.apk
test_class='com.greenezone.gzphotoeditor.AndroidGifVideoProjectRecoveryTest#verifiedRelinkRecoversTimelineFromARevokedLocatorAndKeepsNamedSource'
host_pids() {
  adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app" '$2 == app { print $1 }'
}
adb logcat -c
for phase in seed resume; do
  adb shell am instrument -w -r -e class "$test_class" -e gzGifRelinkPhase "$phase" \
    "$test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/$phase.txt"
  grep -F 'OK (1 test)' "$out/$phase.txt"
  python3 .github/scripts/android-instrumentation-receipt.py --raw "$out/$phase.txt" \
    --output "$out/$phase.xml"
  if [[ "$phase" == seed ]]; then
    before="$(host_pids)"
    adb shell am force-stop "$app"
    after="$(host_pids)"
    printf 'external force-stop package=%s before=%s after=%s\n' "$app" \
      "${before:-absent}" "${after:-absent}" > "$out/force-stop.txt"
    [[ -z "$after" ]]
  fi
done
adb logcat -d -v raw -s GzGifRelinkProcess:I '*:S' | tr -d '\r' > "$out/process.txt"
python3 - "$out/process.txt" <<'PY'
from pathlib import Path
import re
import sys

log = Path(sys.argv[1]).read_text()
seed = re.findall(r"^phase=seed pid=(\d+) version=([a-f0-9]{64}) sha=([a-f0-9]{64})$", log, re.M)
resume = re.findall(
    r"^phase=resume pid=(\d+) seedPid=(\d+) version=([a-f0-9]{64}) sha=([a-f0-9]{64}) "
    r"timelineUndoRedo=true changedReplacementRejected=true$", log, re.M
)
if len(seed) != 1 or len(resume) != 1:
    raise SystemExit("Expected a single complete seed and resume receipt")
if seed[0] != resume[0][1:] or seed[0][0] == resume[0][0]:
    raise SystemExit("GIF recovery identity or process boundary did not match")
PY
