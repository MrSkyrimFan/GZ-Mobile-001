#!/usr/bin/env bash
set -euo pipefail

receipt=next-slices-receipts
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
cmp focus-input/application-commit.txt "$receipt/application-commit.txt"
cmp focus-input/application-tree.txt "$receipt/application-tree.txt"
(cd focus-input && sha256sum -c apks.sha256)
cp focus-input/apks.sha256 "$receipt/input-apks.sha256"
paste -sd, focus-input/methods.txt > "$receipt/expected-methods.csv"
bash .github/scripts/android-shard-runner.sh \
  --methods "$receipt/expected-methods.csv" --receipts "$receipt" --with-recovery false \
  --apk focus-input/app.apk --test-apk focus-input/test.apk
grep -Fx '0' "$receipt/ordinary.guest-exit-proof.txt"
python3 .github/scripts/android-instrumentation-receipt.py \
  --raw "$receipt/ordinary.instrumentation.txt" --output "$receipt/TEST-focused-android.xml"
python3 - "$receipt/TEST-focused-android.xml" focus-input/methods.txt <<'PY'
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

case_ids = [
    f"{case.get('classname')}#{case.get('name')}"
    for case in ET.parse(sys.argv[1]).iter('testcase')
]
expected = Path(sys.argv[2]).read_text().splitlines()
if len(expected) != 1 or sorted(case_ids) != sorted(expected):
    raise SystemExit(f"Wrong focused Android method set: {case_ids}")
PY
