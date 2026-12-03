#!/usr/bin/env bash
set -euo pipefail

receipts="${1:?Give the receipt folder of the installed signed pair.}"
scripts=.github/scripts

# The ordinary runner verified the signed pair before installing this guest.
test -s "$receipts/runner-status.txt"
mapfile -t packages <"$receipts/packages.txt"
test "${#packages[@]}" = 3
app=${packages[0]}
test_id=${packages[1]}
runner=${packages[2]}
api=$(<"$receipts/api-level.txt")
[[ "$api" == 29 || "$api" == 35 ]]
[[ "$app" == com.greenezone.gzphotoeditor.phonetest.v* && "$test_id" == "$app.test" &&
   "$runner" == "$test_id/androidx.test.runner.AndroidJUnitRunner" ]]
out="$receipts/p02-grouped-pro"
timeout 20s adb shell pm clear "$app" | tr -d '\r' | tee "$receipts/p02-pre-phase-clear.txt" | grep -Fx Success
clazz=com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest
method=verifyNativeRecovery
tag=GzP02GroupProcess
mkdir -p "$out"

logs() { timeout 15s adb logcat -d -b main -v threadtime -s "$tag:I" '*:S'; }
ps_dump() { timeout 15s adb shell ps -A -o PID,NAME; }
logs >"$out/before.logcat.txt"

run_phase() {
  local phase=$1 stem="$out/$1" adb_rc=0 log_rc=0 junit_rc=0
  local -a cmd=(shell am instrument -w -r -e class "$clazz#$method" -e u1ProcessPhase "p02-grouped-$phase" "$runner")
  if [[ "$api" == 35 ]]; then
    cmd=(shell -T -x -n "printf 'P02_START\n'; am instrument -w -r -e class '$clazz#$method' -e u1ProcessPhase 'p02-grouped-$phase' '$runner'; rc=\$?; printf '\nP02_EXIT=%s\n' \"\$rc\"")
  fi
  timeout --kill-after=10s 4m adb "${cmd[@]}" >"$stem.instrumentation.txt" 2>"$stem.launch.stderr.txt" || adb_rc=$?
  logs >"$stem.logcat.txt" 2>"$stem.logcat.stderr.txt" || log_rc=$?
  python3 "$scripts/android-instrumentation-receipt.py" --raw "$stem.instrumentation.txt" --output "$stem.junit.xml" || junit_rc=$?
  printf 'adb=%s\nlogcat=%s\njunit=%s\n' "$adb_rc" "$log_rc" "$junit_rc" >"$stem.status.txt"
  cat "$stem.instrumentation.txt"
  [[ "$adb_rc" == 0 && "$log_rc" == 0 && "$junit_rc" == 0 ]]
  if [[ "$api" == 35 ]]; then
    awk '{sub(/\r$/, "")} /^P02_START$/ {s++} /^P02_EXIT=/ {e++; ok+=($0=="P02_EXIT=0")} END {exit !(s==1 && e==1 && ok==1)}' "$stem.instrumentation.txt"
  fi
  python3 - "$clazz" "$method" "$phase" "$stem" "$out/before.logcat.txt" >"$stem.identity.txt" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

clazz, method, phase, stem, before = sys.argv[1:]
suite = ET.parse(stem + ".junit.xml").getroot()
cases = [(c.get("classname"), c.get("name")) for c in suite.iter("testcase")]
if cases != [(clazz, method)] or suite.get("tests") != "1" or any(suite.get(k) != "0" for k in ("errors", "failures", "skipped")):
    raise SystemExit(f"{phase}: expected exactly one successful {clazz}#{method}")

def lines(path):
    return Counter(Path(path).read_text(encoding="utf-8").splitlines())

base = r"^\S+\s+\S+\s+([1-9]\d*)\s+\d+\s+I\s+GzP02GroupProcess:\s+"
if phase == "seed":
    pattern = re.compile(base + r"seed pid=([1-9]\d*) isolated=true clipBase=true groupMask=true namedSave=true originals=4$")
else:
    pattern = re.compile(base + r"reopen seedPid=([1-9]\d*) pid=([1-9]\d*) coldRoot=true namedOpen=true independentPng=true originals=4$")
hits = [m.groups() for line in (lines(stem + ".logcat.txt") - lines(before)).elements()
        if (m := pattern.fullmatch(line))]
if len(hits) != 1:
    raise SystemExit(f"{phase}: expected one current P02 marker, got {hits}")
if phase == "seed":
    logged, pid = hits[0]
    previous = "-"
else:
    logged, previous, pid = hits[0]
if logged != pid:
    raise SystemExit(f"{phase}: P02 marker reported PID {pid} from PID {logged}")
print(pid, previous)
PY
}

run_phase seed
read -r seed_pid _ <"$out/seed.identity.txt"
timeout 30s adb shell am start -S -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
  -n "$app/com.greenezone.gzphotoeditor.MainActivity" >"$out/host.start.txt"
tr -d '\r' <"$out/host.start.txt" | grep -Fx 'Status: ok'
ps_dump >"$out/host.before.ps.txt"
host_pid=$(awk -v app="$app" '{sub(/\r$/, "")} $2==app {print $1}' "$out/host.before.ps.txt")
[[ "$host_pid" =~ ^[1-9][0-9]*$ && "$host_pid" != "$seed_pid" ]]
timeout 15s adb shell am force-stop "$app" >"$out/host.force-stop.txt" 2>&1
for _ in {1..20}; do
  ps_dump >"$out/host.after.ps.txt"
  after=$(awk -v app="$app" '{sub(/\r$/, "")} $2==app || index($2,app ":")==1 {print $1}' "$out/host.after.ps.txt")
  [[ -z "$after" ]] && break
  sleep .25
done
[[ -z "$after" ]]
printf 'external force-stop package=%s before=%s after=absent\n' "$app" "$host_pid" | tee -a "$out/host.force-stop.txt"
run_phase reopen
read -r resume_pid resume_old <"$out/reopen.identity.txt"
[[ "$resume_old" == "$seed_pid" && "$resume_pid" != "$seed_pid" && "$resume_pid" != "$host_pid" ]]
printf 'seed=%s stoppedHost=%s reopen=%s\n' "$seed_pid" "$host_pid" "$resume_pid" |
  tee "$out/pid-chain.txt"
