#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-b2-matched-portrait
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'c7dbee02e1aab563ff34b1279c758ea7ad3cbb35' "$receipt/application-commit.txt"
grep -Fx 'f1b421ce3ebd7d349c8a627e9a16a1ffd4bf5705' "$receipt/application-tree.txt"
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
baseline='c819db57bc7fb33d0c46d83019cb5d9e7c428caa'
baseline_tree='fcb0fa77548fec194762545cc8fc473a58097fca'
test_path='app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifPreparationProfileTest.kt'
asset='app/src/androidTest/assets/gif_portrait_motion_fixture.mp4'
source_blob='d60943ab9182ed3458fe86dc99c219a31538ca21'
stage_root="$RUNNER_TEMP/gif-b2-paired"
old="$stage_root/historical"
mkdir -p "$stage_root"
git fetch --depth=1 --no-tags origin "$baseline"
git worktree add --detach "$old" "$baseline"
[[ "$(git -C "$old" rev-parse 'HEAD^{tree}')" == "$baseline_tree" ]]
[[ "$(git rev-parse "HEAD:$asset")" == "$source_blob" ]]
[[ "$(git -C "$old" rev-parse "HEAD:$asset")" == "$source_blob" ]]
printf '%s\n' "$baseline" "$baseline_tree" "$source_blob" > "$receipt/paired-baseline.txt"

add_test_evidence() {
  local directory="$1" variant="$2"
  (
  cd "$directory"
  python3 - "$test_path" <<'PY'
import sys
from pathlib import Path
file = Path(sys.argv[1])
source = file.read_text()
anchor = '            val completedMs = (SystemClock.elapsedRealtimeNanos() - began) / 1_000_000\n'
addition = '''            val comparison = InstrumentationRegistry.getArguments().getString("pairedB2Case")
            if (comparison != null) {
                val retained = File(context.filesDir, "gz-b2-paired-output.gif")
                requireNotNull(resolver.openInputStream(destination)).use { input ->
                    retained.outputStream().use { output -> input.copyTo(output) }
                }
                val originalKey = originalHash.joinToString("") { "%02x".format(it.toInt() and 255) }
                val outputKey = hash(destination).joinToString("") { "%02x".format(it.toInt() and 255) }
                Log.i("GzGifB2Receipt", "case=" + comparison + " sourceSha256=" + originalKey +
                    " outputSha256=" + outputKey + " outputBytes=" + retained.length() +
                    " trimStart=" + clip.startMs + " trimEnd=" + clip.endMs +
                    " frames=" + expectedTimes.size + " pipelineTotalMs=" + completedMs)
            }
'''
if source.count(anchor) != 1:
    raise SystemExit("Exact existing profile body is missing")
file.write_text(source.replace(anchor, anchor + addition, 1))
PY
  [[ "$(git diff --name-only)" == "$test_path" ]]
  git diff -- "$test_path" > "$GITHUB_WORKSPACE/$receipt/$variant-test-instrumentation.diff"
  gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
  cp app/build/outputs/apk/debug/app-debug.apk "$stage_root/$variant.apk"
  cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$stage_root/$variant-test.apk"
  git restore -- "$test_path"
  git diff --quiet
  )
}
add_test_evidence "$old" baseline
add_test_evidence "$GITHUB_WORKSPACE" candidate
sha256sum "$stage_root/"*.apk | tee "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
package_name() {
  "$aapt" dump badging "$1" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p"
}
baseline_app="$(package_name "$stage_root/baseline.apk")"
candidate_app="$(package_name "$stage_root/candidate.apk")"
baseline_test="$(package_name "$stage_root/baseline-test.apk")"
candidate_test="$(package_name "$stage_root/candidate-test.apk")"
[[ -n "$baseline_app" && -n "$candidate_app" && "$baseline_test" == "$baseline_app.test" &&
    "$candidate_test" == "$candidate_app.test" && "$baseline_app" != "$candidate_app" ]]
for variant in baseline candidate; do
  adb install -r "$stage_root/$variant.apk"
  adb install -r "$stage_root/$variant-test.apk"
done
fixture='com.greenezone.gzphotoeditor.AndroidGifPreparationProfileTest#originalSizeNeutralPortraitTrimMeasuresPreparationBeforeDestinationPicker'
profile() {
  local variant="$1" phase="$2" pair="$3" name="$1-$2-$3"
  local app test
  if [[ "$variant" == baseline ]]; then app="$baseline_app"; test="$baseline_test"
  else app="$candidate_app"; test="$candidate_test"; fi
  if [[ "$phase" == fresh ]]; then adb shell pm clear "$app" | grep -Fx Success; fi
  adb logcat -c
  timeout 260s adb shell am instrument -w -r -e class "$fixture" -e pairedB2Case "$name" \
    "$test/androidx.test.runner.AndroidJUnitRunner" | tee "$receipt/$name-instrumentation.txt"
  grep -Fx 'OK (1 test)' "$receipt/$name-instrumentation.txt"
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/$name-instrumentation.txt"
  adb logcat -d -s GzGifB2Receipt:I GzGifDefaultProfile:I GzGifJobStage:D GzGifExportStage:D \
    GzGifEncodeStage:D GzGifReaderStage:D > "$receipt/$name-logcat.txt"
  grep -F "case=$name " "$receipt/$name-logcat.txt"
  local output="$stage_root/$name.gif"
  adb exec-out run-as "$app" cat 'files/gz-b2-paired-output.gif' > "$output"
  local sha
  sha="$(sha256sum "$output" | cut -d' ' -f1)"
  grep -F "case=$name " "$receipt/$name-logcat.txt" | grep -F "outputSha256=$sha"
  [[ "$(stat -c %s "$output")" == 995576 ]]
  if [[ "$phase" == fresh && "$pair" == 1 ]]; then cp "$output" "$receipt/$variant-output.gif"; fi
}
profile baseline fresh 1
profile baseline retained 1
profile candidate fresh 1
profile candidate retained 1
profile candidate fresh 2
profile candidate retained 2
profile baseline fresh 2
profile baseline retained 2
profile baseline fresh 3
profile baseline retained 3
profile candidate fresh 3
profile candidate retained 3
python3 - "$receipt" <<'PY'
import json, re, sys
from pathlib import Path
from statistics import median
root = Path(sys.argv[1])
rows = []
for variant in ('baseline', 'candidate'):
    for phase in ('fresh', 'retained'):
        for pair in range(1, 4):
            name = f'{variant}-{phase}-{pair}'
            lines = (root / (name+'-logcat.txt')).read_text().splitlines()
            receipt = next(line for line in lines if f'case={name} ' in line)
            pid = re.search(r'\s+(\d+)\s+\d+\s+I GzGifB2Receipt', receipt)[1]
            own = [line for line in lines if re.search(rf'\s{pid}\s+\d+\s+[ID]\s', line)]
            profile = next(line for line in own if 'preparationToPickerMs=' in line)
            source = next(line for line in own if 'frames=80 canvas=1080x1920 sourceReadMs=' in line)
            def value(pattern, line):
                return re.search(pattern+r'=([^\s]+)', line)[1]
            assert all(int(value(k, receipt)) == expected for k, expected in
                [('outputBytes', 995576), ('frames', 80), ('trimStart', 0), ('trimEnd', 2665)]), receipt
            rows.append(dict(variant=variant, phase=phase, pair=pair,
                source=value('sourceSha256', receipt), digest=value('outputSha256', receipt),
                picker=int(value('preparationToPickerMs', profile)),
                reader=int(value('sourceReadMs', source)),
                total=int(value('pipelineTotalMs', receipt))))
assert len({r['source'] for r in rows}) == len({r['digest'] for r in rows}) == 1, rows
groups = {}
for phase in ('fresh','retained'):
    selected = [r for r in rows if r['phase'] == phase]
    ref = [r for r in selected if r['variant'] == 'baseline']
    now = [r for r in selected if r['variant'] == 'candidate']
    groups[phase] = {
        'historicalPickerMs': median(r['picker'] for r in ref),
        'currentPickerMs': median(r['picker'] for r in now),
        'historicalReaderMs': median(r['reader'] for r in ref),
        'currentReaderMs': median(r['reader'] for r in now),
        'everyCurrentPickerAtMost10Seconds': all(r['picker'] <= 10000 for r in now),
        'currentPickerMedianFallsAtLeastHalf': median(r['picker'] for r in now)*2 <= median(r['picker'] for r in ref),
        'currentReaderMedianFallsAtLeastHalf': median(r['reader'] for r in now)*2 <= median(r['reader'] for r in ref),
    }
report = {'rows':rows, 'paired':groups}
(root/'comparison.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(groups,indent=2))
PY

for variant in baseline candidate; do
  ffprobe -v error -count_frames -show_entries 'stream=codec_name,width,height,nb_read_frames:format=duration,size' \
    -of json "$receipt/$variant-output.gif" > "$receipt/$variant-ffprobe.json"
done
cmp "$receipt/baseline-output.gif" "$receipt/candidate-output.gif"
python3 - "$receipt" <<'PY'
import json,sys
from decimal import Decimal
from pathlib import Path
root = Path(sys.argv[1])
for variant in ('baseline','candidate'):
    with (root/(variant+'-ffprobe.json')).open() as raw:
        saved = json.load(raw)
    stream=saved['streams'][0]
    assert (stream['codec_name'],stream['width'],stream['height'],int(stream['nb_read_frames'])) == ('gif',1080,1920,80)
    assert Decimal(saved['format']['duration']) == Decimal('2.670')
PY
