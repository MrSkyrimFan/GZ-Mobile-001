#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-gif-hdr-source-profile
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'b10df86280ca33bfc578853bb9594354328827a0' "$receipt/application-commit.txt"
grep -Fx '8487f7e534fa2a0c61d0c15299cae0e2da2fac10' "$receipt/application-tree.txt"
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
assets=app/src/androidTest/assets/gif-hdr
mkdir -p "$assets"
for kind in pq10 hlg10; do
  if [[ "$kind" == pq10 ]]; then transfer=smpte2084; else transfer=arib-std-b67; fi
  python3 - "$kind" <<'PY' | ffmpeg -v error -y -f rawvideo -pixel_format yuv420p10le -video_size 96x64 \
    -framerate 5 -i - -c:v libx265 -profile:v main10 -pix_fmt yuv420p10le -color_primaries bt2020 \
    -colorspace bt2020nc -color_trc "$transfer" -color_range tv -x265-params \
    "pools=1:frame-threads=1:keyint=5:min-keyint=5:scenecut=0:bframes=0:log-level=error:colorprim=bt2020:transfer=$transfer:colormatrix=bt2020nc:range=limited" \
    -crf 10 -movflags +faststart "$assets/$kind.mp4"
import struct,sys
kind=sys.argv[1]
def pq(nits):
    x=(nits/10000)**(2610/16384)
    return ((3424/4096+(2413/4096*32)*x)/(1+(2392/4096*32)*x))**(2523/4096*128)
values=[pq(x) for x in [100,203,400,1000]] if kind=='pq10' else [.25,.5,.70,.9]
codes=[64+round(x*876) for x in values]
for frame in range(5):
    order=codes if frame%2==0 else codes[::-1]
    row=[p for value in order for p in [value]*24]
    lum=struct.pack('<'+'H'*len(row),*row)*64
    uv=struct.pack('<H',512)*(48*32*2)
    sys.stdout.buffer.write(lum+uv)
PY
  ffprobe -v error -count_frames -select_streams v:0 -show_streams -show_entries \
    'stream=codec_name,profile,pix_fmt,color_space,color_primaries,color_transfer,color_range,width,height,nb_read_frames,duration' \
    -of json "$assets/$kind.mp4" > "$receipt/$kind-source.json"
  python3 - "$receipt/$kind-source.json" "$transfer" <<'PY'
import json,sys
stream=json.load(open(sys.argv[1]))['streams'][0]
assert stream['codec_name']=='hevc' and stream['profile']=='Main 10' and stream['pix_fmt']=='yuv420p10le',stream
assert (stream['color_transfer'],stream['color_space'],stream['color_primaries'],stream['color_range']) == \
        (sys.argv[2],'bt2020nc','bt2020','tv'),stream
assert (stream['width'],stream['height'],int(stream['nb_read_frames']))==(96,64,5),stream
PY
  cp "$assets/$kind.mp4" "$receipt/$kind-source.mp4"
done
sha256sum "$receipt/"*-source.mp4 > "$receipt/sources.sha256"
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$test_apk" > "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
adb install -r "$apk"
adb install -r "$test_apk"
adb shell pm clear "$app_id" | grep -Fx Success
adb logcat -c
set +e
timeout 300s adb shell am instrument -w -r -e class com.greenezone.gzphotoeditor.AndroidGifHdrSourceProfileTest \
  "$test_id/androidx.test.runner.AndroidJUnitRunner" | tee "$receipt/instrumentation.txt"
exit_code="${PIPESTATUS[0]}"
set -e
adb logcat -d -s GzGifHdrProbe:I GzGifLongExport:I GzGifJobStage:D GzGifExportStage:D GzGifReaderStage:D \
  > "$receipt/device-source-and-output.txt"
adb logcat -d -v brief -s MediaMetadataRetriever:V StagefrightMetadataRetriever:V FrameDecoder:V CCodec:W ACodec:W MediaCodec:W Codec2Client:W > "$receipt/system-decoders.txt"
for kind in pq10 hlg10; do
  grep -F "case=$kind decoder=hevc-count=" "$receipt/device-source-and-output.txt"
  grep -F "case=$kind decoder=retriever-scaled=" "$receipt/device-source-and-output.txt"
  grep -F "case=$kind decoder=retriever-full=" "$receipt/device-source-and-output.txt"
done
[[ "$exit_code" == 0 ]]
grep -Fx 'OK (2 tests)' "$receipt/instrumentation.txt"
grep -Fx 'INSTRUMENTATION_CODE: -1' "$receipt/instrumentation.txt"
for kind in pq10 hlg10; do
  adb exec-out run-as "$app_id" cat "files/f03-full-output/$kind.gif" > "$receipt/$kind.gif"
  digest="$(sha256sum "$receipt/$kind.gif" | cut -d' ' -f1)"
  grep -F "case=$kind " "$receipt/device-source-and-output.txt" | grep -F " sha256=$digest "
  ffprobe -v error -count_frames -select_streams v:0 -show_streams -show_entries \
    'stream=codec_name,profile,pix_fmt,width,height,nb_read_frames,duration' -of json "$receipt/$kind.gif" \
    > "$receipt/$kind-output.json"
  ffmpeg -v error -y -i "$receipt/$kind.gif" -fps_mode passthrough -pix_fmt rgb24 -f rawvideo "$receipt/$kind.rgb"
done
python3 - "$receipt" <<'PY'
import json,sys
from pathlib import Path
root=Path(sys.argv[1])
data={}
for kind in ('pq10','hlg10'):
    stream=json.loads((root/(kind+'-output.json')).read_bytes())['streams'][0]
    assert (stream['codec_name'],stream['width'],stream['height'],int(stream['nb_read_frames']))==('gif',96,64,5)
    assert abs(float(stream['duration'])-1.0)<=.01
    rgb=(root/(kind+'.rgb')).read_bytes()
    assert len(rgb)==5*96*64*3
    values=[]
    for frame in range(5):
        bands=[]
        for x in [12,36,60,84]:
            pos=(frame*96*64+32*96+x)*3
            bands.append(list(rgb[pos:pos+3]))
        values.append(bands)
    data[kind]=values
(root/'measured-output-rgb.json').write_text(json.dumps(data,indent=2)+'\n')
print(json.dumps(data))
PY
