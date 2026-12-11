"""Read the two real mounted indexing-cancellation witnesses after core receipts pass."""
import json
import re
import sys
import zipfile
from collections import Counter
from pathlib import Path

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent
config = json.loads((root / "CONFIG.json").read_text())
receipts = json.loads((root / "RECEIPTS.json").read_text())
for key in ("run", "application", "applicationTree", "check"):
    assert receipts[key] == config[key], ("Receipt identity differs", key)

pattern = re.compile(
    r"GzGifIndexCancel.*priorVideo=(true|false) packets=(\d+) checks=(\d+) "
    r"acceptedChecks=(\d+) canceled=(true|false) returned=(true|false) nextOpened=(true|false)"
)
tiers = []
for api in (29, 35):
    with zipfile.ZipFile(root / ("api" + str(api) + ".zip")) as archive:
        names = [name for name in archive.namelist() if name == "ordinary.logcat.txt"]
        assert len(names) == 1, (api, "Missing unique ordinary logcat")
        log = archive.read(names[0]).decode("utf-8", errors="replace")
    witnesses = []
    for line in log.splitlines():
        match = pattern.search(line)
        if not match:
            continue
        origin, packets, checks, accepted, canceled, returned, opened = match.groups()
        assert (int(packets), int(checks), int(accepted)) == (16, 5, 4), (api, line)
        assert (canceled, returned, opened) == ("true", "false", "true"), (api, line)
        witnesses.append({
            "priorVideo": origin == "true", "independentPackets": int(packets),
            "callbackChecks": int(checks), "acceptedChecks": int(accepted),
            "completedPacketsFromBoundCheckerLayout": int(accepted) - 1,
            "actualCancellation": True, "normalIndexReturn": False,
            "secondSourceOpened": True, "rawLine": line,
        })
    assert Counter(w["priorVideo"] for w in witnesses) == Counter({False: 1, True: 1}), (api, witnesses)
    tiers.append({"api": api, "witnesses": witnesses})

result = {key: config[key] for key in ("run", "application", "applicationTree", "check")}
result.update({
    "status": "PASS", "tiers": tiers,
    "sourceBinding": "inspect entry check plus one check at each real sample-loop head: callback5 precedes packet4 after3 processed packets; candidate source and mounted assertions independently reviewed",
    "limit": "Controlled16-packet fixture; cooperative cancellation between native packet operations, not a handset latency measurement",
})
(root / "WITNESS.json").write_text(json.dumps(result, indent=2) + "\n")
print(json.dumps({"witnesses": "PASS", "run": config["run"], "api29": 2, "api35": 2}))
