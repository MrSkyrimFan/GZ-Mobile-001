#!/usr/bin/env bash
set -euo pipefail
receipt=p80-gif-real-camera-receipt
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '78dd2b3280a4b09bb9c4a4308dae140c29cee250' "$receipt/application-commit.txt"
grep -Fx 'e67e3338ca6d89411cd960c9a06f9a7e35e10dbb' "$receipt/application-tree.txt"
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

  rooted=false
  for attempt in 1 2 3; do
    adb_ci root || true
    if adb_ci wait-for-device && [[ "$(adb_ci shell id -u | tr -d '\r')" == "0" ]]; then
      rooted=true
      break
    fi
    sleep 1
  done
  [[ "$rooted" == "true" ]] || {
    echo "The CI emulator did not return with root after reconnecting." >&2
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
# NASA's Scientific Visualization Studio, item 30623. The team verifies the
# upstream bytes separately from this short, full-size standardized derivative.
camera_url=https://svs.gsfc.nasa.gov/vis/a030000/a030600/a030623/iss_red_camera_2015_1080p.mp4
printf '%s\n' "Credit: NASA" "https://svs.gsfc.nasa.gov/30623/" \
  "https://www.nasa.gov/nasa-brand-center/images-and-media/" "$camera_url" \
  "Derivative: 48 seconds starting at 9 s, 1920 x 1080, 24 fps, square pixels, no audio." \
  > "$receipt/source-provenance.txt"
camera_download="$(mktemp --suffix=.mp4)"
curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
  --max-time 90 --max-filesize 75000000 "$camera_url" --output "$camera_download"
sha256sum "$camera_download" | cut -d ' ' -f 1 > "$receipt/official-source.sha256"
grep -Fx 'ff702bb4c184b93cf69ed8ec5ec4ff0d6b4bcb717be0c72675775d78e84d5965' "$receipt/official-source.sha256"
ffprobe -v error -show_entries 'format=duration,size:stream=codec_name,codec_type,width,height,avg_frame_rate' \
  -of json "$camera_download" > "$receipt/official-source-metadata.json"
ffmpeg -v error -y -ss 9 -i "$camera_download" -t 48 -map 0:v:0 -an \
  -vf 'fps=24,setsar=1' -c:v libx264 -preset veryfast -threads 2 -crf 20 -g 48 \
  -pix_fmt yuv420p -fflags +bitexact -map_metadata -1 -movflags +faststart "$source_assets/earth-1080.mp4"
rm "$camera_download"
for media in "$source_assets/"*.mp4; do
  sha256sum "$media" | tee -a "$receipt/source-sha256.txt"
  ffprobe -v error -show_entries 'format=duration,size:stream=index,codec_name,codec_type,width,height,sample_aspect_ratio,avg_frame_rate,nb_frames' \
    -of json "$media" > "$receipt/$(basename "$media").json"
done
/usr/bin/python3 -c 'from PIL import Image; print(Image.__version__)' > "$receipt/pillow-version.txt"
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$test_apk" | tee "$receipt/apks.sha256"
adb install -r "$apk"
adb install -r "$test_apk"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
adb logcat -c
adb logcat -v brief -s GzGifFullProfile:I GzGifJobStage:D GzGifEncodeStage:D GzGifExportStage:D GzGifExportRoute:D > "$receipt/android-stages.txt" &
logcat_pid=$!
trap 'kill "$logcat_pid" 2>/dev/null || true' EXIT
output_dir="$(mktemp -d)"
overall=0
exercise() {
  local media="$1" method="$2" saved log
  saved="$output_dir/$media.gif"
  log="$receipt/instrumentation-$media.txt"
  timeout 720s adb shell am instrument -w -r -e class "com.greenezone.gzphotoeditor.AndroidGifRealCameraSourceProfileTest#$method" "$runner" | tee "$log" || return 1
  grep -Fx 'OK (1 test)' "$log" || return 1
  grep -Fx 'INSTRUMENTATION_CODE: -1' "$log" || return 1
  adb exec-out run-as "$app_id" cat files/gif-real-camera-output.gif > "$saved" 2> "$receipt/provider-copy-error.txt" || return 1
  test -s "$saved" || { echo "The independently captured MediaStore output was empty." >&2; return 1; }
  sha256sum "$saved" | tee "$receipt/independent-android-output.sha256"
  /usr/bin/python3 .github/scripts/p80-gif-real-camera-receipt-verify.py "$media" \
    "$source_assets/$media.mp4" "$saved" "$receipt/android-stages.txt" "$receipt/decoded-$media.json" \
    2>&1 | tee "$receipt/independent-verifier.txt" || return 1
  rm "$saved"
  adb shell run-as "$app_id" rm files/gif-real-camera-output.gif
  adb shell rm -f "/sdcard/Pictures/gz-f03-proof/$media-result.gif"
}
exercise earth-1080 originalSizeLateTrimRetainsEarthCameraPixelsAndTiming || overall=1
exit "$overall"
