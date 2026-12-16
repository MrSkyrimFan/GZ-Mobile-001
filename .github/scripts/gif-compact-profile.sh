#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

receipts=pilot-receipts/gif-compact-profile
serial=emulator-5554
api=${GZ_SHARD_API:-}
size_pattern='[1-9][0-9]{0,4}x[1-9][0-9]{0,4}'

fail() {
  printf 'Compact GIF guest profile: %s\n' "$*" >&2
  exit 1
}

case "$api" in
  29|35) ;;
  *) fail 'Expected the exact API 29 or 35 matrix guest.' ;;
esac

# Android reports its base display value on the Override line, when present.
effective_wm_value() {
  local file=$1 kind=$2 pattern=$3 line physical= override=
  local physical_line="^Physical $kind: ($pattern)$"
  local override_line="^Override $kind: ($pattern)$"
  [[ -f "$file" ]] || return 1
  while true; do
    if ! IFS= read -r line; then
      [[ -z "$line" ]] || return 1
      break
    fi
    if [[ "$line" =~ $physical_line && -z "$physical" ]]; then
      physical=${BASH_REMATCH[1]}
    elif [[ "$line" =~ $override_line && -n "$physical" && -z "$override" ]]; then
      override=${BASH_REMATCH[1]}
    else
      return 1
    fi
  done < "$file"
  [[ -n "$physical" ]] || return 1
  printf '%s\n' "${override:-$physical}"
}

display_density_for_size() {
  local size=$1 width=${1%x*} height=${1#*x}
  [[ "$size" =~ ^$size_pattern$ ]] || return 1
  (( height > width && width % 2 == 0 && width / 2 >= 72 )) || return 1
  printf '%s\n' "$((width / 2))"
}

verify_guest() {
  local snapshot=$1 actual_user
  actual_user=$(cat "$snapshot/user.txt") || return 1
  [[ "$actual_user" =~ ^[0-9]+$ ]] &&
    cmp -s "$snapshot/user.txt" <(printf '%s\n' "$actual_user") &&
    cmp -s "$snapshot/serial.txt" <(printf '%s\n' "$serial") &&
    cmp -s "$snapshot/api.txt" <(printf '%s\n' "$api") &&
    cmp -s "$snapshot/adb-state.txt" <(printf 'device\n') &&
    cmp -s "$snapshot/boot-completed.txt" <(printf '1\n') &&
    cmp -s "$snapshot/qemu.txt" <(printf '1\n')
}

verify_readback() {
  local snapshot=$1 size density actual_density config token
  local -a qualifiers
  local widths=0 orientations=0
  verify_guest "$snapshot" || return 1
  cmp -s "$receipts/original-user.txt" "$snapshot/user.txt" || return 1
  cmp -s "$receipts/original-wm-size.txt" "$snapshot/wm-size.txt" || return 1
  size=$(effective_wm_value "$snapshot/wm-size.txt" size "$size_pattern") || return 1
  density=$(display_density_for_size "$size") || return 1
  actual_density=$(effective_wm_value "$snapshot/wm-density.txt" density '[1-9][0-9]{0,4}') || return 1
  [[ "$actual_density" == "$density" ]] || return 1
  cmp -s "$snapshot/font-scale.txt" <(printf '2.0\n') || return 1
  [[ -f "$snapshot/am-config.txt" ]] || return 1
  config=$(sed -n 's/^config: //p' "$snapshot/am-config.txt") || return 1
  [[ "$config" =~ ^[a-zA-Z0-9+_-]+$ ]] || return 1
  IFS=- read -r -a qualifiers <<< "$config"
  for token in "${qualifiers[@]}"; do
    if [[ "$token" =~ ^w[0-9]+dp$ ]]; then
      [[ "$token" == w320dp ]] || return 1
      widths=$((widths + 1))
    elif [[ "$token" == port || "$token" == land || "$token" == square ]]; then
      [[ "$token" == port ]] || return 1
      orientations=$((orientations + 1))
    fi
  done
  [[ "$widths" == 1 && "$orientations" == 1 ]]
}

verify_complete() {
  cmp -s "$receipts/runner-exit.txt" <(printf '0\n') &&
    verify_readback "$receipts/before" &&
    verify_readback "$receipts/after"
}

if [[ ${1:-} == --verify ]]; then
  [[ $# == 1 ]] || fail 'Receipt validation takes no other arguments.'
  verify_complete || fail 'Missing or inconsistent before/after native configuration receipts.'
  exit 0
fi

[[ $# -gt 0 ]] || fail 'Expected the ordinary shard runner arguments.'
[[ ${ANDROID_SERIAL:-$serial} == "$serial" ]] || fail 'Wrong emulator serial.'
export ANDROID_SERIAL=$serial
mkdir -p pilot-receipts
mkdir "$receipts" "$receipts/before" "$receipts/after"

guest() {
  timeout 8s adb -s "$serial" "$@" | tr -d '\r'
}

capture_guest() {
  local snapshot=$1 status=0
  printf '%s\n' "$serial" > "$snapshot/serial.txt" || status=1
  guest get-state > "$snapshot/adb-state.txt" || status=1
  guest shell getprop ro.build.version.sdk > "$snapshot/api.txt" || status=1
  guest shell getprop sys.boot_completed > "$snapshot/boot-completed.txt" || status=1
  guest shell getprop ro.kernel.qemu > "$snapshot/qemu.txt" || status=1
  guest shell cmd activity get-current-user > "$snapshot/user.txt" || status=1
  return "$status"
}

capture_profile() {
  local snapshot=$1 status=0
  guest shell wm size > "$snapshot/wm-size.txt" || status=1
  guest shell wm density > "$snapshot/wm-density.txt" || status=1
  guest shell am get-config > "$snapshot/am-config.txt" || status=1
  guest shell settings get --user "$user" system font_scale > "$snapshot/font-scale.txt" || status=1
  guest shell cmd activity get-current-user > "$snapshot/user.txt" || status=1
  return "$status"
}

capture_guest "$receipts/before"
verify_guest "$receipts/before" || fail 'Expected the booted CI emulator before configuring it.'
cp "$receipts/before/user.txt" "$receipts/original-user.txt"
user=$(cat "$receipts/original-user.txt")
guest shell wm size > "$receipts/original-wm-size.txt"
size=$(effective_wm_value "$receipts/original-wm-size.txt" size "$size_pattern") ||
  fail 'Could not determine the emulator display size.'
density=$(display_density_for_size "$size") || fail 'The display needs an even portrait pixel width.'
guest shell wm density "$density"
guest shell settings put --user "$user" system font_scale 2.0

deadline=$((SECONDS + 35))
ready=false
while (( SECONDS < deadline )); do
  if capture_profile "$receipts/before" && verify_readback "$receipts/before"; then
    ready=true
    break
  fi
  sleep 1
done
[[ "$ready" == true ]] || fail 'The effective density, portrait w320dp configuration and font scale did not settle.'
printf 'Verified %s at %s dpi for API %s, portrait w320dp, font scale 2.0.\n' "$size" "$density" "$api"

# The inherited API 29 runner can restart the framework. Keep both boundary observations.
runner_status=0
bash "$(dirname -- "${BASH_SOURCE[0]}")/android-shard-runner.sh" "$@" || runner_status=$?
post_status=0
printf '%s\n' "$runner_status" > "$receipts/runner-exit.txt" || post_status=1
capture_guest "$receipts/after" || post_status=1
capture_profile "$receipts/after" || post_status=1
verify_readback "$receipts/after" || post_status=1
if (( post_status != 0 )); then
  printf 'Compact GIF guest profile: missing or inconsistent post-run native configuration.\n' >&2
fi
if (( runner_status != 0 )); then
  exit "$runner_status"
fi
(( post_status == 0 )) || fail 'The runner succeeded without a valid post-run configuration.'
verify_complete || fail 'Missing or inconsistent before/after native configuration receipts.'
