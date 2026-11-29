#!/usr/bin/env bash
set -euo pipefail
receipt=gif-wide-300-exact-expanded-row-export
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'a4bae071d2fdf06985efc9098f44dbb1a0b18129' "$receipt/application-commit.txt"
grep -Fx '7ef04b272c109960d410f662f80290303e2852a9' "$receipt/application-tree.txt"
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
ffmpeg -v error -y -f lavfi -i 'testsrc2=s=1280x720:r=30' \
  -t 300 -vf setsar=4/3 -c:v libx264 -preset veryfast -threads 2 -crf 30 -g 60 \
  -pix_fmt yuv420p -fflags +bitexact -map_metadata -1 -movflags +faststart "$source_assets/wide-300.mp4"
for media in "$source_assets/"*.mp4; do
  sha256sum "$media" | tee -a "$receipt/source-sha256.txt"
  ffprobe -v error -show_entries 'format=duration,size:stream=index,codec_name,codec_type,width,height,sample_aspect_ratio,avg_frame_rate,nb_frames' \
    -of json "$media" > "$receipt/$(basename "$media").json"
done
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$test_apk" | tee "$receipt/apks.sha256"
adb install -r "$apk"
adb install -r "$test_apk"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
adb logcat -c
set +e
timeout 2250s adb shell am instrument -w -r -e class 'com.greenezone.gzphotoeditor.AndroidGifLongExportProfileTest#wide300SecondsExportsAllFrames' "$runner" \
  | tee "$receipt/instrumentation.txt"
status="$?"
set -e
adb logcat -d -s GzGifLongExport:I GzGifJobStage:D GzGifExportStage:D GzGifEncodeStage:D GzGifExportRoute:D GzGifReaderStage:D \
  > "$receipt/full-export-observations.txt"
[[ "$status" == 0 ]]
grep -Fx 'OK (1 test)' "$receipt/instrumentation.txt"
grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/instrumentation.txt"
for case in wide-300; do
  sha="$(grep "/$case.mp4$" "$receipt/source-sha256.txt" | cut -d' ' -f1)"
  line="$(grep -F "case=$case " "$receipt/full-export-observations.txt" | grep -F "sourceSha256=$sha")"
  export_sha="$(sed -n 's/.* sha256=\([a-f0-9]\{64\}\) .*/\1/p' <<< "$line")"
  capsule="$RUNNER_TEMP/$case.gif"
  chunk="$RUNNER_TEMP/$case.readback.part"
  expected_bytes="$(sed -nE 's/.* outputBytes=([0-9]+).*/\1/p' <<< "$line")"
  [[ "$expected_bytes" =~ ^[1-9][0-9]+$ ]]
  : > "$capsule"
  block=1048576
  blocks=16
  for ((offset=0; offset < expected_bytes; offset += block * blocks)); do
    adb exec-out run-as "$app_id" dd if="files/f03-full-output/$case.gif" bs="$block" \
      skip="$((offset / block))" count="$blocks" > "$chunk" 2>> "$receipt/readback-stderr.txt"
    target="$((expected_bytes - offset))"
    (( target <= block * blocks )) || target="$((block * blocks))"
    actual="$(wc -c < "$chunk")"
    printf 'offset=%s expected=%s actual=%s\n' "$offset" "$target" "$actual" >> "$receipt/readback-chunks.txt"
    [[ "$actual" == "$target" ]]
    cat "$chunk" >> "$capsule"
  done
  host_sha="$(sha256sum "$capsule" | cut -d' ' -f1)"
  printf 'device %s\nhost %s\n' "$export_sha" "$host_sha" > "$receipt/digest-readback.txt"
  [[ "$host_sha" == "$export_sha" ]]
  if [[ "$sha" == c70e5ea90d2e0a427a346d51c4e67b0b69fd1d93804728c6c11a6234cefb974c ]]; then
    [[ "$export_sha" == ed31af31a09de6346989f6f226da96efc608323fddcf0af76c883066a838e463 ]]
  fi
  printf '%s %s\n' "$case" "$export_sha" >> "$receipt/export-sha256.txt"
  frames=9000; width=1707; height=720; duration=300
  ffprobe -v error -count_frames -show_entries 'stream=codec_name,width,height,nb_read_frames:format=duration,size' \
    -of json "$capsule" > "$receipt/$case-gif.json"
  python3 - "$receipt/$case-gif.json" "$frames" "$width" "$height" "$duration" <<'PY'
import json
import sys
report = json.load(open(sys.argv[1], encoding="utf-8"))
frames, width, height, duration = map(int, sys.argv[2:])
stream, = report["streams"]
assert stream["codec_name"] == "gif"
assert (stream["width"], stream["height"], int(stream["nb_read_frames"])) == (width, height, frames)
assert abs(float(report["format"]["duration"]) - duration) <= 0.02
PY
  points="select=eq(n\\,0)+eq(n\\,$((frames / 2)))+eq(n\\,$((frames - 1))),scale=32:32:flags=area"
  ffmpeg -v error -y -i "$source_assets/$case.mp4" -vf "$points" -fps_mode vfr \
    -an -pix_fmt rgb24 -f rawvideo "$RUNNER_TEMP/$case-source.rgb"
  ffmpeg -v error -y -i "$capsule" -vf "$points" -fps_mode vfr \
    -an -pix_fmt rgb24 -f rawvideo "$RUNNER_TEMP/$case-output.rgb"
  python3 - "$RUNNER_TEMP/$case-source.rgb" "$RUNNER_TEMP/$case-output.rgb" > "$receipt/$case-pixels.json" <<'PY'
import json
import sys
from pathlib import Path
before, after = (Path(path).read_bytes() for path in sys.argv[1:])
size = 32 * 32 * 3
assert len(before) == len(after) == size * 3
observations = [sum(abs(x - y) for x, y in zip(before[i:i+size], after[i:i+size])) / size
                for i in range(0, len(before), size)]
print(json.dumps({"frameSamples": ["first", "middle", "last"], "meanAbsoluteRgbError": observations}))
PY
done
