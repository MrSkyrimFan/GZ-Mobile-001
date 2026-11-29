import json
import re
import sys
from pathlib import Path

PHASES = ("selected_first", "selected_warm_1", "selected_warm_2", "selected_warm_3")


def fields(line):
    return dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)=([^ ]+)", line))


def one(rows, predicate, name):
    matching = [row for row in rows if predicate(row)]
    if len(matching) != 1:
        raise ValueError("Missing or duplicate observation: " + name)
    return matching[0]


def read_role(root, role, api):
    trace = (root / (role + "-observations.txt")).read_text(encoding="utf-8")
    log = trace.splitlines()
    fixtures = [fields(line.rsplit("): ", maxsplit=1)[-1])
                for line in log if "GzR11Acceptance" in line and "fixture=matched_twelve" in line]
    if not fixtures or not fixtures[-1].get("pid", "").isdigit():
        raise ValueError("No exact measurement-process marker for " + role)
    pid = fixtures[-1]["pid"]
    tag = re.compile(r"GzR11Acceptance\(\s*" + re.escape(pid) + r"\):")
    rows = [fields(line.rsplit("): ", maxsplit=1)[-1]) for line in log if tag.search(line)]
    max_heap = {29: 256, 35: 192}[api] * 1024 * 1024
    measured = []
    for phase in PHASES:
        absolute = one(rows, lambda row: row.get("phase") == phase and "elapsedNs" in row, phase + " time")
        gate = one(rows, lambda row: row.get("phase") == phase and "decodes" in row, phase + " decode")
        probe = one(rows, lambda row: row.get("phaseProbe") == phase, phase + " probe")
        if int(gate["decodes"]) != 1 or gate.get("opened") != "true" or int(absolute["javaMaxBytes"]) != max_heap:
            raise ValueError("The exact selected read or its heap differs from qualification")
        measured.append({"phase": phase, "timing": absolute, "decode": gate, "phase_probe": probe})
    median = one(rows, lambda row: row.get("phase") == "selected_warm_median", "warm median")
    fixture = one(rows, lambda row: row.get("fixture") == "matched_twelve", "matched migration fixture")
    migration = one(rows, lambda row: row.get("phase") == "initial_migration" and "decodes" in row, "migration decode count")
    index = [row for row in rows if row.get("phase", "").startswith("existing_index") and "decodes" in row]
    if len(index) != 4 or any(row["decodes"] != "0" or row["legacyPreferenceAccesses"] != "0" for row in index):
        raise ValueError("Stored metadata list did not remain decode-free")
    if migration["decodes"] != "12" or fixture["recipes"] != "12":
        raise ValueError("The compared test did not migrate all twelve exact records")
    return {"fixture": fixture, "warm_median_ns": int(median["elapsedNs"]), "selected": measured}


def main(path, api):
    root = Path(path)
    report = {"api": api, "role_order": (root / "sequence.txt").read_text(encoding="utf-8").splitlines(),
              "reference": read_role(root, "reference", api), "current": read_role(root, "current", api)}
    if report["current"]["fixture"]["pid"] == report["reference"]["fixture"]["pid"]:
        raise ValueError("The two measured app revisions reused a process identity")
    if report["current"]["fixture"]["rawXmlBytes"] != report["reference"]["fixture"]["rawXmlBytes"]:
        raise ValueError("The selected recipe fixture byte count changed")
    (root / "matched-observations.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main(sys.argv[1], int(sys.argv[2]))
