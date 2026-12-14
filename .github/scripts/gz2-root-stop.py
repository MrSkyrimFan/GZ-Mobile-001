#!/usr/bin/env python3
"""Bound one live GIF native publication interruption to its seed and resumed process."""
import argparse
import hashlib
import json
import re
import subprocess
import sys
import time
from pathlib import Path

SELECTOR = "com.greenezone.gzphotoeditor.GifRootPublishTest#interruptedNativePublicationRecoversTheAcknowledgedTimeline"
READY = "files/gz2-root-phase.json"
RESULT = "files/gz2-root-result.json"
LIMIT = 8 * 1024 * 1024


def sha(data):
    return hashlib.sha256(data).hexdigest()


def call(args, timeout=12):
    return subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)


def cat(package, path):
    result = call(["adb", "shell", "-T", "run-as", package, "cat", path])
    if result.returncode:
        raise RuntimeError("Cannot read " + path + ": " + result.stderr.decode("utf-8", "replace")[-1200:])
    if len(result.stdout) > LIMIT:
        raise RuntimeError("Receipt exceeded its bounded input")
    return result.stdout


def pids(package):
    result = call(["adb", "shell", "-T", "pidof", package])
    if result.returncode not in (0, 1):
        raise RuntimeError("Cannot obtain application PID")
    value = result.stdout.decode().strip()
    if value and not re.fullmatch(r"[0-9]+(?:\s+[0-9]+)*", value):
        raise RuntimeError("Unexpected PID response: " + value)
    return value.split()


def stop(package):
    result = call(["adb", "shell", "-T", "am", "force-stop", package])
    if result.returncode:
        raise RuntimeError("External force-stop failed: " + result.stderr.decode("utf-8", "replace"))
    return result.stdout.decode("utf-8", "replace")


def raw_statuses(text):
    pending = {}
    seen = []
    for line in text.replace("\r", "").splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, value = line[len("INSTRUMENTATION_STATUS: "):].split("=", 1)
            pending[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(": ", 1)[1])
            identity = pending.get("class", "") + "#" + pending.get("test", "")
            seen.append({"selector": identity, "code": code})
            pending = {}
    return seen


def assert_seed_raw(text):
    statuses = raw_statuses(text)
    if statuses != [{"selector": SELECTOR, "code": 1}]:
        raise AssertionError("Seed must have exactly one start and no completed method: " + repr(statuses))
    if re.search(r"(?m)^OK \(", text):
        raise AssertionError("Intentionally interrupted seed unexpectedly completed")
    return statuses


def capture_pending(package, folder, label, ready):
    root = ready["root"]
    if not re.fullmatch(r"gz2-root-state/[A-Za-z0-9_./-]+", root) or ".." in root.split("/"):
        raise AssertionError("Unexpected fixture root")
    data = {}
    for suffix, key in (("", "candidate"), (".save-previous", "previous"), (".save-pending", "marker")):
        value = cat(package, "files/" + root + suffix)
        (folder / (label + "-" + key + ".bin")).write_bytes(value)
        data[key] = value
    marker = json.loads(data["marker"])
    if marker.get("version") != 1:
        raise AssertionError("Unexpected pending marker format")
    hashes = {"candidate": sha(data["candidate"]), "previous": sha(data["previous"]), "marker": sha(data["marker"])}
    if hashes["candidate"] != ready["candidateVersion"] or hashes["previous"] != ready["oldVersion"]:
        raise AssertionError("Actual old/candidate bytes disagree with the fixture")
    if marker.get("previous") != ready["oldVersion"] or marker.get("next") != ready["candidateVersion"]:
        raise AssertionError("Actual pending transaction does not bind both generations")
    return hashes


def seed(args):
    folder = Path(args.receipts)
    folder.mkdir(parents=True, exist_ok=True)
    proof = {"selector": SELECTOR, "package": args.package, "phase": "seed", "ok": False}
    process = None
    stopped = False
    try:
        prior = call(["adb", "shell", "-T", "run-as", args.package, "cat", READY])
        proof["fresh_absence"] = {"returncode": prior.returncode,
                                  "stdout_bytes": len(prior.stdout),
                                  "stderr": prior.stderr.decode("utf-8", "replace")}
        if prior.returncode == 0:
            raise AssertionError("Fresh seed already has a readiness receipt")
        missing = (prior.stdout + prior.stderr).decode("utf-8", "replace")
        if READY not in missing or "No such file or directory" not in missing:
            raise AssertionError("Fresh readiness absence was not proved by the remote shell: " + missing)
        if pids(args.package):
            raise AssertionError("Fresh seed unexpectedly has a running application")
        with (folder / "seed.instrumentation.txt").open("wb") as stdout, (folder / "seed.stderr.txt").open("wb") as stderr:
            command = ["adb", "shell", "-T", "am", "instrument", "-w", "-r", "-e", "class", SELECTOR,
                       "-e", "gz2RootPhase", "seed", args.runner]
            proof["command"] = command
            proof["start_unix_seconds"] = time.time()
            process = subprocess.Popen(command, stdout=stdout, stderr=stderr)
            deadline = time.monotonic() + 180
            ready = None
            while time.monotonic() < deadline:
                candidate = call(["adb", "shell", "-T", "run-as", args.package, "cat", READY], timeout=6)
                if candidate.returncode == 0:
                    if not 0 < len(candidate.stdout) <= LIMIT:
                        raise AssertionError("Invalid readiness receipt size")
                    ready = json.loads(candidate.stdout)
                    (folder / "ready.json").write_bytes(candidate.stdout)
                    break
                if process.poll() is not None:
                    raise AssertionError("Seed instrumentation ended before the pending publication boundary")
                time.sleep(0.4)
            if ready is None:
                raise AssertionError("No native candidate-held receipt within 180 seconds")
            if ready.get("schema") != 1 or ready.get("phase") != "candidate-held" or ready.get("mode") != "seed":
                raise AssertionError("Readiness does not identify the held external seed")
            for name in ("oldVersion", "candidateVersion"):
                if not re.fullmatch(r"[0-9a-f]{64}", ready.get(name, "")):
                    raise AssertionError("Invalid version in readiness")
            if ready["oldVersion"] == ready["candidateVersion"] or ready["candidateRevision"] <= ready["oldRevision"]:
                raise AssertionError("Candidate is not a distinct newer editing generation")
            before = pids(args.package)
            if before != [str(ready["pid"])] or process.poll() is not None:
                raise AssertionError("The exact seed process is not live at the interruption boundary")
            proof["seed_pid"] = ready["pid"]
            proof["before_pids"] = before
            proof["pre_stop"] = capture_pending(args.package, folder, "before", ready)
            proof["force_stop_output"] = stop(args.package)
            stopped = True
            proof["stop_unix_seconds"] = time.time()
            after_deadline = time.monotonic() + 15
            after = pids(args.package)
            while after and time.monotonic() < after_deadline:
                time.sleep(0.2)
                after = pids(args.package)
            proof["after_pids"] = after
            if after:
                raise AssertionError("Seed application remained live after force-stop")
            proof["seed_adb_exit"] = process.wait(timeout=20)
            proof["post_stop"] = capture_pending(args.package, folder, "after", ready)
            if proof["pre_stop"] != proof["post_stop"]:
                raise AssertionError("The stopped pending transaction changed before fresh recovery")
        raw = (folder / "seed.instrumentation.txt").read_text(errors="replace")
        proof["raw_statuses"] = assert_seed_raw(raw)
        proof["expected_interruption"] = True
        proof["ok"] = True
    except BaseException as failure:
        proof["failure"] = type(failure).__name__ + ": " + str(failure)
        raise
    finally:
        if process is not None and process.poll() is None:
            try:
                if not stopped:
                    stop(args.package)
                process.wait(timeout=15)
            except Exception:
                process.terminate()
        (folder / "seed-proof.json").write_text(json.dumps(proof, indent=2) + "\n")
    print(json.dumps({"seed": "verified live interruption", "pid": proof["seed_pid"]}))


def verify(args):
    folder = Path(args.receipts)
    proof = {"phase": "resume", "ok": False}
    try:
        initial = json.loads((folder / "seed-proof.json").read_text())
        ready = json.loads((folder / "ready.json").read_text())
        if not initial.get("ok") or not initial.get("expected_interruption"):
            raise AssertionError("Resume lacks a verified live interruption")
        raw = cat(args.package, RESULT)
        (folder / "result.json").write_bytes(raw)
        result = json.loads(raw)
        if result.get("schema") != 1 or result.get("phase") != "resumed":
            raise AssertionError("Completed resume receipt is absent")
        if result["seedPid"] != ready["pid"] or result["pid"] == result["seedPid"]:
            raise AssertionError("Recovery did not execute in a distinct process")
        if result["oldVersion"] != ready["oldVersion"] or result["candidateVersion"] != ready["candidateVersion"]:
            raise AssertionError("Recovery receipt belongs to another publication")
        if result["recoveredVersion"] != ready["oldVersion"]:
            raise AssertionError("Recovery did not adopt the acknowledged prior generation")
        if not re.fullmatch(r"[0-9a-f]{64}", result["newRootVersion"]) or result["newRootVersion"] in (
                ready["oldVersion"], ready["candidateVersion"]):
            raise AssertionError("Fresh editing did not acknowledge a distinct new generation")
        proof.update(result)
        proof["ok"] = True
    except BaseException as failure:
        proof["failure"] = type(failure).__name__ + ": " + str(failure)
        raise
    finally:
        (folder / "resume-proof.json").write_text(json.dumps(proof, indent=2) + "\n")
    print(json.dumps({"resume": "verified fresh process and acknowledged generation", "pid": proof["pid"]}))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("seed", "verify"))
    parser.add_argument("--package", required=True)
    parser.add_argument("--runner", required=True)
    parser.add_argument("--receipts", required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"com\.greenezone\.gzphotoeditor\.phonetest\.v[0-9]+", args.package):
        parser.error("Unexpected isolated test package")
    if args.runner != args.package + ".test/androidx.test.runner.AndroidJUnitRunner":
        parser.error("Unexpected exact instrumentation runner")
    (seed if args.mode == "seed" else verify)(args)


if __name__ == "__main__":
    main()
