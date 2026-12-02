#!/usr/bin/env bash
set -euo pipefail

package=com.google.android.settings.intelligence
receipt=pilot-receipts/api35-background-comparison.txt
guest=(adb shell)
[[ "$("${guest[@]}" getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
mkdir -p pilot-receipts

record_cpu() {
    printf '\n%s\n' "$1"
    "${guest[@]}" dumpsys -t 2 cpuinfo || true
}

package_state() {
    "${guest[@]}" dumpsys -t 2 package "$package" | tr -d '\r' |
        sed -nE '/^[[:blank:]]*User 0:/s/.*[[:blank:]]enabled=([0-4])([[:blank:]].*)?$/\1/p'
}

original_state="$(package_state)"
case "$original_state" in
    0) restore_command=default-state ;;
    1) restore_command=enable ;;
    *) printf 'Unexpected starting package state: %s\n' "$original_state" >&2; exit 1 ;;
esac

restore_package() {
    status=$?
    trap - EXIT
    {
        record_cpu 'Guest CPU after the mounted methods'
        if ! "${guest[@]}" pm "$restore_command" --user 0 "$package" ||
            [[ "$(package_state)" != "$original_state" ]]; then
            status=1
        fi
        printf 'Restored enabled state: %s\n' "$(package_state)"
    } >> "$receipt" 2>&1
    exit "$status"
}

{
    printf 'Guest Android 15 initial enabled state: %s\n' "$original_state"
    "${guest[@]}" cmd package list packages -e --user 0 "$package" | tr -d '\r' | grep -Fx "package:$package"
    record_cpu 'Guest CPU before isolating Settings Intelligence'
} > "$receipt" 2>&1

trap restore_package EXIT
{
    "${guest[@]}" pm disable-user --user 0 "$package"
    "${guest[@]}" cmd package list packages -d --user 0 "$package" | tr -d '\r' | grep -Fx "package:$package"
} >> "$receipt" 2>&1

bash .github/scripts/android-shard-runner.sh \
    --methods pilot-input/precheck-methods.csv \
    --receipts pilot-receipts \
    --with-recovery false \
    --apk pilot-input/app.apk \
    --test-apk pilot-input/test.apk
