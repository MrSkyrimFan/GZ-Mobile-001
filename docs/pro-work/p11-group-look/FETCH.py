#!/usr/bin/env python3
import json
from pathlib import Path
import sys
import urllib.request
import os

folder = Path(sys.argv[1])
request_path = folder / sys.argv[2]
request = json.loads(request_path.read_text())
os.chmod(request_path, 0o600)
destination = folder / request["destination"]
partial = destination.with_suffix(destination.suffix + ".partial")
if destination.exists() or partial.exists():
    raise RuntimeError("Download destination already exists; inspect before retrying")
with urllib.request.urlopen(request["url"], timeout=60) as response, partial.open("xb") as output:
    total = 0
    while True:
        data = response.read(1024 * 1024)
        if not data:
            break
        output.write(data)
        total += len(data)
if total != request["expected_bytes"]:
    raise RuntimeError("Downloaded byte count differs from artifact metadata")
partial.rename(destination)
print(json.dumps({"artifact": request["artifact_id"], "file": destination.name, "bytes": total}))
