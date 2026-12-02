#!/usr/bin/env bash
set -euo pipefail

tool="${ANDROID_HOME}/build-tools/36.0.0/aapt"
package_id() { "$tool" dump badging "$1" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p"; }
app_id="$(package_id pilot-input/app.apk)"
test_id="$(package_id pilot-input/test.apk)"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]]
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
timeout 30s adb wait-for-device
timeout 120s adb install -r -t pilot-input/app.apk
timeout 120s adb install -r -t pilot-input/test.apk
timeout 15s adb shell pm list instrumentation "$app_id" | grep -F "$runner"
method="com.greenezone.gzphotoeditor.AndroidGifVideoProjectRecoveryTest#verifiedRelinkRecoversTimelineFromARevokedLocatorAndKeepsNamedSource"
proof="pilot-receipts/gif-relink-process"
mkdir -p "$proof/seed" "$proof/resume"
adb logcat -c
for phase in seed resume; do
  if [[ "$phase" == resume ]]; then
    timeout 10s adb shell am force-stop "$app_id"
    timeout 10s adb shell ps -A -o PID,NAME > "$proof/processes-after-stop.txt"
    awk 'NR == 1 && $1 == "PID" && $2 == "NAME" {valid=1} END {exit !valid}' "$proof/processes-after-stop.txt"
    if awk -v app="$app_id" '$2 == app {found=1} END {exit !found}' "$proof/processes-after-stop.txt"; then
      echo "The stopped GIF app still has a live process." >&2
      exit 1
    fi
  fi
  timeout 150s adb shell am instrument -w -r -e class "$method" -e gzGifRelinkPhase "$phase" "$runner" | tee "$proof/$phase/instrumentation.txt"
  python3 .github/scripts/android-instrumentation-receipt.py --raw "$proof/$phase/instrumentation.txt" --output "$proof/$phase/TEST-gif-relink.xml"
done
adb logcat -d -v raw -s GzGifRelinkProcess:I > "$proof/process-logcat.txt"
python3 - <<'PY'
import re
import runpy
from pathlib import Path

proof = Path("pilot-receipts/gif-relink-process")
expected = "com.greenezone.gzphotoeditor.AndroidGifVideoProjectRecoveryTest#verifiedRelinkRecoversTimelineFromARevokedLocatorAndKeepsNamedSource"
inventory = runpy.run_path(".github/scripts/android-shard-inventory.py")
for name in ("seed", "resume"):
    if set(inventory["read_reports"](proof / name, require_passed=True)) != {expected}:
        raise SystemExit(f"Missing exact passing GIF relink phase: {name}")
text = (proof / "process-logcat.txt").read_text()
seed = re.findall(r"^phase=seed pid=([1-9]\d*) version=([a-f0-9]{64}) sha=([a-f0-9]{64})$", text, re.M)
resume = re.findall(r"^phase=resume pid=([1-9]\d*) seedPid=([1-9]\d*) version=([a-f0-9]{64}) sha=([a-f0-9]{64}) timelineUndoRedo=true changedReplacementRejected=true$", text, re.M)
if len(seed) != 1 or len(resume) != 1 or resume[0][1:] != seed[0] or resume[0][0] == seed[0][0]:
    raise SystemExit("Missing unique distinct-PID proof or the saved draft/source identity changed.")
print(f"GIF verified source recovery in separate processes {seed[0][0]} -> {resume[0][0]}")
PY
