#!/usr/bin/env python3
"""Inspect a private Android receipt ZIP against its own signed-input ZIP.

Collect failures and passing methods before returning a nonzero result. This tool
does not query CI, download artifacts, or independently verify APK signatures.
"""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import xml.etree.ElementTree as ET
import zipfile


def sha256(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def open_archive(path, check_crc=False):
    archive = zipfile.ZipFile(path)
    names = archive.namelist()
    if len(names) != len(set(names)):
        raise ValueError("Duplicate archive entry")
    if len(names) > 10000 or sum(i.file_size for i in archive.infolist()) > 1 << 30:
        raise ValueError("Archive exceeds private inspector bound")
    for name in names:
        item = PurePosixPath(name)
        if item.is_absolute() or ".." in item.parts or "\\" in name:
            raise ValueError("Unsafe archive entry name")
    if check_crc:
        bad = archive.testzip()
        if bad is not None:
            raise ValueError("ZIP CRC failed: " + bad)
    return archive


def raw_events(raw):
    bundle = {}
    continuation = None
    events, result_fields, final_codes, unparsed = [], {}, [], []
    for line in raw.splitlines():
        match = re.match(r"^INSTRUMENTATION_STATUS: ([^=]+)=(.*)$", line)
        if match:
            key, value = match.groups()
            if key in bundle:
                unparsed.append("Repeated status field: " + key)
            bundle[key] = value
            continuation = (bundle, key)
            continue
        match = re.match(r"^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$", line)
        if match:
            events.append({**bundle, "status_code": int(match.group(1))})
            bundle, continuation = {}, None
            continue
        match = re.match(r"^INSTRUMENTATION_RESULT: ([^=]+)=(.*)$", line)
        if match:
            key, value = match.groups()
            if key in result_fields:
                unparsed.append("Repeated result field: " + key)
            result_fields[key] = value
            continuation = (result_fields, key)
            continue
        match = re.match(r"^INSTRUMENTATION_CODE:\s*(-?\d+)\s*$", line)
        if match:
            final_codes.append(int(match.group(1)))
            continuation = None
            continue
        if line.startswith(("INSTRUMENTATION_FAILED:", "INSTRUMENTATION_ABORTED:")):
            unparsed.append(line)
            continuation = None
        elif continuation:
            target, key = continuation
            target[key] += "\n" + line
    if bundle:
        unparsed.append({"unterminated_status_bundle": bundle})
    return events, result_fields, final_codes, unparsed


def inspect(receipt_path, input_path, api, expected_check=None, expected_tree=None,
            expected_selectors=None, expected_package=None):
    api = str(api)
    if api not in ("29", "35"):
        raise ValueError("Only the assigned API29/35 receipt contract is supported")
    issues = []
    with open_archive(receipt_path, check_crc=True) as receipts, open_archive(input_path) as inputs:
        names = set(receipts.namelist())
        file_hashes, critical = {}, {}

        def read(archive, name, required=True):
            if name not in archive.namelist():
                if required:
                    issues.append("Missing file: " + name)
                return None
            entry = archive.getinfo(name)
            if entry.file_size > 64 << 20:
                raise ValueError("Evidence text exceeds bound: " + name)
            data = archive.read(name)
            return data.decode("utf-8")

        def own(name, required=True):
            value = read(receipts, name, required)
            if value is not None:
                critical[name] = value
            return value

        def check(condition, message):
            if not condition:
                issues.append(message)

        pins = {}
        for witness, source in (("checkout.txt", "pilot-checkout.txt"), ("application-tree.txt", "application-tree.txt")):
            actual, reference = own(witness), read(inputs, source)
            check(actual is not None and reference is not None and actual == reference,
                  "Source pin differs: " + witness)
            pins[witness] = actual.strip() if actual is not None else None
        if expected_check is not None:
            check(pins["checkout.txt"] == expected_check, "Checkout differs from root expected check")
        if expected_tree is not None:
            check(pins["application-tree.txt"] == expected_tree, "Application tree differs from root expected tree")
        input_methods = read(inputs, "precheck-methods.csv")
        methods = input_methods.strip().split(",") if input_methods else []
        check(bool(methods) and len(methods) == len(set(methods)) and all("#" in item for item in methods),
              "Input selector list missing, repeated or malformed")
        check(own("methods.csv") == input_methods, "Receipt selector CSV differs from exact signed input")
        if expected_selectors is not None:
            check(methods == list(expected_selectors), "Selector order/list differs from root expected methods")
        check((own("api-level.txt") or "").strip() == api, "Guest API differs")
        expected_heap = "256m" if api == "29" else "192m"
        check((own("heap.txt") or "").strip() == expected_heap, "Guest heap differs")

        def apk_hashes(text):
            result = {}
            for line in (text or "").splitlines():
                match = re.fullmatch(r"([0-9a-f]{64})\s+\*?(\S+)", line)
                if not match:
                    issues.append("Malformed APK SHA256 line: " + line)
                    continue
                digest, pathname = match.groups()
                basename = PurePosixPath(pathname).name
                if basename in result:
                    issues.append("Repeated APK hash: " + basename)
                result[basename] = digest
            return result

        receipt_hash_text = own("apks.sha256")
        input_hashes = apk_hashes(read(inputs, "apks.sha256"))
        observed_hashes = apk_hashes(receipt_hash_text)
        check(set(input_hashes) == {"app.apk", "test.apk"} and observed_hashes == input_hashes,
              "Receipt signed APK hashes differ from own input pair")
        for name in ("app-signature.txt", "test-signature.txt"):
            actual, reference = own(name), read(inputs, name)
            check(actual is not None and reference is not None and actual == reference,
                  "Own signed-input signature receipt differs: " + name)
        for name in ("app-install.txt", "test-install.txt"):
            value = own(name) or ""
            check(bool(value.splitlines()) and value.strip().splitlines()[-1] == "Success" and "Failure [" not in value,
                  "APK install not explicitly successful: " + name)
        if expected_package:
            packages = (own("packages.txt") or "").splitlines()
            check(packages == [expected_package, expected_package + ".test", expected_package + ".test/androidx.test.runner.AndroidJUnitRunner"],
                  "Receipt installed package/runner identities differ")
            absence = own("preinstall-package-absence.txt") or ""
            for name in (expected_package, expected_package + ".test"):
                check(name + ": absent" in absence.splitlines(), "Preinstall package absence not established: " + name)
        exits = {}
        for witness in ("ordinary.exit-code.txt", "ordinary.capture-exit-code.txt", "ordinary.guest-exit-proof.txt"):
            text = own(witness)
            exits[witness] = text.strip() if text is not None else None
            check(exits[witness] == "0", "Nonzero/missing exit witness: " + witness)
        if api == "35":
            terminal = own("guest-terminal.txt")
            exits["guest-terminal.txt"] = terminal
            check(terminal == "0\n", "No exact successful API35 durable guest terminal")
        runner = own("runner-status.txt") or ""
        check("ordinary=0" in runner.splitlines(), "Runner ordinary status not successful")
        check("recovery=not-requested" in runner.splitlines(), "Unexpected external recovery scope")
        raw = own("ordinary.instrumentation.txt") or ""
        events, result_fields, final_codes, malformed = raw_events(raw)
        starts, successes, terminal_events = Counter(), Counter(), []
        for event in events:
            if event.get("class") and event.get("test"):
                selector = event["class"] + "#" + event["test"]
                if event["status_code"] == 1:
                    starts[selector] += 1
                elif event["status_code"] == 0:
                    successes[selector] += 1
                else:
                    terminal_events.append({"selector": selector, **event})
            else:
                malformed.append({"status_without_method": event})
        expected_counter = Counter({selector: 1 for selector in methods})
        check(starts == expected_counter, "Raw starts do not match exactly one per requested selector")
        check(successes == expected_counter, "Raw successful completions do not match exactly one per requested selector")
        check(not terminal_events, "Raw error/failure/skipped/unknown method completion present")
        check(not malformed, "Raw malformed/failed/unfinished instrumentation record present")
        check(final_codes == [-1], "Expected one successful instrumentation final code (-1)")
        check("shortMsg" not in result_fields, "Instrumentation reports shortMsg")
        check(re.search(rf"(?m)^OK \({len(methods)} tests?\)\s*$", raw) is not None,
              "Raw final OK method count missing or different")
        if api == "35":
            check(raw.count("GZ_SHARD_INSTRUMENTATION_START") == 1, "Durable start marker missing/repeated")
            check(re.findall(r"(?m)^GZ_SHARD_INSTRUMENTATION_EXIT=(-?\d+)\s*$", raw) == ["0"],
                  "Durable raw exit marker missing/repeated/nonzero")
        junit_files = sorted(n for n in names if n.startswith("ordinary/") and n.endswith(".xml"))
        check(bool(junit_files), "No ordinary JUnit receipt")
        junit_cases, junit_failures = [], []
        declared = Counter()
        for name in junit_files:
            xml_text = own(name) or ""
            if "<!DOCTYPE" in xml_text.upper():
                raise ValueError("DOCTYPE not accepted in JUnit evidence")
            root = ET.fromstring(xml_text)
            suites = [root] if root.tag == "testsuite" else list(root.findall("testsuite"))
            check(bool(suites), "JUnit root has no test suite")
            for suite in suites:
                for field in ("tests", "errors", "failures", "skipped"):
                    value = suite.attrib.get(field)
                    check(value is not None and re.fullmatch(r"\d+", value) is not None,
                          "Invalid JUnit count: " + field)
                    if value is not None and value.isdigit():
                        declared[field] += int(value)
            for case in root.iter("testcase"):
                selector = case.attrib.get("classname", "") + "#" + case.attrib.get("name", "")
                junit_cases.append(selector)
                faults = [child for child in case if child.tag in ("failure", "error", "skipped")]
                if faults:
                    junit_failures.append({"selector": selector, "records": [ET.tostring(x, encoding="unicode") for x in faults]})
        check(Counter(junit_cases) == expected_counter, "JUnit cases do not match exactly one per requested selector")
        check(declared == Counter({"tests": len(methods), "errors": 0, "failures": 0, "skipped": 0}),
              "JUnit totals are not exact expected success totals")
        check(not junit_failures, "JUnit testcase failure/error/skip present")
        for name in sorted(names):
            if not name.endswith("/"):
                file_hashes[name] = hashlib.sha256(receipts.read(name)).hexdigest()
        return {
            "passed": not issues, "issues": issues, "api": api,
            "archive_sha256": sha256(receipt_path), "archive_size": Path(receipt_path).stat().st_size,
            "archive_crc": "PASS", "input_archive_sha256": sha256(input_path),
            "checkout": pins["checkout.txt"], "application_tree": pins["application-tree.txt"],
            "methods": methods, "heap": expected_heap, "apk_sha256": observed_hashes,
            "raw_starts": dict(starts), "raw_success_completions": dict(successes),
            "raw_non_success_events": terminal_events, "raw_other_findings": malformed,
            "instrumentation_result_fields": result_fields, "final_instrumentation_codes": final_codes,
            "raw_time_seconds": re.findall(r"(?m)^Time:\s*([0-9.]+)\s*$", raw),
            "junit": {**dict(declared), "files": junit_files, "cases": junit_cases, "failure_records": junit_failures},
            "exits": exits, "critical_witnesses": critical, "file_sha256": file_hashes,
            "scope": "Exact own-input binding, raw/JUnit identities and exits; APK cryptography is verified separately",
        }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("receipt_zip")
    parser.add_argument("input_zip")
    parser.add_argument("api", choices=("29", "35"))
    parser.add_argument("--expected-check")
    parser.add_argument("--expected-tree")
    parser.add_argument("--selectors-file", help="Exact comma-separated expected selectors")
    parser.add_argument("--expected-package")
    args = parser.parse_args()
    try:
        methods = Path(args.selectors_file).read_text().strip().split(",") if args.selectors_file else None
        result = inspect(args.receipt_zip, args.input_zip, args.api, args.expected_check,
                         args.expected_tree, methods, args.expected_package)
        print(json.dumps(result, indent=2))
        raise SystemExit(0 if result["passed"] else 1)
    except Exception as exc:
        print(json.dumps({"passed": False, "fatal_error_type": type(exc).__name__, "fatal_error": str(exc)}, indent=2))
        raise SystemExit(1)


if __name__ == "__main__":
    main()
