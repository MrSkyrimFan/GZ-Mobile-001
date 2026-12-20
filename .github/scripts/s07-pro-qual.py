#!/usr/bin/env python3
"""Qualify the standalone Pro package journey on one installed signed pair."""

import argparse
import hashlib
import json
import os
import re
import shlex
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlsplit

CLASS = "com.greenezone.gzphotoeditor.AndroidProEmbeddedProjectTest"
CASE = "mountedPackageRetriesFreshDestinationAndReopensWithNoExternalOriginals"
SELECTOR = f"{CLASS}#{CASE}"
PHASE_KEY = "embeddedProProcessPhase"
APP_ID = "com.greenezone.gzphotoeditor.phonetest.v29"
TEST_ID = f"{APP_ID}.test"
RUNNER = f"{TEST_ID}/androidx.test.runner.AndroidJUnitRunner"
STOCK = Path(".github/scripts/android-shard-runner.sh")
RECEIPTS = ("pro-embedded-process-fixture.json", "pro-embedded-process-custody.json")
PHASES = ("ordinary", "seed", "stop", "reopen")
START = "GZ_SHARD_INSTRUMENTATION_START"
END = "GZ_SHARD_INSTRUMENTATION_EXIT="
HEX = r"[0-9a-f]{64}"
STEP_LIMIT = {"ordinary": 22 * 60, "seed": 24 * 60, "stop": 4 * 60, "reopen": 18 * 60}
DRIVER_LIMIT = 75 * 60
GUEST_TEMPLATE = r"""#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
{
    printf 'GZ_SHARD_INSTRUMENTATION_START\n'
    /system/bin/am instrument --user "$1" -w -r -e class "$2" -e embeddedProProcessPhase "$3" "$4"
    result=$?
    printf '\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\n' "$result"
} > "$folder/instrumentation.txt" 2> "$folder/instrumentation.stderr.txt"
printf '%s\n' "$result" > "$folder/terminal.partial" && mv "$folder/terminal.partial" "$folder/terminal.txt"
"""


class QualificationError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise QualificationError(message)


def line(path, value):
    path.write_bytes((str(value) + "\n").encode("utf-8"))


def artifact(path, max_bytes=1024 * 1024):
    require(path.is_file() and 0 < path.stat().st_size <= max_bytes, f"Missing or invalid receipt: {path}")
    return path.read_bytes()


def strict_text(raw):
    return raw.decode("utf-8", errors="strict").replace("\r\n", "\n")


def hash_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def parse_apk_digests(raw):
    rows = {}
    for row in strict_text(raw).splitlines():
        match = re.fullmatch(r"([a-f0-9]{64}) [ *](\S+)", row)
        require(match is not None, "Malformed signed APK digest manifest")
        name = Path(match[2]).name
        require(name in ("app.apk", "test.apk") and name not in rows, "Unexpected or duplicate APK identity")
        rows[name] = match[1]
    require(set(rows) == {"app.apk", "test.apk"}, "Incomplete signed APK digest manifest")
    return rows


def validate_signature(raw, expected_signer):
    rows = strict_text(raw).splitlines()
    schemes = [row for row in rows if row.startswith("Verified using v2 scheme")]
    require(schemes == ["Verified using v2 scheme (APK Signature Scheme v2): true"], "APK v2 signature differs")
    signers = [(match[1], match[2].lower()) for row in rows
               if (match := re.fullmatch(r"Signer #(\d+) certificate SHA-256 digest: ([a-fA-F0-9]{64})", row))]
    require(signers == [("1", expected_signer)], "APK must have the single authorized signer")


def validate_instrumentation(raw, durable):
    events = []
    bundle = {}
    rows = strict_text(raw).splitlines()
    for position, row in enumerate(rows):
        if row.startswith("INSTRUMENTATION_STATUS: "):
            field, sep, value = row.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(sep and field not in bundle, "Malformed or duplicate Android instrumentation status field")
            bundle[field] = value
        elif row.startswith("INSTRUMENTATION_STATUS_CODE:"):
            match = re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", row)
            require(match is not None, "Malformed Android instrumentation status code")
            require(bundle.get("class") == CLASS and bundle.get("test") == CASE and
                    bundle.get("current") == "1" and bundle.get("numtests") == "1",
                    "Instrumentation status has the wrong or incomplete test identity")
            events.append((int(match[1]), position))
            bundle.clear()
        elif row.startswith("INSTRUMENTATION_RESULT:"):
            field, sep, value = row.removeprefix("INSTRUMENTATION_RESULT:").lstrip().partition("=")
            require(sep and field.strip(), "Malformed Android instrumentation result field")
            require(field.strip().casefold() not in {"shortmsg", "longmsg", "error", "failure", "stack"},
                    f"Android instrumentation reported {field}: {value}")
        elif row.startswith(("INSTRUMENTATION_FAILED:", "INSTRUMENTATION_ABORTED:")):
            raise QualificationError("Android instrumentation failed or aborted")
    require(not bundle and [code for code, _ in events] == [1, 0],
            "Expected exactly one start and one passing exact method completion")
    terminals = [(i, row) for i, row in enumerate(rows) if row.startswith("INSTRUMENTATION_CODE:")]
    summaries = [(i, row) for i, row in enumerate(rows) if row.startswith("OK (")]
    require([row for _, row in terminals] == ["INSTRUMENTATION_CODE: -1"],
            "Missing or failed instrumentation terminal")
    require([row for _, row in summaries] == ["OK (1 test)"] and
            not any("FAILURES!!!" in row for row in rows), "Missing or inconsistent one-test Android summary")
    start, passed = (position for _, position in events)
    summary, terminal = summaries[0][0], terminals[0][0]
    require(start < passed < summary < terminal, "Android instrumentation evidence is out of order")
    if durable:
        marks = [(i, row) for i, row in enumerate(rows) if row == START or row.startswith(END)]
        require([row for _, row in marks] == [START, END + "0"], "Missing or failed durable guest markers")
        require(marks[0][0] < start and terminal < marks[1][0],
                "Durable guest markers do not surround the Android instrumentation evidence")


def write_junit(raw, destination, durable):
    validate_instrumentation(raw, durable)
    suite = ET.Element("testsuite", name=CLASS, tests="1", failures="0", errors="0", skipped="0")
    ET.SubElement(suite, "testcase", classname=CLASS, name=CASE)
    ET.ElementTree(suite).write(destination, encoding="utf-8", xml_declaration=True)
    validate_junit(destination)


def validate_junit(path):
    root = ET.fromstring(artifact(path, max_bytes=64 * 1024))
    require(root.tag == "testsuite" and [root.get(attr) for attr in ("tests", "failures", "errors", "skipped")] ==
            ["1", "0", "0", "0"], "JUnit does not report one clean passing method")
    require(len(root) == 1 and root[0].tag == "testcase" and len(root[0]) == 0 and
            root[0].get("classname") == CLASS and root[0].get("name") == CASE,
            "JUnit method or terminal result differs")


def json_object(raw, keys):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, f"Duplicate JSON field: {key}")
            result[key] = value
        return result

    result = json.loads(raw.decode("utf-8", errors="strict"), object_pairs_hook=unique)
    require(isinstance(result, dict) and set(result) == set(keys), "Unexpected seed evidence schema")
    return result


def validate_seed(marker_bytes, custody_bytes):
    marker = json_object(marker_bytes, ("pid", "name", "assets", "native", "photo", "photoSha",
                                        "resetPhoto", "resetSha", "art"))
    proof = json_object(custody_bytes, ("receiptSha", "id", "version", "payloadSha"))
    pid = marker["pid"]
    require(type(pid) is int and 1 < pid <= 2 ** 31 - 1, "Invalid seed process identity")
    name = marker["name"]
    require(isinstance(name, str) and re.fullmatch(r"Portable Pro [0-9]{10}", name),
            "Seed name does not belong to the qualified Pro fixture")
    assets = marker["assets"]
    require(isinstance(assets, str) and assets == assets.strip() and
            0 < len(assets) <= 256 and assets.isprintable(), "Invalid seed assets")
    for key in ("photo", "resetPhoto"):
        value = marker[key]
        uri = urlsplit(value) if isinstance(value, str) else None
        require(uri is not None and uri.scheme == "content" and uri.netloc and uri.path and not uri.fragment,
                f"Invalid managed seed URI: {key}")
    for digest in (marker["native"], marker["photoSha"], marker["resetSha"], marker["art"], *(
            proof[k] for k in ("receiptSha", "version", "payloadSha"))):
        require(isinstance(digest, str) and re.fullmatch(HEX, digest), "Invalid seed custody digest")
    require(isinstance(proof["id"], str) and str(uuid.UUID(proof["id"])) == proof["id"],
            "Invalid named project identity in seed custody")
    require(proof["receiptSha"] == hashlib.sha256(marker_bytes).hexdigest() and
            proof["version"] == proof["payloadSha"] == marker["native"], "Seed receipt/custody binding disagrees")
    return pid


@dataclass(frozen=True)
class Inputs:
    api: int
    apk: Path
    test_apk: Path
    methods: Path
    receipts: Path
    digests: dict
    signer: str


@dataclass(frozen=True)
class Process:
    uid: int
    pid: int
    name: str


def parse_processes(raw):
    rows = strict_text(raw).splitlines()
    require(rows and rows[0].split() == ["UID", "PID", "NAME"], "Unrecognized Android process listing")
    result = []
    pids = set()
    for row in rows[1:]:
        fields = row.split(maxsplit=2)
        require(len(fields) == 3 and fields[0].isdecimal() and fields[1].isdecimal(), "Ambiguous Android process row")
        uid, pid = map(int, fields[:2])
        require(pid > 0 and pid not in pids, "Invalid or duplicate Android process ID")
        pids.add(pid)
        result.append(Process(uid, pid, fields[2]))
    require(result, "Android process listing has no rows")
    return result


def active_matches(rows, uid, package):
    return [row for row in rows if row.uid == uid and
            (row.name == package or row.name.startswith(package + ":"))]


def exact_main_pids(rows, uid):
    return {row.pid for row in rows if row.uid == uid and row.name == APP_ID}


def before_stop(rows, seed_pid, uid):
    owner_pids = exact_main_pids(rows, uid)
    at_seed = [row for row in rows if row.pid == seed_pid]
    if owner_pids == {seed_pid} and at_seed == [Process(uid, seed_pid, APP_ID)]:
        return "live seed"
    require(not owner_pids and not at_seed, "Seed process ownership is ambiguous")
    return "seed already absent"


def run_command(command, timeout, env):
    try:
        return subprocess.run(command, input=b"", stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              timeout=timeout, check=False, env=env)
    except subprocess.TimeoutExpired as error:
        return subprocess.CompletedProcess(command, 124, error.stdout or b"", error.stderr or b"")


class Driver:
    def __init__(self, inputs, execute=run_command, clock=time.monotonic, pause=time.sleep):
        self.inputs = inputs
        self.execute = execute
        self.clock = clock
        self.pause = pause
        self.deadline = clock() + DRIVER_LIMIT
        self.phase_deadline = self.deadline
        self.env = os.environ.copy()
        self.env.pop("GZ_RUN_PHOTO_RECOVERY", None)
        serial = self.env.get("ANDROID_SERIAL", "emulator-5554")
        require(serial == "emulator-5554", "Select only the approved emulator-5554")
        self.env.update(ANDROID_SERIAL=serial, GZ_SHARD_API=str(inputs.api))
        self.user = None
        self.app_uid = None
        self.test_uid = None
        self.installed = None
        self.root = inputs.receipts
        self.states = {phase: "not-started" for phase in PHASES}

    def invoke(self, command, timeout):
        left = min(self.deadline, self.phase_deadline) - self.clock()
        require(left >= 1, "Qualification deadline expired")
        return self.execute(command, min(timeout, left), self.env)

    def adb(self, *arguments, timeout=10):
        return self.invoke(["adb", "-s", "emulator-5554", *arguments], timeout)

    def shell(self, *arguments, timeout=10):
        return self.adb("shell", "-T", "-n", shlex.join(arguments), timeout=timeout)

    @staticmethod
    def ok(result, label):
        require(result.returncode == 0 and not result.stderr.strip(),
                f"{label} failed or was ambiguous (exit {result.returncode}): {result.stderr[:500]!r}")
        return result.stdout

    def status(self):
        line(self.root / "phase-status.tsv", "phase\tstate\n" + "\n".join(
            f"{phase}\t{self.states[phase]}" for phase in PHASES))

    def phase(self, name, action):
        self.phase_deadline = min(self.deadline, self.clock() + STEP_LIMIT[name])
        self.states[name] = "started"
        self.status()
        directory = self.root / name
        directory.mkdir()
        try:
            value = action(directory)
            self.states[name] = "pass"
            self.status()
            return value
        except Exception as error:
            self.states[name] = "fail"
            index = PHASES.index(name)
            for later in PHASES[index + 1:]:
                self.states[later] = f"skipped after {name} failure"
            try:
                line(directory / "failure.txt", str(error))
                self.status()
            except OSError as receipt_error:
                error.add_note(f"Could not preserve failure receipt: {receipt_error}")
            raise

    def observe_install(self, directory):
        observed_user = strict_text(self.ok(self.shell("cmd", "activity", "get-current-user", timeout=8),
                                            "Installed user")).strip()
        require(observed_user.isdecimal() and len(observed_user) <= 5, "Invalid installed Android user")
        user = int(observed_user)
        if self.user is not None:
            require(self.user == user, "Active Android user changed after install")
        snapshot = []
        for package, name in ((APP_ID, "app.apk"), (TEST_ID, "test.apk")):
            listings = self.ok(self.shell("pm", "list", "packages", "-U", "--user", observed_user, package),
                               "Installed package UID")
            uids = [int(match[1]) for row in strict_text(listings).splitlines()
                    if (match := re.fullmatch(rf"package:{re.escape(package)} uid:(\d+)", row))]
            require(len(uids) == 1 and uids[0] // 100000 == user and uids[0] % 100000 >= 10000,
                    "Missing unique installed package UID for the active user")
            paths = self.ok(self.shell("pm", "path", "--user", observed_user, package, timeout=8),
                            "Installed APK path")
            match = re.fullmatch(r"package:(/data/app/(?:[A-Za-z0-9_.+=~-]+/)+base\.apk)\n?",
                                 strict_text(paths))
            require(match and not {".", ".."}.intersection(match[1].split("/")),
                    "Expected one exact installed base APK")
            installed_path = match[1]
            content = self.ok(self.shell("sha256sum", installed_path, timeout=30), "Installed APK digest")
            digest = re.fullmatch(rf"({HEX})  {re.escape(installed_path)}\s*", strict_text(content))
            require(digest and digest[1] == self.inputs.digests[name], "Installed bytes differ from signed input")
            snapshot.append((package, uids[0], installed_path, digest[1]))
        require(snapshot[0][1] != snapshot[1][1], "Application and test unexpectedly share an installed UID")
        witness = [f"user\t{user}"] + ["\t".join(map(str, row)) for row in snapshot]
        line(directory / "installed-apks.tsv", "\n".join(witness))
        if self.installed is None:
            self.user = user
            self.app_uid, self.test_uid = snapshot[0][1], snapshot[1][1]
            self.installed = snapshot
        else:
            require(self.installed == snapshot, "Installation changed across S07 phase boundaries")

    def ordinary(self, directory):
        seconds = STEP_LIMIT["ordinary"] - 25
        command = ["timeout", "--kill-after=20s", str(seconds), "bash", str(STOCK),
                   "--methods", str(self.inputs.methods), "--receipts", str(directory),
                   "--with-recovery", "false", "--durable-guest", str(self.inputs.api == 35).lower(),
                   "--apk", str(self.inputs.apk), "--test-apk", str(self.inputs.test_apk)]
        result = self.invoke(command, STEP_LIMIT["ordinary"])
        (directory / "driver.stdout.txt").write_bytes(result.stdout)
        (directory / "driver.stderr.txt").write_bytes(result.stderr)
        line(directory / "driver-exit-code.txt", result.returncode)
        require(result.returncode == 0, f"Stock ordinary runner failed (exit {result.returncode})")
        require(artifact(directory / "methods.csv") == (SELECTOR + "\n").encode(), "Stock ordinary selector differs")
        require(artifact(directory / "packages.txt") == f"{APP_ID}\n{TEST_ID}\n{RUNNER}\n".encode(),
                "Stock runner package tuple differs")
        require(strict_text(artifact(directory / "api-level.txt")).strip() == str(self.inputs.api) and
                strict_text(artifact(directory / "heap.txt")).strip() == ("256m" if self.inputs.api == 29 else "192m"),
                "Stock tier or heap receipt differs")
        require(parse_apk_digests(artifact(directory / "apks.sha256")) == self.inputs.digests,
                "Stock signed APK digests differ")
        for apk in ("app", "test"):
            validate_signature(artifact(directory / f"{apk}-signature.txt"), self.inputs.signer)
            output = strict_text(artifact(directory / f"{apk}-install.txt")).splitlines()
            require(output.count("Success") == 1 and not any("Failure" in row for row in output),
                    f"{apk} lacks one successful install")
        expected = ["ordinary.exit-code.txt", "ordinary.capture-exit-code.txt", "ordinary.guest-exit-proof.txt"]
        if self.inputs.api == 35:
            expected += ["guest-dispatch.exit-code.txt", "guest-terminal.txt"]
        for filename in expected:
            require(artifact(directory / filename) == b"0\n", f"Stock ordinary receipt failed: {filename}")
        require(artifact(directory / "runner-status.txt") == b"ordinary=0\nrecovery=not-requested\n",
                "Stock ordinary/recovery verdict differs")
        write_junit(artifact(directory / "ordinary.instrumentation.txt"), directory / "junit.xml",
                    durable=self.inputs.api == 35)

    def processes(self):
        return parse_processes(self.ok(self.shell("ps", "-A", "-o", "UID,PID,NAME"), "Exact guest process listing"))

    def process_rows(self, path, rows, sample, extra_pid=None):
        allowed = active_matches(rows, self.app_uid, APP_ID) + active_matches(rows, self.test_uid, TEST_ID)
        if extra_pid is not None:
            allowed += [process for process in rows if process.pid == extra_pid and process not in allowed]
        with path.open("a", encoding="utf-8") as log:
            log.write(f"{sample}\tobservation\n")
            for process in allowed:
                log.write(f"{sample}\t{process.uid}\t{process.pid}\t{process.name}\n")

    def probe_proof_absent(self):
        script = ('for name do path="files/$name"; '
                  '[ ! -e "$path" ] && [ ! -L "$path" ] || exit 1; done; printf "absent\n"')
        result = self.shell("run-as", APP_ID, "--user", str(self.user), "/system/bin/sh", "-c", script,
                            "s07-proof", *RECEIPTS)
        require(self.ok(result, "Pre-seed proof absence") == b"absent\n", "Stale seed custody")

    def read_proof(self, directory):
        directory.mkdir()
        retained = []
        for name in RECEIPTS:
            result = self.adb("exec-out", "run-as", APP_ID, "--user", str(self.user), "cat", "files/" + name)
            (directory / name).write_bytes(result.stdout)
            retained.append(self.ok(result, f"Read exact {name}"))
        return tuple(retained), validate_seed(*retained)

    @staticmethod
    def verify_and_retain_script_transfer(verify, receipts):
        first_error = None
        try:
            verify()
        except (QualificationError, UnicodeError) as error:
            first_error = error
        for path, raw in receipts:
            try:
                path.write_bytes(raw)
            except OSError as error:
                if first_error is None:
                    first_error = error
                else:
                    first_error.add_note(f"Could not retain {path.name}: {error}")
        if first_error is not None:
            raise first_error

    def external(self, phase, directory):
        require(phase in ("seed", "reopen"), "Invalid external instrumentation phase")
        executables = self.ok(self.adb("shell", "-T", "-n", "command -v setsid && command -v am"),
                              f"{phase} durable guest launcher admission")
        require(strict_text(executables).splitlines() == ["/system/bin/setsid", "/system/bin/am"],
                "The stock durable guest executables are unavailable")
        remote = strict_text(self.ok(self.shell("mktemp", "-d", "/data/local/tmp/gz-s07.XXXXXXXX"),
                                     f"{phase} private guest folder")).strip()
        require(re.fullmatch(r"/data/local/tmp/gz-s07\.[A-Za-z0-9]{8}", remote), "Invalid private guest folder")
        line(directory / "guest-path.txt", remote)
        script = directory / "guest-instrumentation.sh"
        script_bytes = GUEST_TEMPLATE.encode("utf-8")
        script.write_bytes(script_bytes)
        guest_script = remote + "/instrument.sh"

        pushed = self.adb("push", str(script), guest_script, timeout=15)

        def verify_push():
            require(pushed.returncode == 0,
                    f"Push exact guest command failed (exit {pushed.returncode}): {pushed.stderr[:500]!r}")
            reports = [row for stream in (pushed.stdout, pushed.stderr)
                       for row in strict_text(stream).splitlines() if row.strip()]
            summary = re.escape(f"{script}: 1 file pushed, 0 skipped.")
            rate = (r"(?: [0-9]+(?:\.[0-9]+)? (?:[kKMGT]?B|bytes)/s "
                    rf"\({len(script_bytes)} bytes in [0-9]+(?:\.[0-9]+)?s\))?")
            require(not reports or (len(reports) == 1 and re.fullmatch(summary + rate, reports[0])),
                    "Push exact guest command returned ambiguous transfer output")

        self.verify_and_retain_script_transfer(verify_push, (
            (directory / "script-push.stdout.txt", pushed.stdout),
            (directory / "script-push.stderr.txt", pushed.stderr),
            (directory / "script-push.exit-code.txt", f"{pushed.returncode}\n".encode("ascii")),
        ))

        readback = self.adb("exec-out", "cat", guest_script, timeout=15)

        def verify_readback():
            require(self.ok(readback, "Read exact guest command") == script_bytes,
                    "Guest command readback differs from the requested script")

        self.verify_and_retain_script_transfer(verify_readback, (
            (directory / "script-readback.sh", readback.stdout),
            (directory / "script-readback.stderr.txt", readback.stderr),
            (directory / "script-readback.exit-code.txt", f"{readback.returncode}\n".encode("ascii")),
        ))

        argv = shlex.join(["setsid", "/system/bin/sh", guest_script, str(self.user),
                           SELECTOR, phase, RUNNER])
        command = f"{argv} </dev/null >{shlex.quote(remote + '/launcher.txt')} 2>&1 &"
        result = self.adb("shell", "-T", "-n", command)
        (directory / "dispatch.stdout.txt").write_bytes(result.stdout)
        (directory / "dispatch.stderr.txt").write_bytes(result.stderr)
        line(directory / "transport-exit-code.txt", result.returncode)
        seen = set()
        observed = directory / "processes.tsv"
        line(observed, "sample\tuid\tpid\tname")
        terminal = shlex.quote(remote + "/terminal.txt")
        poll = f"if [ -s {terminal} ]; then printf 'complete\\n'; else printf 'pending\\n'; fi"
        iteration = 0
        first_error = None
        try:
            self.ok(result, f"One {phase} guest dispatch")
            capture_deadline = self.phase_deadline - 75
            while True:
                require(self.clock() < capture_deadline, f"{phase} guest terminal timed out")
                processes = self.processes()
                seen.update(exact_main_pids(processes, self.app_uid))
                self.process_rows(observed, processes, iteration)
                witness = self.ok(self.adb("shell", "-T", "-n", poll), f"{phase} durable terminal poll")
                require(witness in (b"complete\n", b"pending\n"), "Unrecognized durable terminal state")
                if witness == b"complete\n":
                    break
                iteration += 1
                self.pause(2)
        except Exception as error:
            first_error = error
        for guest, local in (("instrumentation.txt", "instrumentation.txt"),
                             ("instrumentation.stderr.txt", "instrumentation.stderr.txt"),
                             ("terminal.txt", "exit-code.txt")):
            try:
                result = self.adb("exec-out", "cat", remote + "/" + guest, timeout=15)
                (directory / local).write_bytes(result.stdout)
                (directory / (local + ".retrieval-stderr")).write_bytes(result.stderr)
                self.ok(result, f"Read {phase} {guest}")
            except Exception as error:
                if first_error is None:
                    first_error = error
                else:
                    first_error.add_note(str(error))
        if first_error is not None:
            raise first_error
        require(artifact(directory / "exit-code.txt") == b"0\n", f"{phase} guest process failed")
        write_junit(artifact(directory / "instrumentation.txt"), directory / "junit.xml", durable=True)
        return seen

    def stop(self, directory, observed_seed_pids):
        before, pid = self.read_proof(directory / "before")
        require(pid in observed_seed_pids, "Seed marker does not belong to an application PID observed during seed")
        processes = self.processes()
        observed = directory / "processes.tsv"
        line(observed, "sample\tuid\tpid\tname")
        self.process_rows(observed, processes, "before", pid)
        outcome = before_stop(processes, pid, self.app_uid)
        line(directory / "pid-chain.txt", f"seed={pid}\tbefore={outcome}")
        result = self.shell("am", "force-stop", "--user", str(self.user), APP_ID, timeout=12)
        (directory / "force-stop.stdout.txt").write_bytes(result.stdout)
        (directory / "force-stop.stderr.txt").write_bytes(result.stderr)
        line(directory / "force-stop.exit-code.txt", result.returncode)
        require(self.ok(result, "One same-user package stop") == b"", "Package stop returned unusual output")
        for sample in range(6):
            processes = self.processes()
            self.process_rows(observed, processes, f"after-{sample}", pid)
            if not active_matches(processes, self.app_uid, APP_ID):
                break
            if sample < 5:
                self.pause(1)
        require(not active_matches(processes, self.app_uid, APP_ID), "App package processes survived stop")
        require(all(row.pid != pid for row in processes), "Cannot prove the seed PID absent")
        after, after_pid = self.read_proof(directory / "after")
        require(before == after and after_pid == pid, "Exact seed bytes changed across stop")
        line(directory / "pid-chain.txt", f"seed={pid}\tbefore={outcome}\tafter=app absent")
        self.observe_install(directory)
        return pid, outcome

    def run(self):
        self.root.mkdir(parents=True, exist_ok=True)
        require(not any((self.root / phase).exists() for phase in PHASES) and
                not (self.root / "phase-status.tsv").exists(), "S07 receipt directory already has phase state")
        self.status()
        self.phase("ordinary", self.ordinary)

        def seed(directory):
            self.observe_install(directory)
            self.probe_proof_absent()
            return self.external("seed", directory)

        observed_seed_pids = self.phase("seed", seed)
        seed_pid, outcome = self.phase("stop", lambda directory: self.stop(directory, observed_seed_pids))

        def reopen(directory):
            self.external("reopen", directory)
            self.observe_install(directory)
            # The selected reopen method itself compares Process.myPid() with the retained seed PID.
            line(self.root / "stop/pid-chain.txt",
                 f"seed={seed_pid}\tbefore={outcome}\tafter=app absent\treopen=distinct PID asserted by passing fixture")

        self.phase("reopen", reopen)


def parse_inputs(args):
    methods = args.methods.resolve()
    require(artifact(methods) == (SELECTOR + "\n").encode(), "Expected the sole approved S07 selector")
    parent = methods.parent
    app, test = args.apk.resolve(), args.test_apk.resolve()
    digests = parse_apk_digests(artifact(parent / "apks.sha256"))
    require((app.name, test.name) == ("app.apk", "test.apk") and
            {"app.apk": hash_file(app), "test.apk": hash_file(test)} == digests, "Signed input bytes differ")
    require(artifact(parent / "packages.txt") == f"{APP_ID}\n{TEST_ID}\n{RUNNER}\n".encode(),
            "Signed package and runner tuple differs")
    signer = strict_text(artifact(parent / "app-signer.txt")).strip().lower()
    require(re.fullmatch(HEX, signer) and artifact(parent / "app-signer.txt") ==
            artifact(parent / "test-signer.txt"), "Signed pair must have one matching SHA-256 signer")
    return Inputs(int(args.api), app, test, methods, args.receipts.resolve(), digests, signer)


def self_test():
    """Exercise the real orchestration with a deterministic command-only fake."""
    import tempfile
    from unittest.mock import patch

    # Stock android-shard-runner.sh writes this printf format with recovery disabled.
    stock_status = b"ordinary=%s\nrecovery=%s\n" % (b"0", b"not-requested")

    def output(pid=401, reopen_pid=402, mode="ok", api=35, runner_status=None, receipt_faults=()):
        class Guest:
            user = "0"
            app = 10301
            test = 10302
            now = 100.0
            work = None
            guest_count = 0
            marker_reads = 0
            processes_dead = False

            def __init__(self, inputs):
                self.inputs = inputs
                self.calls = []
                self.script_calls = []
                self.remote = ""
                marker_pid = pid + 1 if mode == "stale-seed-pid" else pid
                name = "Portable Pro x123456789" if mode == "invalid-seed-name" else "Portable Pro 0123456789"
                marker = dict(pid=marker_pid, name=name, assets="owned-test-batch", native="a" * 64,
                              photo="content://test/one", photoSha="b" * 64,
                              resetPhoto="content://test/two", resetSha="c" * 64, art="d" * 64)
                self.marker = json.dumps(marker, sort_keys=True).encode()
                self.proof = json.dumps(dict(receiptSha=hashlib.sha256(self.marker).hexdigest(),
                                             id="bbfe0000-0000-0000-0000-000000000014",
                                             version="a" * 64, payloadSha="a" * 64), sort_keys=True).encode()

            def pause(self, seconds):
                self.now += seconds

            @staticmethod
            def installed_path(package):
                if mode == "salted-path":
                    return f"/data/app/~~Ab9_z-x==/{package}-Zx1_a-Y==/base.apk"
                return f"/data/app/{package}/base.apk"

            @staticmethod
            def raw(durable, mode="ok"):
                bundle = (f"INSTRUMENTATION_STATUS: class={CLASS}\n"
                          "INSTRUMENTATION_STATUS: current=1\n"
                          "INSTRUMENTATION_STATUS: numtests=1\n"
                          f"INSTRUMENTATION_STATUS: test={CASE}\n")
                val = (bundle + "INSTRUMENTATION_STATUS_CODE: 1\n" + bundle +
                       "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n")
                if mode == "partial":
                    val = bundle + "INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_CODE: -1\n"
                if mode == "skip":
                    val = val.replace("INSTRUMENTATION_STATUS_CODE: 0", "INSTRUMENTATION_STATUS_CODE: -3")
                if mode == "early-summary":
                    val = val.replace("OK (1 test)\n", "").replace(
                        "INSTRUMENTATION_STATUS_CODE: 1\n",
                        "INSTRUMENTATION_STATUS_CODE: 1\nOK (1 test)\n")
                if mode == "early-terminal":
                    val = val.replace("INSTRUMENTATION_CODE: -1\n", "").replace(
                        "INSTRUMENTATION_STATUS_CODE: 1\n",
                        "INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_CODE: -1\n")
                if mode == "failed-result":
                    val = val.replace("INSTRUMENTATION_CODE: -1\n",
                                      "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\n"
                                      "INSTRUMENTATION_CODE: -1\n")
                if durable:
                    val = START + "\n" + val + END + "0\n"
                return val.encode()

            def invoke(self, cmd, timeout, env):
                assert timeout > 0 and env["ANDROID_SERIAL"] == "emulator-5554"
                result = lambda rc=0, out=b"", err=b"": subprocess.CompletedProcess(cmd, rc, out, err)
                if cmd[0] == "timeout":
                    self.calls.append("ordinary")
                    assert cmd.count("--apk") == 1 and cmd.count("--test-apk") == 1
                    assert cmd[cmd.index("--with-recovery") + 1] == "false" and "GZ_RUN_PHOTO_RECOVERY" not in env
                    assert cmd[cmd.index("--durable-guest") + 1] == str(api == 35).lower()
                    folder = Path(cmd[cmd.index("--receipts") + 1])
                    for name, val in {
                        "methods.csv": SELECTOR, "packages.txt": f"{APP_ID}\n{TEST_ID}\n{RUNNER}",
                        "api-level.txt": api, "heap.txt": "256m" if api == 29 else "192m",
                        "ordinary.exit-code.txt": 0, "ordinary.capture-exit-code.txt": 0,
                        "ordinary.guest-exit-proof.txt": 0, "guest-dispatch.exit-code.txt": 0,
                        "guest-terminal.txt": 0,
                        "apks.sha256": inputs.digests["app.apk"] + "  app.apk\n" +
                                       inputs.digests["test.apk"] + "  test.apk",
                    }.items():
                        line(folder / name, val)
                    status = stock_status if runner_status is None else runner_status
                    (folder / "runner-status.txt").write_bytes(status)
                    for kind in ("app", "test"):
                        line(folder / f"{kind}-install.txt", "Success")
                        line(folder / f"{kind}-signature.txt",
                             "Verified using v2 scheme (APK Signature Scheme v2): true\n"
                             f"Signer #1 certificate SHA-256 digest: {inputs.signer}")
                    raw_mode = {"ordinary-partial": "partial", "ordinary-early-summary": "early-summary",
                                "ordinary-failed-result": "failed-result"}.get(mode, "ok")
                    (folder / "ordinary.instrumentation.txt").write_bytes(self.raw(api == 35, raw_mode))
                    return result(31 if mode == "ordinary-fail" else 0)
                assert cmd[:3] == ["adb", "-s", "emulator-5554"]
                if cmd[3] == "push":
                    assert cmd[5] == self.remote + "/instrument.sh"
                    self.script_bytes = Path(cmd[4]).read_bytes()
                    assert self.script_bytes.startswith(b"#!/system/bin/sh\n")
                    self.script_calls.append(("push", self.remote))
                    summary = f"{cmd[4]}: 1 file pushed, 0 skipped."
                    speed = "12.4" if api == 29 else "7.5"
                    report = f"{summary} {speed} MB/s ({len(self.script_bytes)} bytes in 0.000s)\n".encode()
                    code = 19 if mode == "push-failed" else 0
                    out = (summary + "\n").encode() if mode == "push-brief" else b""
                    err = {
                        "push-report": report,
                        "push-failed": report + b"adb: transfer failed\n",
                        "push-ambiguous": report + b"adb: extra output\n",
                    }.get(mode, b"")
                    self.push_receipt = (code, out, err)
                    return result(code, out, err)
                if cmd[3:5] == ["exec-out", "cat"]:
                    leaf = cmd[5].rsplit("/", 1)[1]
                    if leaf == "instrument.sh":
                        assert cmd[5] == self.remote + "/instrument.sh"
                        self.script_calls.append(("readback", self.remote))
                        if mode == "script-readback-missing":
                            return result(1, err=b"cat: script missing\n")
                        if mode == "script-readback-different" or (
                                mode == "reopen-readback-different" and self.guest_count == 2):
                            return result(out=b"!" + self.script_bytes[1:])
                        return result(out=self.script_bytes)
                    if leaf == "instrumentation.txt":
                        raw_mode = {"seed-skipped": "skip", "seed-early-terminal": "early-terminal",
                                    "seed-failed-result": "failed-result"}.get(mode, "ok")
                        return result(out=self.raw(True, raw_mode))
                    if leaf == "instrumentation.stderr.txt":
                        return result()
                    if leaf == "terminal.txt":
                        return result(out=b"3\n" if mode == "seed-fail" else b"0\n")
                if cmd[3:5] == ["exec-out", "run-as"]:
                    assert cmd[5:9] == [APP_ID, "--user", self.user, "cat"]
                    self.marker_reads += 1
                    if cmd[9].endswith("process-fixture.json"):
                        if mode == "changed-proof" and self.marker_reads > 2:
                            return result(out=self.marker + b"\n")
                        return result(out=self.marker)
                    if mode == "bad-proof":
                        return result(out=self.proof.replace(b"a" * 64, b"e" * 64, 1))
                    return result(out=self.proof)
                assert cmd[3:6] == ["shell", "-T", "-n"]
                command = cmd[6]
                argv = shlex.split(command)
                if argv[:3] == ["cmd", "activity", "get-current-user"]:
                    return result(out=b"0\n")
                if argv[:3] == ["pm", "list", "packages"]:
                    package = argv[-1]
                    return result(out=f"package:{package} uid:{self.app if package == APP_ID else self.test}\n".encode())
                if argv[:2] == ["pm", "path"]:
                    path = self.installed_path(argv[-1])
                    paths = f"package:{path}\n"
                    if mode == "split-apk":
                        paths += f"package:{Path(path).parent.as_posix()}/split_config.en.apk\n"
                    if mode == "ambiguous-base":
                        paths += f"package:{path.replace('/base.apk', '-other/base.apk')}\n"
                    return result(out=paths.encode())
                if argv[0] == "sha256sum":
                    require(argv[1] in (self.installed_path(APP_ID), self.installed_path(TEST_ID)),
                            "Fake received an unexpected installed APK path")
                    name = "test.apk" if argv[1] == self.installed_path(TEST_ID) else "app.apk"
                    sha = inputs.digests[name]
                    if mode == "changed-install" and self.processes_dead:
                        sha = "e" * 64
                    return result(out=f"{sha}  {argv[1]}\n".encode())
                if argv[:2] == ["run-as", APP_ID] and argv[4:6] == ["/system/bin/sh", "-c"]:
                    return result(1 if mode == "stale-proof" else 0, b"absent\n")
                if command == "command -v setsid && command -v am":
                    return result(out=b"/system/bin/setsid\n/system/bin/am\n")
                if argv[0] == "mktemp":
                    self.guest_count += 1
                    self.remote = f"/data/local/tmp/gz-s07.1234567{self.guest_count}"
                    return result(out=(self.remote + "\n").encode())
                if argv[0] == "setsid":
                    assert argv[1:3] == ["/system/bin/sh", self.remote + "/instrument.sh"]
                    assert argv[3:5] == [self.user, SELECTOR] and argv[6] == RUNNER
                    assert self.script_calls[-2:] == [("push", self.remote), ("readback", self.remote)]
                    self.work = argv[5]
                    directory = self.inputs.receipts / self.work
                    _, pushed_stdout, pushed_stderr = self.push_receipt
                    assert (directory / "script-push.stdout.txt").read_bytes() == pushed_stdout
                    assert (directory / "script-push.stderr.txt").read_bytes() == pushed_stderr
                    assert (directory / "script-push.exit-code.txt").read_bytes() == b"0\n"
                    assert (directory / "script-readback.sh").read_bytes() == self.script_bytes
                    assert (directory / "script-readback.stderr.txt").read_bytes() == b""
                    assert (directory / "script-readback.exit-code.txt").read_bytes() == b"0\n"
                    self.calls.append(self.work)
                    if mode == "deadline":
                        self.now += STEP_LIMIT["seed"]
                    return result(124 if mode == "ambiguous-dispatch" else 0)
                if argv[0] == "if":
                    return result(out=b"complete\n")
                if argv[0] == "ps":
                    table = "UID PID NAME\n0 1 init\n"
                    if self.work == "reopen":
                        table += f"{self.app} {reopen_pid} {APP_ID}\n"
                    elif not self.processes_dead:
                        if self.marker_reads and mode == "ambiguous-stop":
                            table += f"{self.app} {pid} {APP_ID}:sibling\n"
                        elif not self.marker_reads or mode != "already-absent":
                            table += f"{self.app} {pid} {APP_ID}\n"
                    return result(out=table.encode())
                if argv[:2] == ["am", "force-stop"]:
                    assert argv[2:] == ["--user", self.user, APP_ID]
                    self.calls.append("stop")
                    if mode == "failed-stop":
                        return result(22, err=b"stop failed")
                    self.processes_dead = mode != "still-running"
                    return result()
                raise AssertionError(f"Unexpected fake command: {cmd}")

        with tempfile.TemporaryDirectory(prefix="gz-s07-offline-") as folder:
            root = Path(folder)
            inputs = Inputs(api, root / "app.apk", root / "test.apk", root / "methods.csv", root / "receipts",
                            {"app.apk": "1" * 64, "test.apk": "2" * 64}, "9" * 64)
            fake = Guest(inputs)
            failure = None
            failed_seed = inputs.receipts / "seed"
            write_errors = {name: OSError(f"Injected receipt write failure: {name}") for name in receipt_faults}
            receipt_calls = []
            write_bytes = Path.write_bytes

            def record_receipt(path, payload):
                if path.parent == failed_seed and path.name.startswith(("script-push.", "script-readback.")):
                    receipt_calls.append((path.name, payload))
                    if path.name in write_errors:
                        raise write_errors[path.name]
                return write_bytes(path, payload)

            with patch.object(Path, "write_bytes", record_receipt):
                try:
                    Driver(inputs, execute=fake.invoke, clock=lambda: fake.now, pause=fake.pause).run()
                except (QualificationError, OSError) as error:
                    failure = error
            expect = not receipt_faults and mode in ("ok", "already-absent", "salted-path", "push-report", "push-brief")
            assert (failure is None) == expect, (mode, str(failure), fake.calls)
            assert fake.calls.count("ordinary") == 1, fake.calls
            assert fake.calls.count("seed") <= 1 and fake.calls.count("reopen") <= 1, fake.calls
            if runner_status is not None:
                assert str(failure) == "Stock ordinary/recovery verdict differs", (mode, failure)
                assert fake.calls == ["ordinary"], (mode, fake.calls)
                assert not (inputs.receipts / "ordinary" / "junit.xml").exists(), mode
            if receipt_faults:
                if mode in script_failures:
                    expected_error, _, expect_readback = script_failures[mode]
                    assert isinstance(failure, QualificationError) and str(failure).startswith(expected_error)
                    secondary_faults = receipt_faults
                else:
                    assert failure is write_errors[receipt_faults[0]], failure
                    expect_readback = True
                    secondary_faults = receipt_faults[1:]
                assert failure.__notes__ == [
                    f"Could not retain {name}: {write_errors[name]}" for name in secondary_faults
                ], failure
                assert fake.calls == ["ordinary"], (mode, fake.calls)
                transfers = [("push", fake.remote)]
                if expect_readback:
                    transfers.append(("readback", fake.remote))
                assert fake.script_calls == transfers, (mode, fake.script_calls)
                assert not (failed_seed / "transport-exit-code.txt").exists()
                code, out, err = fake.push_receipt
                expected_writes = [
                    ("script-push.stdout.txt", out),
                    ("script-push.stderr.txt", err),
                    ("script-push.exit-code.txt", f"{code}\n".encode("ascii")),
                ]
                if expect_readback:
                    returned = fake.script_bytes
                    err = b""
                    code = b"0\n"
                    if mode == "script-readback-missing":
                        returned, err, code = b"", b"cat: script missing\n", b"1\n"
                    elif mode == "script-readback-different":
                        returned = b"!" + returned[1:]
                    expected_writes += [
                        ("script-readback.sh", returned),
                        ("script-readback.stderr.txt", err),
                        ("script-readback.exit-code.txt", code),
                    ]
                assert receipt_calls == expected_writes, (mode, receipt_calls)
                for name, payload in expected_writes:
                    path = failed_seed / name
                    if name in write_errors:
                        assert not path.exists(), name
                    else:
                        assert path.read_bytes() == payload, name
            elif mode in script_failures:
                expected_error, failed_phase, expect_readback = script_failures[mode]
                assert str(failure).startswith(expected_error), (mode, failure)
                prior = ["ordinary"] if failed_phase == "seed" else ["ordinary", "seed", "stop"]
                assert fake.calls == prior, (mode, fake.calls)
                assert fake.script_calls.count(("push", fake.remote)) == 1, (mode, fake.script_calls)
                attempts = fake.script_calls.count(("readback", fake.remote))
                assert attempts == int(expect_readback), (mode, fake.script_calls)
                failed = inputs.receipts / failed_phase
                assert not (failed / "transport-exit-code.txt").exists(), mode
                code, out, err = fake.push_receipt
                assert (failed / "script-push.exit-code.txt").read_bytes() == f"{code}\n".encode()
                assert (failed / "script-push.stdout.txt").read_bytes() == out
                assert (failed / "script-push.stderr.txt").read_bytes() == err
                assert (failed / "script-readback.sh").exists() == expect_readback, mode
                if expect_readback:
                    missing = mode == "script-readback-missing"
                    assert (failed / "script-readback.exit-code.txt").read_bytes() == (b"1\n" if missing else b"0\n")
                    assert (failed / "script-readback.stderr.txt").read_bytes() == (
                        b"cat: script missing\n" if missing else b"")
                    assert (failed / "script-readback.sh").read_bytes() == (
                        b"" if missing else b"!" + fake.script_bytes[1:])
            if expect:
                assert fake.calls == list(PHASES), fake.calls
                chain = (inputs.receipts / "stop/pid-chain.txt").read_text(encoding="utf-8")
                assert f"seed={pid}" in chain and "reopen=distinct PID asserted by passing fixture" in chain
                assert ("seed already absent" in chain) == (mode == "already-absent")
            else:
                assert "reopen" not in fake.calls, (mode, fake.calls)
                if mode in ("invalid-seed-name", "ordinary-early-summary", "ordinary-failed-result",
                            "seed-early-terminal", "seed-failed-result", "split-apk", "ambiguous-base"):
                    assert "stop" not in fake.calls, (mode, fake.calls)
                if mode in ("ordinary-early-summary", "ordinary-failed-result", "split-apk", "ambiguous-base"):
                    assert "seed" not in fake.calls, (mode, fake.calls)
                assert "\tfail" in (inputs.receipts / "phase-status.tsv").read_text(encoding="utf-8")
            if mode == "deadline":
                assert not (inputs.receipts / "stop").exists(), fake.calls

    script_failures = {
        "push-failed": ("Push exact guest command failed (exit 19)", "seed", False),
        "push-ambiguous": ("Push exact guest command returned ambiguous transfer output", "seed", False),
        "script-readback-missing": ("Read exact guest command failed or was ambiguous (exit 1)", "seed", True),
        "script-readback-different": ("Guest command readback differs", "seed", True),
        "reopen-readback-different": ("Guest command readback differs", "reopen", True),
    }
    cases = [(29, "ok"), (35, "ok"), (35, "salted-path"), (35, "already-absent"), (29, "ordinary-fail"),
             (35, "ordinary-partial"), (29, "ordinary-early-summary"), (35, "ordinary-failed-result"),
             (29, "seed-fail"), (35, "seed-skipped"), (35, "seed-early-terminal"), (35, "seed-failed-result"),
             (35, "stale-proof"), (35, "bad-proof"), (35, "invalid-seed-name"), (35, "changed-proof"),
             (29, "ambiguous-stop"), (35, "failed-stop"), (35, "still-running"), (35, "stale-seed-pid"),
             (35, "changed-install"), (35, "split-apk"), (35, "ambiguous-base"), (35, "deadline"),
             (35, "ambiguous-dispatch")]
    for api, mode in cases:
        output(mode=mode, api=api)
    status_cases = {
        "runner-status-old-line": b"ordinary=0 recovery=not-requested\n",
        "runner-status-missing-ordinary": b"recovery=not-requested\n",
        "runner-status-missing-recovery": b"ordinary=0\n",
        "runner-status-surplus-row": b"ordinary=0\nrecovery=not-requested\nextra=0\n",
        "runner-status-surplus-field": b"ordinary=0 extra=0\nrecovery=not-requested\n",
        "runner-status-ordinary-failure": b"ordinary=1\nrecovery=not-requested\n",
        "runner-status-recovery-requested": b"ordinary=0\nrecovery=0\n",
        "runner-status-no-final-lf": b"ordinary=0\nrecovery=not-requested",
    }
    for api in (29, 35):
        for mode, status in status_cases.items():
            output(mode=mode, api=api, runner_status=status)
    for api in (29, 35):
        for mode in ("push-report", "push-brief", *script_failures):
            output(mode=mode, api=api)
    receipt_cases = {
        "push-failed": ("script-push.stdout.txt", "script-push.exit-code.txt"),
        "push-ambiguous": ("script-push.stderr.txt", "script-push.exit-code.txt"),
        "script-readback-missing": ("script-readback.sh", "script-readback.exit-code.txt"),
        "script-readback-different": ("script-readback.sh", "script-readback.stderr.txt"),
        "push-report": ("script-readback.sh", "script-readback.stderr.txt"),
    }
    for api in (29, 35):
        for mode, faults in receipt_cases.items():
            output(mode=mode, api=api, receipt_faults=faults)
    with tempfile.TemporaryDirectory(prefix="gz-s07-junit-offline-") as folder:
        xml = Path(folder) / "junit.xml"
        xml.write_text(f'<testsuite tests="1" failures="0" errors="0" skipped="0"><testcase classname="{CLASS}" '
                       f'name="{CASE}"><skipped/></testcase></testsuite>', encoding="utf-8")
        try:
            validate_junit(xml)
        except QualificationError:
            pass
        else:
            raise AssertionError("A clean-looking JUnit count row concealed a skipped case")
    count = len(cases) + 2 * (len(status_cases) + 2 + len(script_failures) + len(receipt_cases))
    print(f"Passed {count} exact pipeline controls and one JUnit control")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--api", choices=("29", "35"))
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--test-apk", type=Path)
    parser.add_argument("--methods", type=Path)
    parser.add_argument("--receipts", type=Path)
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return 0
    if not all((args.api, args.apk, args.test_apk, args.methods, args.receipts)):
        parser.error("hosted qualification needs --api, --apk, --test-apk, --methods and --receipts")
    try:
        Driver(parse_inputs(args)).run()
    except (QualificationError, OSError, ValueError, ET.ParseError) as error:
        print(f"S07 qualification failed: {error}", file=sys.stderr)
        for note in getattr(error, "__notes__", ()):
            print(note, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
