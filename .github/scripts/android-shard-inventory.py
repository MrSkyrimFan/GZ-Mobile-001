#!/usr/bin/env python3
"""Plan and independently verify whole-class Android instrumentation shards."""

import argparse
from collections import defaultdict
from decimal import Decimal, DecimalException
from hashlib import sha256
import json
from pathlib import Path
import re
import sys
from xml.etree import ElementTree

VERSION = 1
SHARD_COUNT = 2
SUPPORTED_SHARD_COUNTS = (2, 4)
OUTCOMES = {"failure": "failures", "error": "errors", "skipped": "skipped"}


def identity(class_name, method):
    if not isinstance(class_name, str) or not all(
        part.replace("$", "_").isidentifier() for part in class_name.split(".")
    ):
        raise ValueError(f"Invalid Android test class: {class_name!r}")
    if (
        not isinstance(method, str)
        or not method
        or method != method.strip()
        or "#" in method
        or any(ord(character) < 32 or ord(character) == 127 for character in method)
    ):
        raise ValueError(f"Invalid Android test method in {class_name}: {method!r}")
    return f"{class_name}#{method}"


def validate_identity(value):
    if not isinstance(value, str) or "#" not in value:
        raise ValueError(f"Expected classname#method, got {value!r}")
    return identity(*value.split("#", 1))


def digest(methods):
    return sha256("\n".join(sorted(methods)).encode("utf-8")).hexdigest()


def duration(value, test):
    try:
        seconds = Decimal(value)
    except (DecimalException, TypeError):
        raise ValueError(f"Missing or invalid JUnit time for {test}: {value!r}") from None
    if not seconds.is_finite() or seconds < 0:
        raise ValueError(f"Invalid JUnit time for {test}: {value!r}")
    return seconds


def check_suite_totals(root):
    for suite in root.iter():
        if suite.tag not in {"testsuite", "testsuites"}:
            continue
        name = suite.get("name", suite.tag)
        count = suite.get("tests")
        if count is not None and (
            not re.fullmatch(r"[0-9]+", count)
            or int(count) != sum(1 for _ in suite.iter("testcase"))
        ):
            raise ValueError(f"JUnit suite {name} has an incorrect tests total: {count!r}")
        for field in (*OUTCOMES.values(), "disabled"):
            total = suite.get(field, "0")
            if not re.fullmatch(r"[0-9]+", total) or int(total) != 0:
                raise ValueError(f"JUnit suite {name} reports {field}={total!r}")


def collect_report(root, cases, require_passed):
    if root.tag not in {"testsuite", "testsuites"}:
        raise ValueError(f"Unexpected JUnit root: {root.tag!r}")
    for case in root.iter("testcase"):
        test = identity(case.get("classname"), case.get("name"))
        if test in cases:
            raise ValueError(f"Duplicate JUnit test: {test}")
        if require_passed:
            for outcome in OUTCOMES:
                marker = case.find(outcome)
                if marker is not None:
                    detail = marker.get("message") or (marker.text or "").strip().split("\n", 1)[0]
                    raise ValueError(f"JUnit {outcome} for {test}: {detail}")
        cases[test] = None if require_passed else duration(case.get("time"), test)
    if require_passed:
        check_suite_totals(root)
        for outcome in OUTCOMES:
            if next(root.iter(outcome), None) is not None:
                raise ValueError(f"JUnit report contains an unassigned {outcome} record")


def read_reports(directory, require_passed):
    reports = sorted(directory.rglob("TEST-*.xml"))
    if not reports:
        raise ValueError(f"No TEST-*.xml reports in {directory}")
    cases = {}
    for report in reports:
        try:
            collect_report(ElementTree.parse(report).getroot(), cases, require_passed)
        except (ValueError, ElementTree.ParseError) as error:
            raise ValueError(f"{report}: {error}") from error
    if not cases:
        raise ValueError(f"No JUnit tests in {directory}")
    return cases


def inventory(methods):
    methods = sorted(methods)
    return {"count": len(methods), "sha256": digest(methods), "methods": methods}


def build_plan(baseline, baseline_sha, additions, shard_count=SHARD_COUNT):
    if type(shard_count) is not int or shard_count not in SUPPORTED_SHARD_COUNTS:
        raise ValueError("Shard count must be 2 or 4")
    if not isinstance(baseline_sha, str) or not re.fullmatch(r"[0-9a-f]{64}", baseline_sha):
        raise ValueError("Baseline SHA-256 must be 64 lowercase hexadecimal characters")
    actual_sha = digest(baseline)
    if actual_sha != baseline_sha:
        raise ValueError(f"Baseline identity SHA-256 mismatch: expected {baseline_sha}, got {actual_sha}")

    classes = defaultdict(list)
    seconds = defaultdict(Decimal)
    for test, elapsed in baseline.items():
        name, _ = validate_identity(test).split("#", 1)
        classes[name].append(test)
        seconds[name] += elapsed

    unmeasured = set()
    for entry in additions:
        test = validate_identity(entry)
        if test in baseline or test in unmeasured:
            raise ValueError(f"Addition repeats a known test: {test}")
        name, _ = test.split("#", 1)
        classes[name].append(test)
        unmeasured.add(test)
    if len(classes) < shard_count:
        raise ValueError(f"{shard_count} nonempty whole-class shards require at least {shard_count} classes")

    lanes = [[] for _ in range(shard_count)]
    totals = [Decimal(0) for _ in lanes]
    for name in sorted(classes, key=lambda item: (-seconds[item], item)):
        index = min(range(shard_count), key=lambda lane: (totals[lane], len(lanes[lane]), lane))
        lanes[index].append(name)
        totals[index] += seconds[name]

    shards = []
    for index, names in enumerate(lanes):
        methods = [test for name in names for test in classes[name]]
        shards.append({
            "index": index,
            "classes": sorted(names),
            **inventory(methods),
            "measuredSeconds": format(totals[index], "f"),
            "timedMethodCount": sum(test in baseline for test in methods),
        })
    return {
        "version": VERSION,
        "baselineSha256": baseline_sha,
        "full": inventory(set(baseline) | unmeasured),
        "shards": shards,
    }


def read_inventory(record, label):
    if not isinstance(record, dict) or not isinstance(record.get("methods"), list):
        raise ValueError(f"Missing method inventory for {label}")
    methods = [validate_identity(method) for method in record["methods"]]
    if not methods or methods != sorted(set(methods)):
        raise ValueError(f"{label} method inventory must be nonempty, unique and sorted")
    if type(record.get("count")) is not int or record["count"] != len(methods):
        raise ValueError(f"{label} count does not match its method inventory")
    if record.get("sha256") != digest(methods):
        raise ValueError(f"{label} SHA-256 does not match its method inventory")
    return set(methods)


def require_partition(full, inventories, label):
    union = set().union(*inventories)
    if sum(map(len, inventories)) != len(union) or union != full:
        raise ValueError(f"{label} must be disjoint and equal the full inventory")


def validate_plan(manifest):
    if not isinstance(manifest, dict) or type(manifest.get("version")) is not int or manifest["version"] != VERSION:
        raise ValueError("Unsupported shard manifest version")
    baseline_sha = manifest.get("baselineSha256")
    if not isinstance(baseline_sha, str) or not re.fullmatch(r"[0-9a-f]{64}", baseline_sha):
        raise ValueError("Invalid manifest baseline SHA-256")
    full = read_inventory(manifest.get("full"), "full")
    shards = manifest.get("shards")
    if not isinstance(shards, list) or len(shards) not in SUPPORTED_SHARD_COUNTS:
        raise ValueError("Expected two or four shard manifests")
    expected = []
    used_classes = set()
    for index, shard in enumerate(shards):
        label = f"shard {index}"
        methods = read_inventory(shard, label)
        classes = {test.split("#", 1)[0] for test in methods}
        if type(shard.get("index")) is not int or shard["index"] != index or shard.get("classes") != sorted(classes):
            raise ValueError(f"{label} index or class list does not match its inventory")
        if used_classes & classes:
            raise ValueError(f"{label} shares classes with another shard")
        used_classes.update(classes)
        expected.append(methods)
    require_partition(full, expected, "Shard inventories")
    return full, expected


def describe_difference(expected, observed, label):
    missing = sorted(expected - observed)
    extra = sorted(observed - expected)
    if missing or extra:
        raise ValueError(
            f"{label} differs from its assignment: {len(missing)} missing {missing[:8]}, "
            f"{len(extra)} unassigned {extra[:8]}"
        )


def verified_summary(full, expected, observed):
    shard_count = len(expected)
    if shard_count not in SUPPORTED_SHARD_COUNTS or len(observed) != shard_count:
        raise ValueError(f"Expected {shard_count} matching shard result sets from a two- or four-shard plan")
    for index, (wanted, actual) in enumerate(zip(expected, observed)):
        describe_difference(wanted, actual, f"shard {index}")
    require_partition(full, observed, "Observed shard results")
    return {
        "version": VERSION,
        "result": "passed",
        "full": {"count": len(full), "sha256": digest(full)},
        "shards": [
            {"index": index, "count": len(tests), "sha256": digest(tests)}
            for index, tests in enumerate(observed)
        ],
    }


def write_json(path, document):
    path.write_text(json.dumps(document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


def plan_command(args):
    baseline = read_reports(args.baseline, require_passed=False)
    additions = args.additions.read_text(encoding="utf-8").splitlines() if args.additions else []
    manifest = build_plan(baseline, args.baseline_sha, additions, args.shard_count)
    args.output.mkdir(parents=True, exist_ok=True)
    for shard in manifest["shards"]:
        path = args.output / f"shard-{shard['index']}.classes"
        path.write_text(",".join(shard["classes"]) + "\n", encoding="utf-8", newline="\n")
    write_json(args.output / "manifest.json", manifest)


def verify_command(args):
    manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    full, expected = validate_plan(manifest)
    shard_count = len(expected)
    directories = (args.shard0, args.shard1, args.shard2, args.shard3)
    if any(path is None for path in directories[:shard_count]) or any(
        path is not None for path in directories[shard_count:]
    ):
        raise ValueError(f"Provide exactly --shard0 through --shard{shard_count - 1} for this manifest")
    observed = [
        set(read_reports(directory, require_passed=True))
        for directory in directories[:shard_count]
    ]
    result = verified_summary(full, expected, observed)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    write_json(args.output, result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    plan = commands.add_parser("plan")
    plan.add_argument("--baseline", type=Path, required=True)
    plan.add_argument("--baseline-sha", required=True)
    plan.add_argument("--additions", type=Path)
    plan.add_argument("--shard-count", type=int, choices=SUPPORTED_SHARD_COUNTS, default=SHARD_COUNT,
                      help="number of whole-class shards (default: %(default)s)")
    plan.add_argument("--output", type=Path, required=True)
    plan.set_defaults(run=plan_command)
    verify = commands.add_parser("verify")
    verify.add_argument("--manifest", type=Path, required=True)
    verify.add_argument("--shard0", type=Path, required=True)
    verify.add_argument("--shard1", type=Path, required=True)
    verify.add_argument("--shard2", type=Path, help="required only for a four-shard manifest")
    verify.add_argument("--shard3", type=Path, help="required only for a four-shard manifest")
    verify.add_argument("--output", type=Path, required=True)
    verify.set_defaults(run=verify_command)
    args = parser.parse_args()
    try:
        args.run(args)
    except (ValueError, OSError, DecimalException) as error:
        print(f"Android shard inventory: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
