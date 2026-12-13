import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

source, destination = map(Path, sys.argv[1:])
report = ET.parse(source / "ordinary" / "TEST-android-shard.xml")
ordinary = {
    (case.get("classname"), case.get("name")): case
    for case in report.iter("testcase")
}
event = re.compile(
    r"^\d{2}-\d{2} (\d{2}):(\d{2}):(\d{2})\.(\d{3})"
    r"\s+(\d+)\s+(\d+) I TestRunner:\s+(started|finished): ([^()]+)\(([^()]+)\)$"
)
started = {}
completed = {}
with (source / "ordinary.logcat.txt").open(encoding="utf-8", errors="replace") as logcat:
    for line in logcat:
        match = event.fullmatch(line.rstrip("\r\n"))
        if match is None:
            continue
        hours, minutes, seconds, milliseconds, pid, tid, phase, method, owner = match.groups()
        key = (owner, method)
        if key not in ordinary:
            raise SystemExit(f"Logcat contains a testcase outside the ordinary receipt: {key}")
        stamp = ((int(hours) * 60 + int(minutes)) * 60 + int(seconds)) * 1_000 + int(milliseconds)
        if phase == "started" and key not in started and key not in completed:
            started[key] = (stamp, pid, tid)
        elif phase == "finished" and key in started and key not in completed:
            start, start_pid, start_tid = started.pop(key)
            elapsed = (stamp - start) % 86_400_000
            if (start_pid, start_tid) != (pid, tid) or elapsed >= 7_200_000:
                raise SystemExit(f"Logcat testcase has invalid worker identity or elapsed time: {key}")
            completed[key] = elapsed
        else:
            raise SystemExit(f"Logcat contains duplicate or misordered testcase events: {key}")
if started or completed.keys() != ordinary.keys():
    raise SystemExit("Logcat does not time every exact ordinary testcase")
for key, case in ordinary.items():
    elapsed = completed[key]
    case.set("time", f"{elapsed // 1000}.{elapsed % 1000:03d}")
report.write(destination, encoding="utf-8", xml_declaration=True)
