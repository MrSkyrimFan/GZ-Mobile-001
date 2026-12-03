#!/usr/bin/env bash
set -euo pipefail

g08_prepare_capture() {
  case "$G08_DIAGNOSTIC_ARM" in
    generate)
      g08_extra_args=' -e gifGenerateLongFixture true'
      return
      ;;
    isolated|original-prefix) ;;
    *) fail "Unknown GIF diagnostic arm." ;;
  esac

  local input="$G08_RECEIPTS/inputs" digest guest_digest
  digest="$(cut -d ' ' -f 1 "$input/fixture.sha256")"
  [[ "$digest" =~ ^[a-f0-9]{64}$ ]] || fail "Invalid fixture digest."
  (cd "$input" && sha256sum --check fixture.sha256)
  timeout 10s adb shell -T run-as "$app_id" mkdir -p cache
  timeout 15s adb shell -T run-as "$app_id" dd of=cache/gz-g08-portrait-125s.mp4 \
    < "$input/portrait-125s.mp4" > "$receipts/fixture-stage.txt" 2>&1
  guest_digest="$(timeout 10s adb exec-out run-as "$app_id" sha256sum cache/gz-g08-portrait-125s.mp4)"
  printf '%s\n' "$guest_digest" > "$receipts/guest-fixture.sha256"
  [[ "${guest_digest%% *}" == "$digest" ]] || fail "Guest fixture digest differs."
  g08_extra_args=" -e gifLongSourceSha256 $digest"
  timeout 10s adb shell setprop log.tag.GzGifStartHandoff DEBUG
  [[ "$(guest_prop log.tag.GzGifStartHandoff)" == DEBUG ]] || fail "GIF handoff trace tag is unavailable."

  if [[ -r "$ANDROID_HOME/emulator/source.properties" ]]; then
    cat "$ANDROID_HOME/emulator/source.properties" > "$receipts/emulator-sdk-package.txt" || true
  fi
  {
    for name in ro.build.fingerprint ro.build.type ro.product.cpu.abi dalvik.vm.heapgrowthlimit; do
      printf '%s=%s\n' "$name" "$(guest_prop "$name")"
    done
    timeout 10s adb shell perfetto --version
  } > "$receipts/trace-environment.txt"
  timeout 10s adb shell perfetto --query > "$receipts/perfetto-query.txt"
  for source in linux.ftrace linux.process_stats android.log; do
    grep -Fq "$source" "$receipts/perfetto-query.txt" || fail "Perfetto data source unavailable: $source"
  done
  {
    cat /proc/stat
    if [[ -r /proc/pressure/cpu ]]; then cat /proc/pressure/cpu || true; fi
  } > "$receipts/host-cpu-before.txt"
  g08_trace_path="/data/misc/perfetto-traces/g08-$G08_DIAGNOSTIC_ARM.pftrace"
  cp "$script_dir/g08-api35.pbtxt" "$receipts/"
  g08_trace_pid="$(timeout 35s adb shell perfetto --txt -c - -o "$g08_trace_path" --background-wait \
    < "$receipts/g08-api35.pbtxt" 2> "$receipts/perfetto-start.stderr.txt" | tr -d '\r')"
  [[ "$g08_trace_pid" =~ ^[1-9][0-9]*$ ]] || fail "Perfetto did not report an active trace PID."
}

g08_run_guest_instrumentation() {
  local remote="/data/local/tmp/g08-$G08_DIAGNOSTIC_ARM" dispatch_status=0 completed=false
  local deadline=$((SECONDS + 215))
  timeout 10s adb shell -T -n "mkdir '$remote' && command -v setsid && command -v am" \
    > "$receipts/guest-launch-readiness.txt" 2>&1 || return 1

  cat > "$receipts/guest-instrumentation.sh" <<'GUEST'
#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
{
  printf 'GZ_SHARD_INSTRUMENTATION_START\n'
  /system/bin/am instrument -w -r "$@"
  result=$?
  printf '\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\n' "$result"
} > "$folder/ordinary.instrumentation.txt" 2> "$folder/ordinary.launch.stderr.txt"
printf '%s\n' "$result" > "$folder/terminal.partial" && mv "$folder/terminal.partial" "$folder/terminal.txt"
GUEST
  timeout 15s adb push "$receipts/guest-instrumentation.sh" "$remote/instrument.sh" \
    > "$receipts/guest-script-push.txt" 2>&1 || return 1

  # Launch once. An ambiguous ADB acknowledgement cannot authorize a second invocation.
  timeout 10s adb shell -T -n \
    "setsid /system/bin/sh '$remote/instrument.sh' -e class '$selector_csv'$g08_extra_args '$runner' </dev/null >'$remote/launcher.txt' 2>&1 &" \
    > "$receipts/guest-dispatch.txt" 2>&1 || dispatch_status=$?
  printf '%s\n' "$dispatch_status" > "$receipts/guest-dispatch.exit-code.txt"

  while ((SECONDS < deadline)); do
    if timeout 6s adb shell -T -n "test -s '$remote/terminal.txt'" >/dev/null 2>&1; then
      completed=true
      break
    fi
    sleep 4
  done

  timeout 15s adb exec-out cat "$remote/ordinary.instrumentation.txt" \
    2> "$receipts/guest-stdout-retrieval.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
  timeout 10s adb exec-out cat "$remote/ordinary.launch.stderr.txt" \
    > "$receipts/ordinary.launch.stderr.txt" 2> "$receipts/guest-stderr-retrieval.stderr.txt" || pipeline_status[1]=1
  timeout 8s adb exec-out cat "$remote/launcher.txt" > "$receipts/guest-launcher.txt" 2>&1 || true
  timeout 8s adb logcat -d -b main -b system -b crash -v threadtime -t 1500 \
    > "$receipts/ordinary.logcat-tail.txt" 2> "$receipts/ordinary.logcat-tail.stderr.txt" || true

  if [[ "$completed" == true ]] && timeout 8s adb exec-out cat "$remote/terminal.txt" \
      > "$receipts/guest-terminal.txt" 2> "$receipts/guest-terminal-retrieval.stderr.txt" &&
      grep -Fxq 0 "$receipts/guest-terminal.txt"; then
    return 0
  fi
  pipeline_status[1]=1
  return 1
}

g08_stop_capture() {
  [[ -n "${g08_trace_pid:-}" ]] || return 0
  local pid="$g08_trace_pid" attempt
  g08_trace_pid=
  timeout 5s adb shell kill -TERM "$pid" > "$receipts/perfetto-stop.txt" 2>&1 || true
  for attempt in {1..20}; do
    if ! timeout 4s adb shell "test -d /proc/$pid" >/dev/null 2>&1; then break; fi
    sleep .25
  done
  {
    cat /proc/stat
    if [[ -r /proc/pressure/cpu ]]; then cat /proc/pressure/cpu || true; fi
  } > "$receipts/host-cpu-after.txt"
  timeout 25s adb pull "$g08_trace_path" "$receipts/g08.pftrace" > "$receipts/perfetto-pull.txt" 2>&1
  test -s "$receipts/g08.pftrace"
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  arm="${1:?Expected generate, isolated, or original-prefix}"
  export G08_DIAGNOSTIC_ARM="$arm"
  root="${G08_RECEIPTS:?Expected the diagnostic receipt directory}"
  out="$root/$arm"
  input="$root/inputs"
  scripts="$(dirname -- "${BASH_SOURCE[0]}")"
  prefix=com.greenezone.gzphotoeditor
  profile="$prefix.AndroidGifPreparationProfileTest#verifiedTwoMinutePortraitSourceMeasuresLateTrimAndKeepsOriginal"
  legacy="$prefix.AndroidGifLegacyFramingRouteTest"
  case "$arm" in
    generate) selectors="$prefix.AndroidGifLongSourceFixtureGenerator#stageTwoMinutePortraitSource" ;;
    isolated) selectors="$profile" ;;
    original-prefix)
      methods=(
        "$prefix.AndroidBackRotationTest#rotationRetainsProSelectedToolViewportAndUndo"
        "$legacy#actualFramingComparisonKeepsTheInspectedCaptionKeyWithinTheSameSourceFrame"
        "$legacy#actualV4DisplayCopyPreviewsBothFramingsAndKeepsTheOriginalNamedBytes"
        "$legacy#rememberRefusesChangedDisplayGeometryWithIdenticalEncodedFramesAndTimestamps"
        "$profile"
      )
      selectors="$(IFS=,; printf '%s' "${methods[*]}")"
      ;;
    *) exit 2 ;;
  esac

  mkdir -p "$out"
  printf '%s\n' "$selectors" > "$out/selected.csv"
  (cd "$input" && sha256sum --check apks.sha256)
  run_status=0
  timeout --signal=TERM --kill-after=15s 280s bash "$scripts/g08-android-shard-runner.sh" \
    --methods "$out/selected.csv" --receipts "$out" --with-recovery false \
    --apk "$input/app.apk" --test-apk "$input/test.apk" || run_status=$?
  printf '%s\n' "$run_status" > "$out/runner-command.exit-code.txt"

  receipt_status=1
  if [[ -s "$out/ordinary.instrumentation.txt" ]]; then
    receipt_status=0
    python3 "$scripts/android-instrumentation-receipt.py" --raw "$out/ordinary.instrumentation.txt" \
      --output "$out/ordinary.xml" || receipt_status=$?
  else
    printf 'Guest instrumentation receipt unavailable (runner exit %s).\n' "$run_status" \
      | tee "$out/instrumentation-unavailable.txt" >&2
  fi
  if [[ "$arm" == generate ]]; then
    [[ "$run_status" == 0 && "$receipt_status" == 0 ]] || exit 1
    mapfile -t packages < "$out/packages.txt"
    timeout 15s adb exec-out run-as "${packages[0]}" cat cache/gz-g08-portrait-125s.mp4 \
      > "$input/portrait-125s.mp4"
    test -s "$input/portrait-125s.mp4"
    (cd "$input" && sha256sum portrait-125s.mp4 > fixture.sha256)
    timeout 10s adb exec-out run-as "${packages[0]}" sha256sum cache/gz-g08-portrait-125s.mp4 \
      > "$out/generated-guest.sha256"
    cmp <(cut -d ' ' -f 1 "$out/generated-guest.sha256") <(cut -d ' ' -f 1 "$input/fixture.sha256")
  else
    analysis_status=1
    if [[ -s "$out/g08.pftrace" ]]; then
      analysis_status=0
      "$RUNNER_TEMP/g08-perfetto/bin/python" "$scripts/g08-api35-trace.py" "$out" "$input/fixture.sha256" \
        || analysis_status=$?
    else
      printf 'Perfetto trace unavailable (runner exit %s).\n' "$run_status" \
        | tee "$out/trace-unavailable.txt" >&2
    fi
    [[ "$run_status" == 0 && "$receipt_status" == 0 && "$analysis_status" == 0 ]]
  fi
fi
