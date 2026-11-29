#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-gif-variable-rate-output
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '0dd71a5c55ab8296909fe795b94e74f80af0f7ea' "$receipt/application-commit.txt"
grep -Fx '3f436ab805eea3d21a848a4f8022f86e0ab323ae' "$receipt/application-tree.txt"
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
assets=app/src/androidTest/assets/f03
mkdir -p "$assets"
sample="$assets/vfr-5.mp4"
python3 - <<'PY' | ffmpeg -v error -y -f rawvideo -pixel_format rgb24 -video_size 96x64 -framerate 20 -i - \
  -vf "setpts='if(eq(N,0),0,if(eq(N,1),1,if(eq(N,2),4,if(eq(N,3),6,11))))'" \
  -fps_mode passthrough -enc_time_base 1/20 -c:v libx264 -threads 1 -preset veryfast -crf 15 \
  -x264-params 'bframes=0:keyint=1' -pix_fmt yuv420p -fflags +bitexact -map_metadata -1 \
  -movflags +faststart "$sample"
import sys
for color in ([240,16,16],[16,230,16],[16,16,235],[236,228,12],[14,224,228]):
    sys.stdout.buffer.write(bytes(color) * (96 * 64))
PY
sha256sum "$sample" | tee "$receipt/source-sha256.txt"
source_sha="$(cut -d' ' -f1 "$receipt/source-sha256.txt")"
ffprobe -v error -select_streams v:0 -show_frames -show_streams \
    -show_entries 'frame=best_effort_timestamp_time:stream=width,height,duration' -of json "$sample" > "$receipt/source.json"
python3 - "$receipt/source.json" <<'PY'
import json, sys
from decimal import Decimal
source = json.load(open(sys.argv[1]))
frames = [int(Decimal(frame["best_effort_timestamp_time"])*1000) for frame in source["frames"]]
assert frames == [0,50,200,300,550], frames
stream = source["streams"][0]
assert (stream["width"],stream["height"],Decimal(stream["duration"])) == (96,64,Decimal('0.600')), stream
PY
cp "$sample" "$receipt/vfr-source.mp4"
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$test_apk" | tee "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
adb install -r "$apk"
adb install -r "$test_apk"
adb shell pm clear "$app_id" | grep -Fx Success
adb logcat -c
set +e
timeout 200s adb shell am instrument -w -r -e class \
    com.greenezone.gzphotoeditor.AndroidGifVariableRateProfileTest "$test_id/androidx.test.runner.AndroidJUnitRunner" |
    tee "$receipt/instrumentation.txt"
runner_exit="${PIPESTATUS[0]}"
set -e
adb logcat -d -s GzGifLongExport:I GzGifJobStage:D GzGifExportStage:D GzGifEncodeStage:D GzGifReaderStage:D \
    > "$receipt/timing.txt"
[[ "$runner_exit" == 0 ]]
grep -Fx 'OK (2 tests)' "$receipt/instrumentation.txt"
grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/instrumentation.txt"
for output in vfr-5 vfr-5-reverse; do
  adb exec-out run-as "$app_id" cat "files/f03-full-output/$output.gif" > "$receipt/$output.gif"
  digest="$(sha256sum "$receipt/$output.gif" | cut -d' ' -f1)"
  grep -F "case=$output " "$receipt/timing.txt" | grep -F "sourceSha256=$source_sha" | grep -F " sha256=$digest "
  ffprobe -v error -select_streams v:0 -show_frames -show_streams \
    -show_entries 'frame=best_effort_timestamp_time,pkt_duration_time:stream=codec_name,width,height,duration' \
    -of json "$receipt/$output.gif" > "$receipt/$output.json"
  ffmpeg -v error -y -i "$receipt/$output.gif" -fps_mode passthrough -pix_fmt rgb24 -f rawvideo "$receipt/$output.rgb"
done
python3 - "$receipt" <<'PY'
import json, sys
from decimal import Decimal
from pathlib import Path
root = Path(sys.argv[1])
colors = ([240,16,16],[16,230,16],[16,16,235],[236,228,12],[14,224,228])
for reverse in (False, True):
    path = 'vfr-5-reverse' if reverse else 'vfr-5'
    holds = [50,150,100,250,50]
    if reverse:
        holds.reverse()
    pts = [sum(holds[:i]) for i in range(len(holds))]
    result = json.loads((root/(path+'.json')).read_bytes())
    stream = result["streams"][0]
    assert (stream["codec_name"],stream["width"],stream["height"]) == ('gif',96,64), stream
    assert Decimal(stream['duration']) == Decimal('0.600'), stream
    frames = result['frames']
    actual_pts = [int(Decimal(frame['best_effort_timestamp_time'])*1000) for frame in frames]
    actual_holds = [int(Decimal(frame['pkt_duration_time'])*1000) for frame in frames]
    assert actual_pts == pts and actual_holds == holds, (actual_pts, actual_holds, pts, holds)
    pixels = (root/(path+'.rgb')).read_bytes()
    assert len(pixels) == 5 * 96 * 64 * 3, len(pixels)
    expected = list(reversed(colors)) if reverse else list(colors)
    for index, color in enumerate(expected):
        center = ((index * 96 * 64) + 32 * 96 + 48) * 3
        pixel = pixels[center:center+3]
        assert max(abs(a-b) for a,b in zip(pixel,color)) <= 12, (path,index,list(pixel),color)
    print(path, 'pts_ms=', actual_pts, 'holds_ms=', actual_holds, 'correct distinct decoded colors')
PY
