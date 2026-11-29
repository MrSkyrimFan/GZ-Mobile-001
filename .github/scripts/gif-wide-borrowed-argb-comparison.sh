#!/usr/bin/env bash
set -euo pipefail
receipt=gif-wide-borrowed-argb-comparison
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '4578f2123ccf4bac808397b0454431764a3d6308' "$receipt/application-commit.txt"
grep -Fx '2978fa8013972dd005bde2563ba9e8a6c56ef2f9' "$receipt/application-tree.txt"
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
command -v ffmpeg
command -v ffprobe
ffmpeg -version > "$receipt/ffmpeg-version.txt"
source_assets=app/src/androidTest/assets/f03
mkdir -p "$source_assets"
sample="$source_assets/wide-5.mp4"
ffmpeg -v error -y -f lavfi -i 'testsrc2=s=1280x720:r=30' \
  -t 5 -vf setsar=4/3 -c:v libx264 -preset veryfast -threads 2 -crf 30 -g 60 \
  -pix_fmt yuv420p -fflags +bitexact -map_metadata -1 -movflags +faststart "$sample"
sha256sum "$sample" | tee "$receipt/source-sha256.txt"
source_sha="$(cut -d' ' -f1 "$receipt/source-sha256.txt")"
ffprobe -v error -show_entries 'format=duration,size:stream=codec_name,width,height,sample_aspect_ratio,avg_frame_rate,nb_frames' \
  -of json "$sample" > "$receipt/source.json"
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
temp="$RUNNER_TEMP/gz-gif-wide-rows"
mkdir -p "$temp"
cp "$apk" "$temp/candidate.apk"
cp "$test_apk" "$temp/instrumentation.apk"
git diff --quiet
source_file='app/src/main/java/com/greenezone/gzphotoeditor/editor/EditedVideoPreviewReader.kt'
baseline_commit='5629c3f9a981bb39f358441cce1b5ea2595deece'
candidate_blob="$(git rev-parse "HEAD:$source_file")"
baseline_blob="$(git rev-parse "$baseline_commit:$source_file")"
[[ "$candidate_blob" != "$baseline_blob" ]]
git show "$baseline_commit:$source_file" > "$source_file"
[[ "$(git hash-object "$source_file")" == "$baseline_blob" && "$(git diff --name-only)" == "$source_file" ]]
printf 'source %s\nbaseline application %s reader %s\ncandidate reader %s\n' \
  "$source_file" "$baseline_commit" "$baseline_blob" "$candidate_blob" > "$receipt/variants.txt"
gradle --no-daemon --stacktrace :app:assembleDebug
cp "$apk" "$temp/baseline.apk"
git show "HEAD:$source_file" > "$source_file"
git diff --quiet
sha256sum "$temp/"*.apk | tee "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$temp/candidate.apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$temp/instrumentation.apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
adb install -r "$temp/instrumentation.apk"
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
fixture='com.greenezone.gzphotoeditor.AndroidGifLongExportProfileTest#wideFiveSecondsExportsThroughTheRealPickerAndProvider'
profile() {
  local kind="$1" n="$2" name="$2-$1"
  adb install -r "$temp/$kind.apk"
  adb shell pm clear "$app_id" | grep -Fx Success
  adb logcat -c
  set +e
  timeout 180s adb shell am instrument -w -r -e class "$fixture" "$runner" | tee "$receipt/$name-tests.txt"
  local status="${PIPESTATUS[0]}"
  set -e
  adb logcat -d -s GzGifLongExport:I GzGifJobStage:D GzGifExportStage:D GzGifEncodeStage:D GzGifReaderStage:D \
    > "$receipt/$name-timing.txt"
  [[ "$status" == 0 ]]
  grep -Fx 'OK (1 test)' "$receipt/$name-tests.txt"
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/$name-tests.txt"
  grep -F "case=wide-5 " "$receipt/$name-timing.txt" | grep -F "sourceSha256=$source_sha"
  adb exec-out run-as "$app_id" cat 'files/f03-full-output/wide-5.gif' > "$temp/current.gif"
  local digest
  digest="$(sha256sum "$temp/current.gif" | cut -d' ' -f1)"
  grep -F " sha256=$digest " "$receipt/$name-timing.txt"
  printf '%s %s %s\n' "$n" "$kind" "$digest" >> "$receipt/exports.txt"
  ffprobe -v error -count_frames -show_entries 'stream=codec_name,width,height,nb_read_frames:format=duration,size' \
    -of json "$temp/current.gif" > "$receipt/$name-gif.json"
  python3 - "$receipt/$name-gif.json" <<'PY'
import json, sys
with open(sys.argv[1]) as report:
    metadata = json.load(report)
stream = metadata["streams"][0]
assert stream["codec_name"] == "gif"
assert (stream["width"], stream["height"], int(stream["nb_read_frames"])) == (1707, 720, 150)
assert abs(float(metadata["format"]["duration"]) - 5.0) <= 0.02
PY
  if [[ "$kind" == candidate ]]; then
    grep -E 'GzGifReaderStage.*expansionRowBytes=5120 .*borrowedGroupedArgbFrames=[1-9][0-9]*( |$)' "$receipt/$name-timing.txt"
  else
    grep -E 'GzGifReaderStage.*expansionRowBytes=5120 .*borrowedArgbFrames=0( |$)' "$receipt/$name-timing.txt"
  fi
}
profile baseline 1
profile candidate 1
profile candidate 2
profile baseline 2
profile baseline 3
profile candidate 3
[[ "$(wc -l < "$receipt/exports.txt")" == 6 ]]
[[ "$(cut -d' ' -f3 "$receipt/exports.txt" | sort -u | wc -l)" == 1 ]]
