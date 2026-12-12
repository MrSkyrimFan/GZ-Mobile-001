#!/usr/bin/env python3
"""Verify the exact signed input ZIP and scoped Android receipts.

Run with: python VERIFIER.py inputs|tiers <artifact-directory> <config.json>
The configuration pins the source, selectors, and GitHub artifact metadata.
No APK or fixture code is executed by this verifier.
"""
import hashlib
import json
import re
import sys
import zipfile
from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET

def require(ok, message):
    if not ok:
        raise AssertionError(message)

def sha_stream(stream):
    digest = hashlib.sha256()
    while True:
        block = stream.read(1024 * 1024)
        if not block:
            return digest.hexdigest()
        digest.update(block)

class Archive:
    def __init__(self, path, expected):
        self.path = Path(path)
        require(self.path.stat().st_size == expected["size_in_bytes"], "Archive byte count differs: " + str(path))
        with self.path.open("rb") as stream:
            digest = sha_stream(stream)
        if expected.get("digest"):
            require(digest == expected["digest"].removeprefix("sha256:"), "GitHub artifact digest differs")
        self.zip = zipfile.ZipFile(self.path)
        names = self.zip.namelist()
        require(len(names) == len(set(names)), "Duplicate ZIP member")
        require(self.zip.testzip() is None, "ZIP CRC failure")
        self.receipt = {
            "id": expected["id"], "bytes": self.path.stat().st_size,
            "sha256": digest, "entries": len(names), "crc": "PASS",
            "githubDigestMatched": bool(expected.get("digest"))
        }

    def text(self, name):
        return self.zip.read(name).decode("utf-8").replace("\r\n", "\n")

    def digest_member(self, name):
        with self.zip.open(name) as stream:
            return sha_stream(stream)

def hash_manifest(text):
    result = {}
    for line in text.splitlines():
        match = re.fullmatch(r"([0-9a-f]{64})\s+[*]?(.+)", line.strip())
        require(match is not None, "Malformed APK SHA-256 receipt")
        name = Path(match.group(2)).name
        require(name not in result, "Duplicate APK hash entry")
        result[name] = match.group(1)
    require(set(result) == {"app.apk", "test.apk"}, "Unexpected APK hash set")
    return result

def signature(text):
    require(re.search(r"^Verifies\s*$", text, re.M), "apksigner did not report verification")
    require("Verified using v2 scheme (APK Signature Scheme v2): true" in text, "Missing verified v2 signature")
    require(re.search(r"^Number of signers: 1\s*$", text, re.M), "Expected one APK signer")
    matches = re.findall(r"^Signer #1 certificate SHA-256 digest: ([0-9a-f]+)\s*$", text, re.M)
    require(len(matches) == 1 and len(matches[0]) == 64, "Missing unique SHA-256 signer")
    return matches[0]

def verify_inputs(folder, config):
    archive = Archive(folder / "inputs.zip", config["artifacts"]["inputs"])
    require(archive.text("pilot-checkout.txt").strip() == config["check"], "Build checkout mismatch")
    require(archive.text("application-tree.txt").strip() == config["applicationTree"], "Application tree mismatch")
    selected = archive.text("precheck-methods.csv").strip().split(",")
    require(selected == config["selectors"] and len(selected) == len(set(selected)), "Build selector mismatch")
    recorded = hash_manifest(archive.text("apks.sha256"))
    apks = {}
    for name in ("app.apk", "test.apk"):
        digest = archive.digest_member(name)
        require(digest == recorded[name], "Actual APK bytes differ from SHA-256 receipt: " + name)
        apks[name] = {"sha256": digest, "bytes": archive.zip.getinfo(name).file_size}
    app_signer = signature(archive.text("app-signature.txt"))
    require(signature(archive.text("test-signature.txt")) == app_signer, "App/test signers differ")
    result = {
        "run": config["run"], "application": config["application"],
        "applicationTree": config["applicationTree"], "check": config["check"],
        "selectors": selected, "archive": archive.receipt, "apks": apks,
        "singleMatchingV2Signer": app_signer,
        "signatureEvidence": "CI apksigner reports verified; independently checked actual APK hashes match those signed inputs"
    }
    (folder / "INPUTS.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps({"inputs": "PASS", "run": config["run"], "apks": apks, "signer": app_signer}))
    return result

def raw_tests(raw, expected):
    fields = {}
    starts, completed = [], []
    active = set()
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            if sep:
                fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(": ", 1)[1])
            if "class" in fields or "test" in fields:
                require("class" in fields and "test" in fields, "Partial test identity in raw protocol")
                identity = fields["class"] + "#" + fields["test"]
                require(code in (0, 1, 2), "Nonpassing raw method status: " + identity + " = " + str(code))
                if "numtests" in fields:
                    require(int(fields["numtests"]) == len(expected), "Raw inventory count mismatch")
                if code == 1:
                    require(identity not in starts, "Duplicate raw start: " + identity)
                    starts.append(identity)
                    active.add(identity)
                elif code == 2:
                    require(identity in active, "Progress without an unfinished start: " + identity)
                else:
                    require(identity in active, "Completion without an unfinished start: " + identity)
                    active.remove(identity)
                    completed.append(identity)
            fields = {}
    require(not active, "Unfinished raw methods remain")
    require(Counter(starts) == Counter(expected), "Raw test starts differ from exact selectors")
    require(Counter(completed) == Counter(expected), "Raw completions differ from exact selectors")
    require(re.search(r"\bOK \(" + str(len(expected)) + r" tests?\)", raw), "Missing successful raw runner summary")
    require(re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$", raw, re.M) == ["-1"], "Missing unique successful terminal instrumentation code")
    timing = re.findall(r"^Time:\s*([0-9.]+)\s*$", raw, re.M)
    return float(timing[-1]) if timing else None

def verify_tier(folder, config, inputs, api):
    archive = Archive(folder / ("api" + api + ".zip"), config["artifacts"]["api" + api])
    require(archive.text("checkout.txt").strip() == config["check"], "Tier checkout mismatch")
    require(archive.text("application-tree.txt").strip() == config["applicationTree"], "Tier application tree mismatch")
    require(archive.text("methods.csv").strip().split(",") == config["selectors"], "Installed selector mismatch")
    require(archive.text("api-level.txt").strip() == api, "Guest API mismatch")
    expected_heap = "256m" if api == "29" else "192m"
    require(archive.text("heap.txt").strip() == expected_heap, "Guest heap mismatch")
    hashes = hash_manifest(archive.text("apks.sha256"))
    require(hashes == {name: item["sha256"] for name, item in inputs["apks"].items()}, "Tier signed input hashes differ")
    require(signature(archive.text("app-signature.txt")) == inputs["singleMatchingV2Signer"], "Tier app signer mismatch")
    require(signature(archive.text("test-signature.txt")) == inputs["singleMatchingV2Signer"], "Tier test signer mismatch")
    packages = archive.text("packages.txt").strip().splitlines()
    require(len(packages) == 3, "Invalid installed package receipt")
    app_id, test_id, runner = packages
    require(app_id.startswith("com.greenezone.gzphotoeditor.phonetest.v"), "Unexpected app package")
    require(test_id == app_id + ".test", "Unexpected instrumentation package")
    require(runner == test_id + "/androidx.test.runner.AndroidJUnitRunner", "Unexpected instrumentation runner")
    absence = archive.text("preinstall-package-absence.txt")
    for package in (app_id, test_id):
        require(package + ": absent" in absence, "Package was not absent before exact input installation")
    for name in ("app-install.txt", "test-install.txt"):
        require(re.search(r"^Success\s*$", archive.text(name), re.M), "APK installation failed")
    if api == "29":
        dex = archive.text("pre-instrumentation-dex-verification.txt")
        for package in (app_id, test_id):
            require("Package verifier " + package + ": Success" in dex, "Installed package DEX verification missing")
    else:
        require(runner in archive.text("launch-readiness.txt"), "API35 installed runner readiness missing")
    for name in ("ordinary.exit-code.txt", "ordinary.capture-exit-code.txt", "ordinary.guest-exit-proof.txt"):
        require(archive.text(name).strip() == "0", "Nonzero completion/capture proof: " + name)
    if api == "35":
        require(archive.text("guest-terminal.txt") == "0\n", "Missing API35 durable terminal proof")
    raw = archive.text("ordinary.instrumentation.txt")
    seconds = raw_tests(raw, config["selectors"])
    xml = ET.fromstring(archive.text("ordinary/TEST-android-shard.xml"))
    cases = ([xml] if xml.tag == "testcase" else list(xml.iter("testcase")))
    ids = []
    for case in cases:
        identity = case.attrib["classname"] + "#" + case.attrib["name"]
        require(not any(child.tag in ("failure", "error", "skipped") for child in case), "Nonpassing JUnit case: " + identity)
        ids.append(identity)
    require(Counter(ids) == Counter(config["selectors"]), "Exact JUnit methods differ")
    for suite in xml.iter("testsuite"):
        for name in ("failures", "errors", "skipped"):
            require(int(suite.attrib.get(name, "0")) == 0, "Nonzero JUnit " + name)
    result = {
        "passed": len(ids), "total": len(config["selectors"]), "failures": 0, "errors": 0, "skips": 0,
        "heap": expected_heap, "seconds": seconds,
        "secondsSource": "RAW_RUNNER_SUMMARY" if seconds is not None else "UNREPORTED",
        "methods": [{"id": item, "seconds": None} for item in ids],
        "rawStartsAndCompletions": "EXACT", "sourceTreeSelectorsAndApks": "EXACT",
        "completionAndCaptureProofs": "ZERO",
        "durableGuestTerminal": "ZERO" if api == "35" else "NOT_APPLICABLE",
        "packages": packages, "installation": "SUCCESS_ON_VERIFIED_FRESH_GUEST",
        "signatureEvidence": "CI apksigner verified exact input pair; both certificates match verified build"
    }
    return archive.receipt, result

def verify_tiers(folder, config):
    inputs = json.loads((folder / "INPUTS.json").read_text())
    for key in ("run", "application", "applicationTree", "check", "selectors"):
        require(inputs[key] == config[key], "Previously verified inputs belong to another candidate: " + key)
    archives = {"inputs": inputs["archive"]}
    apis = {}
    for api in ("29", "35"):
        archives["api" + api], apis[api] = verify_tier(folder, config, inputs, api)
    result = {
        "run": config["run"], "application": config["application"],
        "applicationTree": config["applicationTree"], "check": config["check"],
        "archives": archives, "apks": inputs["apks"], "singleMatchingV2Signer": inputs["singleMatchingV2Signer"],
        "signatureEvidence": inputs["signatureEvidence"], "apis": apis
    }
    (folder / "RECEIPTS.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result, indent=2))

if __name__ == "__main__":
    require(len(sys.argv) == 4 and sys.argv[1] in ("inputs", "tiers"), "Use inputs|tiers directory config.json")
    folder = Path(sys.argv[2])
    config = json.loads(Path(sys.argv[3]).read_text())
    (verify_inputs if sys.argv[1] == "inputs" else verify_tiers)(folder, config)

