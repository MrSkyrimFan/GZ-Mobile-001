#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: android-shard-runner.sh (--classes FILE | --methods FILE) --receipts DIR --with-recovery true|false --apk FILE --test-apk FILE [--durable-guest true|false]" >&2
}

fail() {
  echo "$*" >&2
  exit 1
}

classes_file=
methods_file=
receipts=
with_recovery=
apk=
test_apk=
durable_guest=false
runner_start=$SECONDS
# This check-only wrapper must never enter a class, list, recovery or generic budget.
[[ $# == 12 && "$1" == --methods && "$2" == pilot-input/precheck-methods.csv &&
   "$3" == --receipts && "$4" == pilot-receipts && "$5" == --with-recovery && "$6" == false &&
   "$7" == --durable-guest && "$8" == "${DURABLE_GUEST:-}" &&
   "$9" == --apk && "${10}" == pilot-input/app.apk &&
   "${11}" == --test-apk && "${12}" == pilot-input/test.apk ]] ||
  fail "Expected the exact ordinary S08 runner arguments."
while [[ $# -gt 0 ]]; do
  [[ $# -ge 2 ]] || { usage; exit 2; }
  case "$1" in
    --classes)
      [[ -z "$classes_file" && -z "$methods_file" && -n "$2" ]] || fail "Expected one nonempty selector option."
      classes_file=$2
      ;;
    --methods)
      [[ -z "$classes_file" && -z "$methods_file" && -n "$2" ]] || fail "Expected one nonempty selector option."
      methods_file=$2
      ;;
    --receipts) receipts=$2 ;;
    --with-recovery) with_recovery=$2 ;;
    --apk) apk=$2 ;;
    --test-apk) test_apk=$2 ;;
    --durable-guest) durable_guest=$2 ;;
    *) usage; exit 2 ;;
  esac
  shift 2
done
if [[ -z "$receipts" || ! -s "$apk" || ! -s "$test_apk" ||
      ( "$with_recovery" != true && "$with_recovery" != false ) ||
      ( "$durable_guest" != true && "$durable_guest" != false ) ]]; then
  usage
  exit 2
fi

selector_pattern='com\.greenezone\.gzphotoeditor(\.[A-Za-z_][A-Za-z0-9_]*)+'
if [[ -n "$classes_file" && -z "$methods_file" ]]; then
  selectors_file="$classes_file"
  selector_kind=classes
elif [[ -n "$methods_file" && -z "$classes_file" && "$with_recovery" == false ]]; then
  selectors_file="$methods_file"
  selector_kind=methods
  selector_pattern+='#([A-Za-z_][A-Za-z0-9_]*)'
else
  usage
  exit 2
fi

[[ -s "$selectors_file" ]] || fail "The instrumentation selector file is empty."
mapfile -t lines < "$selectors_file"
[[ ${#lines[@]} == 1 && -n "${lines[0]}" ]] || fail "Expected exactly one nonempty instrumentation selector CSV line."
selector_csv="${lines[0]}"
[[ "$selector_csv" != ,* && "$selector_csv" != *, && "$selector_csv" != *,,* ]] ||
  fail "Empty instrumentation selector entries are not allowed."
IFS=, read -r -a selectors <<< "$selector_csv"
for selector in "${selectors[@]}"; do
  [[ "$selector" =~ ^${selector_pattern}$ ]] || fail "Invalid instrumentation selector: $selector"
done
# The sole permitted record is an ASCII singleton with one LF. Check the exact
# bytes too, since Bash discards NUL while reading a selector.
placement_method="com.greenezone.gzphotoeditor.AndroidCollagePlacementCommandTest#nativeRightMovesOnlyTheSelectedPlacementThroughHistoryNamedReopenAndPng"
[[ "$selector_kind" == methods && "${#selectors[@]}" == 1 &&
   "$selector_csv" == "${METHOD:-}" && "$with_recovery" == false &&
   -z "${GZ_RUN_PHOTO_RECOVERY:-}" &&
   "$selector_csv" == "$placement_method" && "${GITHUB_REF:-}" == "refs/heads/codex/gz-s08-placement-first-fault-check" ]] ||
  fail "Expected this branch's single S08 method without recovery."
cmp -s -- "$selectors_file" <(printf '%s\n' "$selector_csv") || fail "S08 method file differs."
[[ ( "${GZ_SHARD_API:-}" == 29 && "$durable_guest" == false && "${GZ_CI_HEAP_MIB:-}" == 256 ) ||
   ( "${GZ_SHARD_API:-}" == 35 && "$durable_guest" == true && -z "${GZ_CI_HEAP_MIB:-}" ) ]] ||
  fail "Unsupported S08 API, heap request or capture mode."

# The S08 Collage placement check uses the 22-minute host shell, never the general shard deadline.
# Keep 120s for outer cleanup, plus 90s for capture and shutdown. The concurrent
# stdout/tee pair takes at most 20s, then stderr 12s, launcher/tail/terminal 30s.
receipt_22=false
receipt_complete=true
receipt_pending=false
capture_timeout=(timeout)
capture_tee=(tee)
if [[ "$durable_guest" == true ]]; then
  receipt_22=true
  receipt_complete=false
  capture_deadline=$((runner_start + 22 * 60 - 120))
  durable_deadline=$((capture_deadline - 90))
  capture_timeout+=(--kill-after=2s)
  capture_tee=(timeout --kill-after=2s 18s tee)
fi

mkdir -p -- "$receipts"
printf '%s\n' "$selector_csv" > "$receipts/$selector_kind.csv"
script_dir="$(dirname -- "${BASH_SOURCE[0]}")"
sdk_tools="${ANDROID_HOME:?ANDROID_HOME must identify the installed SDK}/build-tools/36.0.0"

"$sdk_tools/apksigner" verify --verbose --print-certs "$apk" > "$receipts/app-signature.txt" 2>&1
"$sdk_tools/apksigner" verify --verbose --print-certs "$test_apk" > "$receipts/test-signature.txt" 2>&1
sha256sum -- "$apk" "$test_apk" | tee "$receipts/apks.sha256"
app_id="$("$sdk_tools/aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$sdk_tools/aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$app_id" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app_id.test" ]] ||
  fail "APK package identities do not match the phone test app and its instrumentation."
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
printf '%s\n' "$app_id" "$test_id" "$runner" > "$receipts/packages.txt"

export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
# The canonical Android 10 guest setup is explicitly bound to this runner's emulator.
[[ "$ANDROID_SERIAL" == emulator-5554 ]] || fail "Expected the CI emulator at emulator-5554."
guest_prop() {
  timeout 15s adb shell getprop "$1" | tr -d '\r'
}
[[ "$(guest_prop ro.kernel.qemu)" == 1 ]] || fail "The shard runner requires the CI emulator."
api="$(guest_prop ro.build.version.sdk)"
printf '%s\n' "$api" > "$receipts/api-level.txt"
if [[ "$durable_guest" == true && ( "$api" != 35 || "$with_recovery" != false ) ]]; then
  fail "Durable guest capture requires an ordinary-only API35 shard."
fi
if [[ -n "${GZ_SHARD_API:-}" ]]; then
  [[ "$api" == "$GZ_SHARD_API" ]] || fail "Expected API $GZ_SHARD_API, emulator reported $api."
fi
direct_29=false
if [[ "$api" == 29 && "$durable_guest" == false ]]; then
  direct_29=true
  direct_deadline=$((runner_start + 22 * 60 - 120))
fi
[[ ( "$api" == 29 && "$direct_29" == true && "$receipt_22" == false ) ||
   ( "$api" == 35 && "$direct_29" == false && "$receipt_22" == true ) ]] ||
  fail "No S08 capture budget for this tier."
case "$api" in
  29)
    GZ_CI_HEAP_MIB=256 bash "$script_dir/android-test-with-receipts.sh" --pilot-guest-only \
      2>&1 | tee "$receipts/guest-setup.txt"
    expected_heap=256m
    ;;
  35) expected_heap=192m ;;
  *) fail "Unsupported shard API: $api" ;;
esac
[[ "$(guest_prop ro.build.version.sdk)" == "$api" ]] || fail "Guest API changed during setup."
heap="$(guest_prop dalvik.vm.heapgrowthlimit)"
printf '%s\n' "$heap" | tee "$receipts/heap.txt"
[[ "$heap" == "$expected_heap" ]] || fail "Expected API $api heap growth limit $expected_heap, got $heap."

# A fresh guest needs no initial reset. MediaProvider can process the data-cleared
# broadcast after instrumentation starts and orphan media created by early tests.
{
  current_user="$(timeout 15s adb shell cmd activity get-current-user | tr -d '\r')" ||
    fail "Could not determine the emulator user before APK installation."
  [[ "$current_user" =~ ^[0-9]+$ ]] || fail "The emulator did not report a numeric current user."
  printf 'preinstall package query: pm list packages -u --user %s\n' "$current_user"
  package_inventory="$(timeout 15s adb shell pm list packages -u --user "$current_user" | tr -d '\r')" ||
    fail "Could not verify fresh emulator packages before installation."
  grep -Fxq 'package:android' <<< "$package_inventory" ||
    fail "The preinstall package inventory is missing the Android platform package."
  fresh=true
  for package_id in "$app_id" "$test_id"; do
    if grep -Fxq "package:$package_id" <<< "$package_inventory"; then
      printf '%s: present\n' "$package_id"
      fresh=false
    else
      printf '%s: absent\n' "$package_id"
    fi
  done
  [[ "$fresh" == true ]] || fail "Both APK packages must be absent before installing on the shard emulator."
} 2>&1 | tee "$receipts/preinstall-package-absence.txt"

verify_install_result() {
  python3 -I -B -c 'import re, sys
from pathlib import Path
out, err = map(Path, sys.argv[1:])
valid = (out.is_file() and err.is_file() and not out.is_symlink() and not err.is_symlink()
         and out.stat().st_size <= 64 and err.stat().st_size == 0 and err.read_bytes() == b""
         and re.fullmatch(rb"Performing Streamed Install\r?\nSuccess(?:\r?\n)?", out.read_bytes()))
sys.exit(0 if valid else 1)' "$receipts/$1-install.txt" "$receipts/$1-install.stderr.txt" ||
    fail "Missing or contradictory install acknowledgment for $1."
}
adb install "$apk" 2> "$receipts/app-install.stderr.txt" | tee "$receipts/app-install.txt"
verify_install_result app
adb install "$test_apk" 2> "$receipts/test-install.stderr.txt" | tee "$receipts/test-install.txt"
verify_install_result test
if [[ "$api" == "29" ]]; then
  # Complete the stock verify filter for the exact installed packages before UI timing starts.
  for installed_package in "$test_id" "$app_id"; do
    if [[ "$direct_29" == true ]]; then
      role=test
      if [[ "$installed_package" == "$app_id" ]]; then role=app; fi
      printf 'verify %s started\n' "$role" >> "$receipts/direct-verification.txt"
      # A single acknowledgment only. Keep both exits even if the command timed out.
      set +e
      timeout --kill-after=2s 180s adb shell cmd package compile -m verify "$installed_package" 2>&1 |
        python3 -B -c 'import sys; sys.exit(0 if sys.stdin.buffer.read(1025) in (b"Success", b"Success\n", b"Success\r\n") else 1)'
      dex_status=("${PIPESTATUS[@]}")
      set -e
      printf 'verify %s command=%s acknowledgment=%s\n' "$role" "${dex_status[0]}" "${dex_status[1]}" >> "$receipts/direct-verification.txt"
      [[ "${dex_status[0]}" == 0 && "${dex_status[1]}" == 0 ]] || fail "API29 verifier failed at $role."
      result=Success
    else
      result="$(timeout 180s adb shell cmd package compile -m verify "$installed_package" | tr -d '\r')"
    fi
    printf 'Package verifier %s: %s\n' "$installed_package" "$result" | tee -a "$receipts/pre-instrumentation-dex-verification.txt"
    grep -Fxq Success <<< "$result" || fail "Package DEX verification was not acknowledged: $installed_package"
  done
fi
if [[ "$api" == "35" ]]; then
  # Check each raw command and exit separately. The preinstall group ran in a tee pipeline.
  python3 -I -B -c 'import re, subprocess, sys
from pathlib import Path

before, app, test, runner = sys.argv[1:]
def require(ok, step):
    if not ok:
        raise SystemExit("API35 launch readiness refused at " + step)

require(app == "com.greenezone.gzphotoeditor.phonetest.v29" and test == app + ".test" and
        runner == test + "/androidx.test.runner.AndroidJUnitRunner", "package identities")
pre = Path(before)
require(pre.is_file() and not pre.is_symlink() and pre.stat().st_size <= 512, "preinstall receipt")
user_match = re.fullmatch(rb"preinstall package query: pm list packages -u --user (0|[1-9][0-9]{0,9})\n" +
                          re.escape((app + ": absent\n" + test + ": absent\n").encode("ascii")), pre.read_bytes())
require(user_match and int(user_match[1]) <= 2147483647, "preinstall user and both absences")
user = user_match[1].decode("ascii")
# Android 15 lists instrumentation for SYSTEM, including known packages.
require(user == "0", "instrumentation lookup requires system user")

def response(step, *args):
    waiting = step == "device wait"
    result = subprocess.run(["timeout", "30s" if waiting else "15s", "adb", *args],
                            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if result.returncode:
        print("API35 launch readiness failed at", step, "exit", result.returncode, file=sys.stderr)
        raise SystemExit(result.returncode if result.returncode > 0 else 128 - result.returncode)
    require(not result.stderr, step + " stderr")
    if waiting:
        require(not result.stdout, step + " output")
        return
    line = re.fullmatch(rb"([ -~]+)\r?\n", result.stdout)
    require(line, step + " single response")
    return line[1].decode("ascii")

response("device wait", "wait-for-device")
require(response("device state", "get-state") == "device", "device state")
require(response("boot", "shell", "-T", "getprop", "sys.boot_completed") == "1", "boot")
paths = set()
# Android 15 stock path. Two padded URL-safe 16-byte tokens and one base APK.
token = r"[-A-Za-z0-9_]{21}[AQgw]=="
for label, package in (("app", app), ("test", test)):
    path = response(label, "shell", "-T", "pm", "path", "--user", user, package)
    require(re.fullmatch(r"package:/data/app/~~" + token + "/" + re.escape(package) +
                         "-" + token + r"/base\.apk", path) and path not in paths, label + " package path")
    paths.add(path)
    print(path, flush=True)
current = response("current user", "shell", "-T", "cmd", "activity", "get-current-user")
require(current == user, "current user")
print(current, flush=True)
entry = response("instrumentation", "shell", "-T", "pm", "list", "instrumentation", app)
require(entry == "instrumentation:" + runner + " (target=" + app + ")", "registered component and target")
print(entry, flush=True)' "$receipts/preinstall-package-absence.txt" "$app_id" "$test_id" "$runner" \
    2>&1 | tee "$receipts/launch-readiness.txt"
  # The stock launcher can report boot complete while its ANR dialog owns input focus.
  verify_stock_home() {
    # Downstream needs 64+15+35+35 seconds and strictly more than 594 for dispatch.
    # Leave five extra seconds and two ticks for boundary rounding. Never extend the host clock.
    local entry=$((durable_deadline - SECONDS)) cap status left
    cap=$((entry - 750))
    if (( cap > 120 )); then cap=120; fi
    (( entry <= 1110 && cap > 0 )) || fail "Insufficient API35 Home budget."
    timeout --kill-after=1s "${cap}s" python3 -I -B - "$entry" "$cap" <<'GZ_HOME'
import re
import subprocess
import sys
import time

start_ns = time.monotonic_ns()
entry, cap = map(int, sys.argv[1:])
def need(ok, reason):
    if not ok:
        raise SystemExit(reason)

written = 0
def receipt(text):
    global written
    written += len(text) + 1
    need(written + 64 <= 4_194_304, "Oversized Home transcript")
    print(text, flush=True)

launcher = "com.google.android.apps.nexuslauncher"
nexus = launcher + "/.NexusLauncherActivity"
launchers = (nexus, launcher + "/" + launcher + ".NexusLauncherActivity")
transient = ("com.android.settings/.FallbackHome", "com.google.android.googlesdksetup/.DefaultActivity")
anr = "Application Not Responding: " + launcher
home_args = ("-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
shell_args = ("shell", "-T")
home_limits = {"resolve": 7, "displays": 4, "events": 4, "stop-user": 4, "stop": 5,
               "start-user": 4, "start": 8, "admit-user": 4}
def home_reserve_ms(role):
    # Each adb timeout also permits one second of kill grace.
    repair = ("events", "stop-user", "stop", "start-user", "start")
    if role not in repair:
        return (home_limits[role] + 1) * 1000
    # Budget the remaining repair, two full wait/resolve/focus samples and admission.
    suffix = repair[repair.index(role):] + ("resolve", "displays") * 2 + ("admit-user",)
    return (2 + sum(home_limits[item] + 1 for item in suffix)) * 1000

# Android 15 r1 DisplayContent.dump prints a prefixed header but a literal two-space focus.
header = re.compile(rb"( *)Display: mDisplayId=(0|[1-9][0-9]{0,9})(?: \(organized\))?")
field = re.compile(rb"  mCurrentFocus=(.+)")
window = re.compile(r"Window\{(?:0|[1-9a-f][0-9a-f]{0,7}) u0 ([ -~]+)\}")
def home_rows(raw):
    need(raw.endswith(b"\n") and b"\r" not in raw.replace(b"\r\n", b"\n") and b"\0" not in raw,
         "Malformed Home response")
    return raw.replace(b"\r\n", b"\n")[:-1].split(b"\n")

def home_focus(raw):
    seen = {}
    display = None
    for line in home_rows(raw):
        title = header.fullmatch(line)
        if title:
            display = title[2]
            need(display not in seen, "Repeated display")
            seen[display] = None
        else:
            match = field.fullmatch(line)
            need(match and display is not None and seen[display] is None and
                 b"mcurrentfocus" not in match[1].lower() and b"mdisplayid" not in match[1].lower(),
                 "Stray, malformed or repeated focus row")
            seen[display] = match[1]
    need(seen.get(b"0") and all(seen.values()), "Missing display focus")
    focus = seen[b"0"].decode("ascii")
    parsed = window.fullmatch(focus)
    need(parsed and parsed[1] in (*launchers, *transient, anr), "Unexpected API35 focused window")
    return focus, parsed[1]

def home_sequence(command, receipt, wait):
    previous = None
    restarted = False
    for count in range(1, 7):
        def call(role, *args):
            return command(count, role, (*shell_args, *args))
        def system_user(step):
            need(home_rows(call(step, "cmd", "activity", "get-current-user")) == [b"0"],
                 "Current user is not 0")
        resolved = home_rows(call("resolve", "cmd", "package", "resolve-activity",
                                  "--components", "--user", "0", *home_args))
        need(len(resolved) == 1 and resolved[0].decode("ascii") in (nexus, *transient),
             "Unexpected API35 Home resolution")
        component = resolved[0].decode("ascii")
        receipt("Resolved Home: " + component)
        focus, title = home_focus(call("displays", "dumpsys", "-t", "2", "window", "displays"))
        receipt(f"Home focus sample {count}: {focus}")
        if title == anr:
            need(component == nexus and not restarted, "Unmatched or repeated launcher ANR")
            need(count <= 4, "Too few remaining Home samples for launcher recovery")
            restarted = True
            previous = None
            receipt("Recovering the stock launcher ANR before instrumentation.")
            command(count, "events", ("logcat", "-d", "-b", "events", "-v", "threadtime", "-s", "am_anr"))
            system_user("stop-user")
            need(not call("stop", "am", "force-stop", "--user", "0", launcher), "Unexpected stop output")
            system_user("start-user")
            started = call("start", "am", "start", "-W", "--user", "0", *home_args, "-n", nexus)
            rows = home_rows(started)
            intent = ("Starting: Intent { act=android.intent.action.MAIN "
                      "cat=[android.intent.category.HOME] cmp=" + nexus + " }").encode("ascii")
            need(len(rows) in (6, 7) and rows[:2] == [intent, b"Status: ok"] and
                 rows[2] in (b"LaunchState: COLD", b"LaunchState: WARM", b"LaunchState: HOT") and
                 rows[3] == b"Activity: " + nexus.encode("ascii") and
                 (len(rows) == 6 or re.fullmatch(rb"TotalTime: (0|[1-9][0-9]{0,18})", rows[4])) and
                 re.fullmatch(rb"WaitTime: (0|[1-9][0-9]{0,18})", rows[-2]) and rows[-1] == b"Complete" and
                 all(int(row.split()[-1]) <= 9223372036854775807 for row in rows[4:-1]),
                 "Missing or contradictory Home launch acknowledgment")
        elif component == nexus and title in launchers:
            if previous == focus:
                system_user("admit-user")
                return count, restarted
            previous = focus
        else:
            previous = None
        if count < 6:
            wait()
    raise SystemExit("The API 35 emulator did not reach stable stock Home input focus before instrumentation.")

def elapsed():
    return (time.monotonic_ns() - start_ns) // 1_000_000

def room(ms):
    now = elapsed()
    need(now + ms < cap * 1000, "Insufficient API35 Home command budget")
    return now

def encode(raw):
    return raw.hex() or "-"

def command(sample, role, args):
    limit = home_limits[role]
    argv = ["timeout", "--foreground", "--kill-after=1s", f"{limit}s", "adb", *args]
    before = room(home_reserve_ms(role))
    response = subprocess.run(argv, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    after = elapsed()
    status = response.returncode
    raw = response.stdout
    if role == "displays":
        # Keep every relevant physical line, including malformed boundaries, in original order.
        # Do not publish the rest of the unrelated display dump.
        candidates = [row for row in raw.splitlines(keepends=True) if
                      re.search(rb"(?i)mcurrentfocus|\bdisplay\s*:|\bdisplay\b.*\bmdisplayid\b", row)]
        raw = b"".join(candidates)
    elif role == "events":
        raw = b"".join([row for row in raw.splitlines(keepends=True) if launcher.encode() in row][-8:])
    receipt(f"Home cmd {sample} {role} {before} {after} {status} {encode(raw)} {encode(response.stderr)}")
    if status:
        raise SystemExit(status if status > 0 else 128 - status)
    need(not response.stderr and before <= after < before + limit * 1000 and after < cap * 1000,
         "Late or ambiguous Home command: " + role)
    if role == "displays":
        home_rows(response.stdout)
    return raw

def wait():
    room(1000)
    time.sleep(1)

need(0 < cap == min(120, entry - 750) and entry <= 1110, "Invalid Home clock")
receipt(f"Home start left={entry} cap={cap}")
count, restarted = home_sequence(command, receipt, wait)
room(0)
receipt("Stock Home input focus verified. Launcher restarted: " + str(restarted).lower())
GZ_HOME
    status=$?
    (( status == 0 )) || return "$status"
    left=$((durable_deadline - SECONDS))
    (( left > 748 && left <= entry && entry - left <= cap )) || fail "Late API35 Home return."
    printf 'Home exit left=%s\n' "$left"
  }
  verify_stock_home 2>&1 | tee "$receipts/home-readiness.txt"
  (( durable_deadline - SECONDS > 748 )) || fail "Insufficient API35 budget after Home receipt."
  # Prove the same non-PTY shell and ActivityManager route after launcher startup.
  installed_user="$(sed -nE 's/^preinstall package query: pm list packages -u --user ([0-9]+)$/\1/p' \
    "$receipts/preinstall-package-absence.txt")"
  [[ "$installed_user" =~ ^[0-9]+$ ]] || fail "The preinstall receipt has no unique numeric active user."
  {
    for sample in 1 2 3; do
      shell_witness="$(timeout 10s adb shell -T echo gz-shell-ready | tr -d '\r')"
      shell_user="$(timeout 10s adb shell -T cmd activity get-current-user | tr -d '\r')"
      [[ "$shell_witness" == gz-shell-ready && "$shell_user" == "$installed_user" ]] ||
        fail "The non-PTY shell or ActivityManager state changed before instrumentation."
      printf 'Non-PTY shell and ActivityManager sample %s: user %s\n' "$sample" "$shell_user"
      if [[ "$sample" != 3 ]]; then sleep 2; fi
    done
  } 2>&1 | tee "$receipts/ordinary-shell-readiness.txt"
  legacy_witness="$(timeout 15s adb shell -T -x -n \
    'printf "GZ_SHARD_PROBE\n"; cmd activity get-current-user; printf "GZ_SHARD_PROBE_EXIT=%s\n" "$?"; exit 37' |
    tr -d '\r')"
  printf '%s\n' "$legacy_witness" | tee "$receipts/ordinary-legacy-shell-readiness.txt"
  expected_legacy="$(printf 'GZ_SHARD_PROBE\n%s\nGZ_SHARD_PROBE_EXIT=0' "$installed_user")"
  [[ "$legacy_witness" == "$expected_legacy" ]] || fail "The no-PTY legacy shell did not prove guest ActivityManager readiness."
fi
if [[ "$direct_29" == true ]]; then
  # End logging before the outer reserve, including kill grace and clock rounding.
  log_seconds=$((direct_deadline - SECONDS - 10))
  if (( log_seconds < 608 )); then
    printf 'not-started reason=logging-budget\n' > "$receipts/direct-timing.txt"
    fail "No capture budget before API29 logging."
  fi
  timeout --kill-after=2s "${log_seconds}s" adb logcat -v threadtime \
    > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
elif [[ "$receipt_22" == true ]]; then
  # Bound the background logger even when normal termination is ignored.
  log_seconds=$((capture_deadline - SECONDS - 15))
  (( log_seconds > 0 )) || fail "Host capture window exhausted before logging."
  timeout --kill-after=2s "${log_seconds}s" adb logcat -v threadtime \
    > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
else
  adb logcat -v threadtime > "$receipts/ordinary.logcat.txt" 2> "$receipts/ordinary.logcat.stderr.txt" &
fi
logcat_pid=$!
stop_logcat() {
  if [[ -n "$logcat_pid" ]]; then
    kill "$logcat_pid" 2>/dev/null || true
    wait "$logcat_pid" 2>/dev/null || true
    logcat_pid=
  fi
}
guest_selectors=
cleanup_ordinary() {
  stop_logcat
  if [[ -n "$guest_selectors" && "$receipt_pending" == false ]]; then
    "${capture_timeout[@]}" 8s adb shell -T rm -f "$guest_selectors" >/dev/null 2>&1 || true
  fi
}
trap cleanup_ordinary EXIT

# The ADB shell request has a transport length limit even when ActivityManager
# can handle all selectors. Keep long lists out of the shell service request.
if (( ${#selector_csv} > 3500 )) || [[ "$durable_guest" == true ]]; then
  candidate_selectors="$(timeout 10s adb shell -T mktemp /data/local/tmp/gz-shard-selectors.XXXXXXXX | tr -d '\r')"
  [[ "$candidate_selectors" =~ ^/data/local/tmp/gz-shard-selectors\.[A-Za-z0-9]{8}$ ]] ||
    fail "Could not create the guest instrumentation selector file."
  guest_selectors="$candidate_selectors"
  timeout 15s adb push "$receipts/$selector_kind.csv" "$guest_selectors" > "$receipts/ordinary.selector-transfer.txt"
  host_digest="$(sha256sum -- "$receipts/$selector_kind.csv" | awk '{print $1}')"
  guest_digest="$(timeout 10s adb shell -T sha256sum "$guest_selectors" | awk '{print $1}')"
  [[ "$guest_digest" == "$host_digest" ]] || fail "The guest instrumentation selector file differs from its receipt."
  printf 'selector SHA-256: %s\n' "$guest_digest" >> "$receipts/ordinary.selector-transfer.txt"
  instrument_command="selectors=\$(cat '$guest_selectors') && test -n \"\$selectors\" && am instrument -w -r -e class \"\$selectors\" '$runner'"
else
  instrument_command="am instrument -w -r -e class '$selector_csv' '$runner'"
fi

capture_durable_ordinary() {
  local remote dispatch_status=0 stderr_status=0 terminal_status=1
  pipeline_status=(1 1)
  : > "$receipts/ordinary.instrumentation.txt"
  : > "$receipts/ordinary.launch.stderr.txt"
  remote="$(timeout 10s adb shell -T -n mktemp -d /data/local/tmp/gz-shard-run.XXXXXXXX | tr -d '\r')" || return 1
  [[ "$remote" =~ ^/data/local/tmp/gz-shard-run\.[A-Za-z0-9]{8}$ ]] || return 1
  timeout 10s adb shell -T -n "command -v setsid && command -v am" \
    > "$receipts/guest-launch-readiness.txt" 2>&1 || return 1

  cat > "$receipts/guest-instrumentation.sh" <<'GUEST'
#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
result=1
{
  printf 'GZ_SHARD_INSTRUMENTATION_START\n'
  if selectors=$(cat "$1") && [ -n "$selectors" ]; then
    /system/bin/am instrument -w -r -e class "$selectors" "$2"
    result=$?
  else
    echo 'Could not read the assigned instrumentation selectors.' >&2
  fi
  printf '\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\n' "$result"
} > "$folder/ordinary.instrumentation.txt" 2> "$folder/ordinary.launch.stderr.txt"
printf '%s\n' "$result" > "$folder/terminal.partial" && mv "$folder/terminal.partial" "$folder/terminal.txt"
GUEST
  timeout 15s adb push "$receipts/guest-instrumentation.sh" "$remote/instrument.sh" \
    > "$receipts/guest-script-push.txt" 2>&1 || return 1

  local observed=0 probe_exit=none attempts=0 left probe_limit delay
  local budget_ok=1 dispatch_saved=1 status_saved=1 launcher_status=0 tail_status=0
  if [[ "$receipt_22" == true ]]; then
    # 10s dispatch plus 2s kill grace, 570s for the method and 12s for
    # a poll cycle (6s probe, 2s kill grace and 4s sleep).
    left=$((durable_deadline - SECONDS))
    if (( left <= 12 + 570 + 12 )); then
      printf 'dispatch=not-started remaining=%d reason=budget\n' "$left" > "$receipts/guest-capture-timing.txt"
      return 1
    fi
    receipt_pending=true
  fi
  # Dispatch once. An ambiguous transport result cannot authorize a second invocation.
  "${capture_timeout[@]}" 10s adb shell -T -n \
    "setsid /system/bin/sh '$remote/instrument.sh' '$guest_selectors' '$runner' </dev/null >'$remote/launcher.txt' 2>&1 &" \
    > "$receipts/guest-dispatch.txt" 2>&1 || dispatch_status=$?
  printf '%s\n' "$dispatch_status" > "$receipts/guest-dispatch.exit-code.txt" || dispatch_saved=0

  if [[ "$receipt_22" == true ]]; then
    if (( durable_deadline - SECONDS <= 570 + 12 )); then budget_ok=0; fi
    # After any dispatch, including a transport error, collect each stream once.
    # A terminal retrieved after expiry cannot make an expired poll successful.
    while (( SECONDS < durable_deadline )); do
      left=$((durable_deadline - SECONDS))
      if (( left <= 2 )); then break; fi
      probe_limit=$((left - 2))
      if (( probe_limit > 6 )); then probe_limit=6; fi
      attempts=$((attempts + 1))
      probe_exit=0
      timeout --kill-after=2s "${probe_limit}s" adb shell -T -n "test -s '$remote/terminal.txt'" \
        >/dev/null 2>&1 || probe_exit=$?
      if (( probe_exit == 0 )); then
        if (( SECONDS < durable_deadline )); then observed=1; fi
        break
      fi
      delay=$((durable_deadline - SECONDS - 2))
      if (( delay <= 0 )); then break; fi
      if (( delay > 4 )); then delay=4; fi
      sleep "$delay"
    done
  else
    while ((SECONDS < durable_deadline)); do
      if timeout 6s adb shell -T -n "test -s '$remote/terminal.txt'" >/dev/null 2>&1; then
        break
      fi
      sleep 4
    done
  fi

  "${capture_timeout[@]}" 15s adb exec-out cat "$remote/ordinary.instrumentation.txt" \
    2> "$receipts/guest-stdout-retrieval.stderr.txt" | "${capture_tee[@]}" "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
  "${capture_timeout[@]}" 10s adb exec-out cat "$remote/ordinary.launch.stderr.txt" \
    > "$receipts/ordinary.launch.stderr.txt" 2> "$receipts/guest-stderr-retrieval.stderr.txt" || stderr_status=$?
  "${capture_timeout[@]}" 8s adb exec-out cat "$remote/launcher.txt" > "$receipts/guest-launcher.txt" 2>&1 || launcher_status=$?
  "${capture_timeout[@]}" 8s adb logcat -d -b main -b system -b crash -v threadtime -t 1500 \
    > "$receipts/ordinary.logcat-tail.txt" 2> "$receipts/ordinary.logcat-tail.stderr.txt" || tail_status=$?

  if "${capture_timeout[@]}" 8s adb exec-out cat "$remote/terminal.txt" \
      > "$receipts/guest-terminal.txt" 2> "$receipts/guest-terminal-retrieval.stderr.txt" &&
      cmp -s "$receipts/guest-terminal.txt" <(printf '0\n'); then
    terminal_status=0
  fi
  printf 'stdout_adb=%s\nstdout_tee=%s\nstderr_adb=%s\nterminal_zero=%s\n' \
    "${pipeline_status[0]}" "${pipeline_status[1]}" "$stderr_status" "$terminal_status" \
    > "$receipts/guest-capture-status.txt" || status_saved=0
  if [[ "$receipt_22" == true ]]; then
    if (( observed == 1 && terminal_status == 0 )); then receipt_pending=false; fi
    left=$((capture_deadline - SECONDS))
    if printf 'dispatch=%s budget_ok=%d polls=%d probe=%s observed_in_time=%d capture_left=%d launcher=%d tail=%d\n' \
         "$dispatch_status" "$budget_ok" "$attempts" "$probe_exit" "$observed" "$left" "$launcher_status" "$tail_status" \
         > "$receipts/guest-capture-timing.txt" &&
       (( dispatch_saved && status_saved && budget_ok && observed &&
          dispatch_status == 0 && terminal_status == 0 && stderr_status == 0 &&
          pipeline_status[0] == 0 && pipeline_status[1] == 0 &&
          SECONDS < capture_deadline )); then
      receipt_complete=true
    fi
  fi
  if [[ "$stderr_status" != 0 || "$terminal_status" != 0 ]]; then pipeline_status[1]=1; fi
}

# AndroidJUnitRunner can exit normally even when a testcase is red. Preserve
# the raw Android protocol and independently retain the adb and capture codes.
set +e
if [[ "$durable_guest" == true ]]; then
  capture_durable_ordinary || true
elif [[ "$api" == "35" ]]; then
  # The SDK legacy protocol keeps one stream. The guest markers preserve
  # actual launch and command status independently of the host ADB exit.
  adb shell -T -x -n \
    "printf 'GZ_SHARD_INSTRUMENTATION_START\\n'; $instrument_command; status=\$?; printf '\\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\\n' \"\$status\"" \
    2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
elif [[ -n "$guest_selectors" ]]; then
  adb shell -T "$instrument_command" \
    2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
elif [[ "$direct_29" == true ]]; then
  # A single short direct method. Keep 570s plus 25s for transport, 5s more for
  # the parallel tee and 2s kill grace. Leave 16s for clock rounding and logging.
  direct_left=$((direct_deadline - SECONDS))
  if (( direct_left < 618 || direct_left > 1200 )); then
    printf 'not-started reason=dispatch-budget left=%d\n' "$direct_left" > "$receipts/direct-timing.txt"
    fail "No direct API29 transport budget."
  fi
  timeout --kill-after=2s 595s adb shell am instrument -w -r -e class "$selector_csv" "$runner" \
    2> "$receipts/ordinary.launch.stderr.txt" |
    timeout --kill-after=2s 600s tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
  direct_after=$((direct_deadline - SECONDS))
else
  adb shell am instrument -w -r -e class "$selector_csv" "$runner" \
    2> "$receipts/ordinary.launch.stderr.txt" | tee "$receipts/ordinary.instrumentation.txt"
  pipeline_status=("${PIPESTATUS[@]}")
fi
set -e
stop_logcat
if [[ "$direct_29" == true ]]; then
  # The API29 guest proof file is a compatibility placeholder, not a second exit.
  direct_done=$((direct_deadline - SECONDS))
  if (( direct_after <= 0 || direct_done <= 0 || direct_done > direct_after ||
        direct_after > direct_left || direct_left - direct_after > 600 )); then
    receipt_complete=false
  fi
  printf 'direct left=%d after=%d done=%d transport=%s capture=%s timely=%s\n' \
    "$direct_left" "$direct_after" "$direct_done" "${pipeline_status[0]}" "${pipeline_status[1]}" \
    "$receipt_complete" > "$receipts/direct-timing.txt" || receipt_complete=false
fi
if [[ "$receipt_22" == true ]] && (( SECONDS >= capture_deadline )); then
  receipt_complete=false
  printf 'capture-expired\n' >> "$receipts/guest-capture-timing.txt"
fi
adb_status="${pipeline_status[0]}"
capture_status="${pipeline_status[1]}"
printf '%s\n' "$adb_status" > "$receipts/ordinary.exit-code.txt"
printf '%s\n' "$capture_status" > "$receipts/ordinary.capture-exit-code.txt"
ordinary_status=1
guest_status=0
if [[ "$api" == "35" ]]; then
  guest_status=1
  if awk '
    { sub(/\r$/, "") }
    /^GZ_SHARD_INSTRUMENTATION_START$/ { started++ }
    /^GZ_SHARD_INSTRUMENTATION_EXIT=/ { finished++; if ($0 == "GZ_SHARD_INSTRUMENTATION_EXIT=0") success++ }
    END { exit !(started == 1 && finished == 1 && success == 1) }
  ' "$receipts/ordinary.instrumentation.txt"; then
    guest_status=0
  fi
fi
printf '%s\n' "$guest_status" > "$receipts/ordinary.guest-exit-proof.txt"
if [[ "$adb_status" == 0 && "$capture_status" == 0 && "$guest_status" == 0 &&
      "$receipt_complete" == true ]] &&
   awk '
     { sub(/\r$/, "") }
     /^OK \([1-9][0-9]* tests?\)$/ { passed = 1 }
     /^INSTRUMENTATION_CODE: -1$/ { finished = 1 }
     END { exit !(passed && finished) }
   ' "$receipts/ordinary.instrumentation.txt"; then
  ordinary_status=0
fi

# A red ordinary run must not discard independent recovery. Keep the installed
# APKs and clear ordinary test state before the U1 seed.
recovery_status=not-requested
if [[ "$with_recovery" == true ]]; then
  if ! adb shell pm clear "$app_id" 2>&1 | tr -d '\r' | tee "$receipts/recovery.pre-u1-clear.txt" ||
      ! grep -Fxq Success "$receipts/recovery.pre-u1-clear.txt"; then
    echo "U1 recovery did not start: could not clear the app after ordinary instrumentation." |
      tee -a "$receipts/recovery.pre-u1-clear.txt" >&2
    recovery_status=1
  elif bash "$script_dir/android-process-recovery.sh" "$app_id" "$test_id" "$receipts/recovery" \
      2>&1 | tee "$receipts/recovery.console.txt"; then
    recovery_status=0
  else
    recovery_status=1
  fi
fi

run_photo_recovery() {
  local case='com.greenezone.gzphotoeditor.AndroidGifProjectRecoveryTest#editablePhotoSequenceResumesRealNamedTimelineWithoutRestoringChangedSource'
  local dir="$receipts/gif-photo-recovery"
  local seed host resume resume_seed
  mkdir -p "$dir" || return 1
  adb shell pm clear "$app_id" | tr -d '\r' | tee "$dir/pre-seed-clear.txt" || return 1
  grep -Fxq Success "$dir/pre-seed-clear.txt" || return 1

  timeout 720s adb shell am instrument -w -r -e class "$case" -e gzGifRootPhase seed "$runner" |
    tr -d '\r' | tee "$dir/seed.instrumentation.txt" || return 1
  grep -Fxq 'OK (1 test)' "$dir/seed.instrumentation.txt" || return 1
  grep -Fxq 'INSTRUMENTATION_CODE: -1' "$dir/seed.instrumentation.txt" || return 1

  adb shell am force-stop "$test_id" || return 1
  adb shell am start -W -f 0x10008000 -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" |
    tr -d '\r' | tee "$dir/host.before-stop.txt" || return 1
  grep -Fxq -e "Activity: $app_id/.MainActivity" \
    -e "Activity: $app_id/com.greenezone.gzphotoeditor.MainActivity" "$dir/host.before-stop.txt" || return 1
  host=$(adb shell pidof "$app_id" | tr -d '\r') || return 1
  [[ "$host" =~ ^[0-9]+$ ]] || return 1
  adb shell am force-stop "$app_id" || return 1
  adb shell "if pidof '$app_id' >/dev/null; then exit 1; fi; echo app-pid-absent" |
    tr -d '\r' | tee "$dir/host.force-stop.txt" || return 1
  grep -Fxq app-pid-absent "$dir/host.force-stop.txt" || return 1

  timeout 720s adb shell am instrument -w -r -e class "$case" -e gzGifRootPhase resume "$runner" |
    tr -d '\r' | tee "$dir/resume.instrumentation.txt" || return 1
  grep -Fxq 'OK (1 test)' "$dir/resume.instrumentation.txt" || return 1
  grep -Fxq 'INSTRUMENTATION_CODE: -1' "$dir/resume.instrumentation.txt" || return 1

  adb logcat -d -s GzGifRootProcess:I '*:S' > "$dir/acknowledgements.txt" || return 1
  seed=$(sed -nE 's/.* seed pid=([0-9]+) version=.*/\1/p' "$dir/acknowledgements.txt" | tail -n 1)
  resume=$(sed -nE 's/.* resume pid=([0-9]+) oldPid=[0-9]+.*/\1/p' "$dir/acknowledgements.txt" | tail -n 1)
  resume_seed=$(sed -nE 's/.* resume pid=[0-9]+ oldPid=([0-9]+).*/\1/p' "$dir/acknowledgements.txt" | tail -n 1)
  [[ "$seed" =~ ^[0-9]+$ && "$resume" =~ ^[0-9]+$ && "$seed" == "$resume_seed" &&
    "$seed" != "$host" && "$seed" != "$resume" && "$host" != "$resume" ]] || return 1
  printf 'seed=%s stoppedHost=%s reopen=%s\n' "$seed" "$host" "$resume" > "$dir/pid-chain.txt"
}

photo_recovery_status=not-requested
if [[ "${GZ_RUN_PHOTO_RECOVERY:-}" == "true" ]]; then
  photo_recovery_status=0
  run_photo_recovery || photo_recovery_status=1
  printf '%s\n' "$photo_recovery_status" > "$receipts/gif-photo-recovery.exit-code.txt"
fi

printf 'ordinary=%s\nrecovery=%s\n' "$ordinary_status" "$recovery_status" | tee "$receipts/runner-status.txt"
if [[ "$direct_29" == true ]]; then
  finish=$((direct_deadline - SECONDS))
  printf 'finish=%d\n' "$finish" > "$receipts/direct-finish.txt"
  (( finish <= direct_done && finish > 2 && direct_deadline - SECONDS > 1 )) || exit 1
fi
[[ "$ordinary_status" == 0 && "$recovery_status" != 1 && "$photo_recovery_status" != 1 ]]
