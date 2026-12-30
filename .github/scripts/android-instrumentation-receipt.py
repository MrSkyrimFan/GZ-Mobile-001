#!/usr/bin/env python3
"""Translate one saved AndroidJUnitRunner -w -r stream into an ordinary JUnit receipt."""

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


STATUS = "INSTRUMENTATION_STATUS: "
STATUS_CODE = "INSTRUMENTATION_STATUS_CODE: "
RUN_CODE = "INSTRUMENTATION_CODE: "
TERMINAL = {0: None, -1: "error", -2: "failure", -3: "skipped", -4: "skipped"}


def translate(raw):
    started = set()
    completed = {}
    fields = {}
    stack_lines = []
    capture_stack = False
    runner_codes = []
    declared_totals = set()
    summaries = []
    issues = []

    for line in raw.splitlines():
        if line.startswith(STATUS):
            key, separator, value = line[len(STATUS):].partition("=")
            capture_stack = separator == "=" and key == "stack"
            if capture_stack:
                stack_lines = [value]
            elif separator == "=" and key in {"class", "test", "numtests"}:
                if key in fields:
                    issues.append("Repeated status field " + key)
                fields[key] = value
            continue

        if line.startswith(STATUS_CODE):
            code_text = line[len(STATUS_CODE):].strip()
            class_name = fields.get("class")
            method = fields.get("test")
            total = fields.get("numtests", "")
            if class_name and method and class_name != "null" and method != "null" and "#" not in class_name:
                identity = (class_name, method)
                if total.isdecimal() and int(total) > 0:
                    declared_totals.add(int(total))
                else:
                    issues.append("Missing or invalid test count for " + "#".join(identity))
                if code_text == "1":
                    if identity in started:
                        issues.append("Repeated start for " + "#".join(identity))
                    started.add(identity)
                elif code_text == "2":
                    if identity not in started or identity in completed:
                        issues.append("Progress for a test that is not running: " + "#".join(identity))
                elif code_text in {"0", "-1", "-2", "-3", "-4"}:
                    if identity not in started or identity in completed:
                        issues.append("Unmatched or repeated completion for " + "#".join(identity))
                    else:
                        completed[identity] = (int(code_text), "\n".join(stack_lines))
                else:
                    issues.append("Unexpected test status code " + code_text)
            else:
                issues.append("Unnamed Android instrumentation status " + code_text)
            fields.clear()
            stack_lines = []
            capture_stack = False
            continue

        if line.startswith(RUN_CODE):
            runner_codes.append(line[len(RUN_CODE):].strip())
            capture_stack = False
        elif line.startswith(("INSTRUMENTATION_FAILED:", "INSTRUMENTATION_ABORTED:")):
            issues.append(line)
            capture_stack = False
        elif line.startswith("INSTRUMENTATION_RESULT:"):
            capture_stack = False
        elif capture_stack:
            stack_lines.append(line)
        else:
            summary = re.fullmatch(r"OK \((\d+) tests?\)", line.strip())
            if summary:
                summaries.append(int(summary.group(1)))

    if runner_codes != ["-1"]:
        issues.append("Expected one Android instrumentation result code -1, got " + repr(runner_codes))
    unfinished = started - completed.keys()
    if unfinished:
        issues.append("Tests without a terminal status: " + ", ".join("#".join(x) for x in sorted(unfinished)))
    if not completed or declared_totals != {len(completed)}:
        issues.append("Declared counts do not match completed tests: " + repr(sorted(declared_totals)))
    if summaries != [len(completed)]:
        issues.append("Successful runner summary does not match completed tests: " + repr(summaries))

    suite = ET.Element("testsuite", name="Android ordinary shard")
    verdicts = {"error": 0, "failure": 0, "skipped": 0}
    for (class_name, method), (code, detail) in completed.items():
        case = ET.SubElement(suite, "testcase", classname=class_name, name=method)
        kind = TERMINAL[code]
        if kind:
            verdicts[kind] += 1
            problem = ET.SubElement(case, kind, message=f"Android test status {code}")
            problem.text = re.sub(r"[\x00-\x08\x0b\x0c\x0e-\x1f]", "\ufffd", detail)

    suite.set("tests", str(len(completed)))
    suite.set("errors", str(verdicts["error"] + len(issues)))
    suite.set("failures", str(verdicts["failure"]))
    suite.set("skipped", str(verdicts["skipped"]))
    if issues:
        ET.SubElement(suite, "system-err").text = "\n".join(issues)
    return suite, issues, not issues and not any(verdicts.values())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--raw", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report, issues, passed = translate(args.raw.read_text(encoding="utf-8"))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    ET.indent(report)
    ET.ElementTree(report).write(args.output, encoding="utf-8", xml_declaration=True)
    for issue in issues:
        print(issue, file=sys.stderr)
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
