#!/usr/bin/env bash
# Sourced by the Collage parent-publication check. The caller owns phase verdicts.

_parent_phase_adb() {
  local limit=$1
  shift
  timeout "$limit" adb -s emulator-5554 "$@"
}

_parent_phase_code() {
  [[ "$1" =~ ^(0|[1-9][0-9]{0,2})$ ]] && (( $1 <= 255 ))
}

_parent_phase_remote() {
  local api=$1 receipts=$2 remote
  [[ ( "$api" == 29 || "$api" == 35 ) && -f "$receipts/phase-api.txt" &&
     "$(<"$receipts/phase-api.txt")" == "$api" && -f "$receipts/guest-directory.txt" ]] || return 2
  remote=$(<"$receipts/guest-directory.txt")
  [[ "$remote" =~ ^/data/local/tmp/gz-collage-parent-phase\.[A-Za-z0-9]{8}$ ]] || return 2
  printf '%s\n' "$remote"
}

parent_phase_dispatch() {
  [[ $# == 7 ]] || return 2
  local api=$1 phase=$2 user=$3 component=$4 selector=$5 attempt=$6 receipts=$7
  local remote launch prereqs guest_hash host_hash status=0
  [[ ( "$api" == 29 || "$api" == 35 ) &&
     ( "$phase" == parent-held-seed || "$phase" == parent-held-resume ) &&
     "$user" =~ ^(0|[1-9][0-9]*)$ &&
     "$component" =~ ^com\.greenezone\.gzphotoeditor\.phonetest\.v[0-9]+\.test/androidx\.test\.runner\.AndroidJUnitRunner$ &&
     "$selector" == com.greenezone.gzphotoeditor.AndroidCollageRootRecoveryTest#resumesNamedLayoutHistoryAfterFreshMountAndRejectsAChangedOriginal &&
     "$attempt" =~ ^[A-Za-z0-9_-]{1,64}$ &&
     -n "$receipts" && "${ANDROID_SERIAL:-emulator-5554}" == emulator-5554 ]] || return 2

  mkdir -p -- "$receipts" && mkdir -- "$receipts/dispatch.claimed" || return 2
  printf '%s\n' "$api" > "$receipts/phase-api.txt" || return 2
  printf 'phase=%s\nuser=%s\ncomponent=%s\nselector=%s\nattempt=%s\n' \
    "$phase" "$user" "$component" "$selector" "$attempt" > "$receipts/phase-arguments.txt" || return 2
  printf '%s\n' "$selector" > "$receipts/selector.txt" || return 2

  prereqs='command -v am >/dev/null'
  if [[ "$api" == 35 ]]; then
    prereqs+=' && command -v setsid >/dev/null'
  fi
  remote=$(_parent_phase_adb 10 shell -T -n \
    "$prereqs && mktemp -d /data/local/tmp/gz-collage-parent-phase.XXXXXXXX" \
    2> "$receipts/guest-preflight.stderr.txt") || return 2
  remote=${remote//$'\r'/}
  [[ "$remote" =~ ^/data/local/tmp/gz-collage-parent-phase\.[A-Za-z0-9]{8}$ ]] || return 2
  printf '%s\n' "$remote" > "$receipts/guest-directory.txt" || return 2

  _parent_phase_adb 15 push "$receipts/selector.txt" "$remote/selector.txt" \
    > "$receipts/selector-transfer.txt" 2>&1 || return 2
  host_hash=$(sha256sum -- "$receipts/selector.txt") || return 2
  guest_hash=$(_parent_phase_adb 10 shell -T -n sha256sum "$remote/selector.txt" \
    2> "$receipts/selector-hash.stderr.txt") || return 2
  guest_hash=${guest_hash//$'\r'/}
  [[ "${host_hash%% *}" == "${guest_hash%% *}" ]] || return 2
  printf 'selector SHA-256: %s\n' "${host_hash%% *}" >> "$receipts/selector-transfer.txt" || return 2

  cat > "$receipts/guest-instrumentation.sh" <<'GUEST' || return 2
#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
api=$1
phase=$2
user=$3
component=$4
attempt=$5

run_instrumentation() {
  printf 'GZ_SHARD_INSTRUMENTATION_START\n' || return 1
  if IFS= read -r selector < "$folder/selector.txt" && [ -n "$selector" ]; then
    /system/bin/am instrument -w -r --user "$user" -e class "$selector" \
      -e gzCollageRootPhase "$phase" -e gzCollageRootAttempt "$attempt" "$component"
    result=$?
  else
    echo "Could not read the assigned instrumentation selector." >&2
    result=1
  fi
  printf '\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\n' "$result"
}

if [ "$api" = 35 ]; then
  run_instrumentation > "$folder/instrumentation.txt" 2> "$folder/launcher.stderr.txt" || exit 1
  # Both streams are closed before this terminal record appears.
  printf '%s\n' "$result" > "$folder/terminal.partial" &&
    mv "$folder/terminal.partial" "$folder/terminal.txt"
else
  run_instrumentation 2> "$folder/launcher.stderr.txt"
fi
GUEST
  _parent_phase_adb 15 push "$receipts/guest-instrumentation.sh" "$remote/instrument.sh" \
    > "$receipts/guest-script-push.txt" 2>&1 || return 2
  launch="/system/bin/sh '$remote/instrument.sh' '$api' '$phase' '$user' '$component' '$attempt'"

  # A transport error leaves dispatch ambiguous. Never issue this launch again.
  if [[ "$api" == 35 ]]; then
    _parent_phase_adb 10 shell -T -n \
      "setsid $launch </dev/null >'$remote/launcher.txt' 2>&1 &" \
      > "$receipts/guest-dispatch.txt" 2>&1 || status=$?
    printf '%s\n' "$status" > "$receipts/guest-dispatch.exit-code.txt" || return 2
    [[ "$status" == 0 ]] || return 2
  else
    (
      local adb_status=0
      adb -s emulator-5554 shell -T -x -n "$launch" \
        > "$receipts/instrumentation.txt" 2> "$receipts/launcher.adb.stderr.txt" || adb_status=$?
      # Legacy ADB supplies transport status here. The guest footer holds the am result.
      printf '%s\n' "$adb_status" > "$receipts/host-terminal.partial" &&
        mv "$receipts/host-terminal.partial" "$receipts/host-terminal.txt"
    ) </dev/null > "$receipts/host-launcher.txt" 2>&1 &
    printf '%s\n' "$!" > "$receipts/host-launcher.pid" || return 2
  fi
}

_parent_phase_footer() {
  awk '
    { sub(/\r$/, "") }
    /^GZ_SHARD_INSTRUMENTATION_START$/ { starts++; if (!ends) ordered = 1 }
    /^GZ_SHARD_INSTRUMENTATION_EXIT=/ { ends++; code = substr($0, index($0, "=") + 1) }
    NF { last = $0 }
    END {
      if (starts != 1 || ends != 1 || !ordered || last != "GZ_SHARD_INSTRUMENTATION_EXIT=" code) exit 1
      print code
    }
  ' "$1"
}

parent_phase_terminal() {
  [[ $# == 2 ]] || return 2
  local api=$1 receipts=$2 remote state footer
  remote=$(_parent_phase_remote "$api" "$receipts") || return 2
  if [[ "$api" == 29 ]]; then
    if [[ ! -e "$receipts/host-terminal.txt" ]]; then
      [[ -s "$receipts/host-launcher.pid" ]] || return 2
      return 1
    fi
    cmp -s "$receipts/host-terminal.txt" <(printf '0\n') || return 2
    footer=$(_parent_phase_footer "$receipts/instrumentation.txt") || return 2
    _parent_phase_code "$footer" || return 2
    return 0
  fi

  # A valid pending reply is distinct from an ADB failure or vanished guest directory.
  state=$(_parent_phase_adb 6 shell -T -n \
    "if [ -s '$remote/terminal.txt' ]; then printf 'terminal='; cat '$remote/terminal.txt'; elif [ -d '$remote' ] && [ ! -e '$remote/terminal.txt' ]; then printf 'pending\\n'; fi" \
    2>> "$receipts/terminal-probe.stderr.txt") || return 2
  state=${state//$'\r'/}
  case "$state" in
    pending) return 1 ;;
    terminal=*) _parent_phase_code "${state#terminal=}" || return 2 ;;
    *) return 2 ;;
  esac
}

_parent_phase_copy() {
  local remote=$1 output=$2 guest_hash= host_hash
  guest_hash=$(_parent_phase_adb 10 shell -T -n sha256sum "$remote" \
    2> "$output.hash.stderr.txt") || guest_hash=
  guest_hash=${guest_hash//$'\r'/}
  # Keep returned bytes even when the command or hash check fails.
  _parent_phase_adb 15 exec-out cat "$remote" > "$output" \
    2> "$output.transfer.stderr.txt" || return 1
  host_hash=$(sha256sum -- "$output") || return 1
  [[ "${guest_hash%% *}" == "${host_hash%% *}" ]]
}

# Bound the terminal wait and retain bounded transfer attempts for partial receipts.
parent_phase_collect() {
  [[ $# == 3 ]] || return 2
  local api=$1 receipts=$2 wait_seconds=$3 remote end poll_status stdout_status=1
  local stderr_status=1 terminal_status=1 footer= complete=false
  [[ "$wait_seconds" =~ ^[1-9][0-9]{0,8}$ ]] || return 2
  mkdir -- "$receipts/collect.claimed" || return 2
  end=$((SECONDS + wait_seconds))
  while true; do
    if parent_phase_terminal "$api" "$receipts"; then
      poll_status=0
      break
    else
      poll_status=$?
    fi
    if (( poll_status != 1 || SECONDS >= end )); then break; fi
    sleep 1
  done

  if remote=$(_parent_phase_remote "$api" "$receipts"); then
    if [[ "$api" == 35 ]]; then
      if _parent_phase_copy "$remote/instrumentation.txt" "$receipts/instrumentation.txt"; then
        stdout_status=0
      fi
      if _parent_phase_copy "$remote/terminal.txt" "$receipts/guest-terminal.txt"; then
        terminal_status=0
      fi
      _parent_phase_adb 8 exec-out cat "$remote/launcher.txt" > "$receipts/guest-launcher.txt" \
        2> "$receipts/guest-launcher.transfer.stderr.txt" || true
    elif [[ "$poll_status" == 0 && -f "$receipts/instrumentation.txt" ]]; then
      stdout_status=0
    fi
    if _parent_phase_copy "$remote/launcher.stderr.txt" "$receipts/launcher.stderr.txt"; then
      stderr_status=0
    fi
  fi

  if [[ -f "$receipts/instrumentation.txt" ]]; then
    footer=$(_parent_phase_footer "$receipts/instrumentation.txt") || footer=
  fi
  if _parent_phase_code "$footer"; then
    if [[ "$api" == 29 && "$poll_status" == 0 && "$stdout_status" == 0 ]]; then
      printf '%s\n' "$footer" > "$receipts/guest-terminal.txt" && terminal_status=0
    fi
    if [[ "$poll_status" == 0 && "$stdout_status" == 0 && "$stderr_status" == 0 && "$terminal_status" == 0 ]] &&
       cmp -s "$receipts/guest-terminal.txt" <(printf '%s\n' "$footer"); then
      complete=true
    fi
  fi
  printf 'terminal_poll=%s\nstdout_capture=%s\nstderr_capture=%s\nterminal_capture=%s\nguest_footer=%s\ncomplete=%s\n' \
    "$poll_status" "$stdout_status" "$stderr_status" "$terminal_status" "${footer:-unavailable}" "$complete" \
    > "$receipts/capture-status.txt" || return 2
  [[ "$complete" == true ]] || return 2
}
