#!/usr/bin/env python3
"""One disposable, same-install Collage 23 to 29 qualification on a booted Android guest."""

import argparse
import base64
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import struct
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET


APP_ID = "com.greenezone.gzphotoeditor"
TEST_ID = APP_ID + ".test"
RUNNER = TEST_ID + "/androidx.test.runner.AndroidJUnitRunner"
OLD_SELECTOR = APP_ID + ".AndroidCollagePickerOwnershipTest#savesLegacyCollageUpgradeSeedFromMountedPicker"
USER = "0"
APK_KEYS = ("oldApp", "oldTest", "newApp", "newTest")
CONVERTER_BLOB = "788062131dd6045f37009023d2ed5c8186ca0cbe"
HEX = r"[0-9a-f]{64}"
PROJECT = "Legacy v1 Collage"
KEY = base64.urlsafe_b64encode(PROJECT.encode("utf-8")).decode("ascii").rstrip("=")
PAYLOAD = "gz_collages/" + KEY + ".gzc"
IDENTITY = "named-project-identities/collage/" + KEY + ".id"
SEED = "collage-legacy-upgrade-seed-v1.json"
RECEIVER = "collage-native-upgrade-receiver-v1.json"
SOURCES = (
    (891, "ba73187d7c0ae2075503432589e79d08ecd5270fa7c71aea22ce0e007f1e2388"),
    (605, "21303d1422c0a025b3e4161eed3f026579821e1fa91050bbff62b9555241c972"),
)
LAYOUT = {
    "template": "SIDE_BY_SIDE",
    "aspect": "SQUARE",
    "gap": struct.unpack(">f", struct.pack(">f", 0.012))[0],
    "margin": struct.unpack(">f", struct.pack(">f", 0.025))[0],
    "radius": struct.unpack(">f", struct.pack(">f", 0.015))[0],
    "border": 0.0,
    "background": "BLACK",
    "mode": "FIT",
    "quality": "HIGH",
}
APK_BASE = r"/data/app/(?:[A-Za-z0-9_.+=~-]+/)+base\.apk"
SERIAL = r"[A-Za-z0-9][A-Za-z0-9_.:-]*"
SELECTOR = re.escape(APP_ID) + r"\.(?:[A-Za-z_$][A-Za-z0-9_$]*\.)*[A-Za-z_$][A-Za-z0-9_$]*#[A-Za-z_$][A-Za-z0-9_$]*"
GUEST_START = "GZ_SHARD_INSTRUMENTATION_START"
GUEST_END = "GZ_SHARD_INSTRUMENTATION_EXIT="
GUEST_FOLDER = r"/data/local/tmp/gz-s02-collage\.[A-Za-z0-9]{8}"
GUEST_SECONDS = 600
CAPTURE_RESERVE = 100
STAGES = {
    "admission": ("admission", 45),
    "old-install": ("old/install", 210),
    "old-execution": ("old/execution", 720),
    "old-custody": ("old/custody", 90),
    "stop": ("stop", 60),
    "replacement": ("replacement", 210),
    "pre-receiver": ("replacement/custody", 90),
    "new-execution": ("new/execution", 720),
    "new-custody": ("new/custody", 90),
}
FINAL_RESERVE = 15
DRIVER_SECONDS = sum(seconds for _, seconds in STAGES.values()) + FINAL_RESERVE
GUEST_SCRIPT = r"""#!/system/bin/sh
set -u
folder=${0%/*}
mkdir "$folder/claimed" || exit 1
{
    printf 'GZ_SHARD_INSTRUMENTATION_START\n'
    /system/bin/am instrument --user "$1" -w -r -e class "$2" "$3"
    result=$?
    printf '\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\n' "$result"
} > "$folder/instrumentation.txt" 2> "$folder/instrumentation.stderr.txt"
printf '%s\n' "$result" > "$folder/terminal.partial" &&
    mv "$folder/terminal.partial" "$folder/terminal.txt"
"""


class QualificationError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise QualificationError(message)


def text(raw):
    return raw.decode("utf-8", errors="strict")


def keep(path, content):
    with path.open("xb") as output:
        output.write(content)


def keep_json(path, content):
    keep(path, (json.dumps(content, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode("utf-8"))


def sha256(raw):
    return hashlib.sha256(raw).hexdigest()


def git_blob(raw):
    header = f"blob {len(raw)}\0".encode("ascii")
    return hashlib.sha1(header + raw).hexdigest()


def exact_keys(value, keys, context):
    require(isinstance(value, dict) and set(value) == set(keys), f"{context}: unexpected fields")
    return value


def json_record(raw, keys, context):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, f"{context}: duplicate field {key}")
            result[key] = value
        return result

    def invalid_constant(token):
        raise QualificationError(f"{context}: invalid JSON value {token}")

    return exact_keys(json.loads(text(raw), object_pairs_hook=unique, parse_constant=invalid_constant),
                      keys, context)


def integer(value, minimum=0):
    return type(value) is int and value >= minimum


def digest(value):
    return isinstance(value, str) and re.fullmatch(HEX, value) is not None


def canonical_uuid(value):
    try:
        return isinstance(value, str) and str(uuid.UUID(value)) == value
    except ValueError:
        return False


def validate_install(result, label):
    require(result.returncode == 0, f"Install {label}: exit {result.returncode}")
    stdout = text(result.stdout).splitlines()
    stderr = text(result.stderr).splitlines()
    rejected = re.compile(r"\bINSTALL_(?:FAILED|PARSE_FAILED)(?:_[A-Z0-9_]+)?\b", re.IGNORECASE)
    failed = re.compile(
        r"^(?:adb(?:\.exe)?:\s*)?(?:error|failure|failed|fatal|cannot|can't|could not|unable to|"
        r"exception|(?:java|android)\.[\w.]*exception|no devices(?:/emulators)? found|"
        r"more than one device/emulator|device(?: [^:\n]+)? (?:offline|unauthorized|not found)|"
        r"protocol fault|connection (?:refused|reset)|transport (?:error|closed|disconnected)|"
        r"closed|unknown command|insufficient permissions)\b",
        re.IGNORECASE,
    )
    for stream, rows in (("stdout", stdout), ("stderr", stderr)):
        for row in rows:
            if rejected.search(row) or failed.match(row.lstrip()):
                raise QualificationError(f"Install {label} reported failure on {stream}: {row}")
    require(stdout and stdout[-1] == "Success" and stdout.count("Success") == 1 and "Success" not in stderr,
            f"No unique install success for {label}")


def read_apk_manifest(raw):
    record = json_record(raw, ("version", *APK_KEYS), "APK manifest")
    require(type(record["version"]) is int and record["version"] == 1, "Unsupported APK manifest version")
    checksums = {key: record[key] for key in APK_KEYS}
    require(all(digest(value) for value in checksums.values()), "Invalid expected APK SHA-256")
    require(len(set(checksums.values())) == len(APK_KEYS), "APK identities overlap across labels")
    return checksums


def parse_package(raw, package, with_version):
    lines = text(raw).splitlines()
    require(all(re.fullmatch(r"package:[A-Za-z0-9_.]+(?: [A-Za-z]+:[0-9]+)+", line) for line in lines),
            f"Malformed package listing for {package}")
    matching = [line for line in lines if line.split(maxsplit=1)[0] == "package:" + package]
    require(len(matching) <= 1, f"Ambiguous package records for {package}")
    if not matching:
        return None
    fields = {}
    for pair in matching[0].split()[1:]:
        key, separator, value = pair.partition(":")
        require(separator and key not in fields and re.fullmatch(r"[0-9]+", value),
                f"Malformed package record for {package}")
        fields[key] = int(value)
    expected = {"uid", "versionCode"} if with_version else {"uid"}
    require(set(fields) == expected and 10000 <= fields["uid"] < 100000,
            f"Incorrect user-0 package identity for {package}")
    return fields


def installed_path(raw):
    match = re.fullmatch(rf"package:({APK_BASE})\n?", text(raw))
    require(match and not {".", ".."}.intersection(match[1].split("/")), "Expected one installed base.apk")
    return match[1]


@dataclass(frozen=True)
class Process:
    uid: int
    pid: int
    name: str


def parse_processes(raw):
    lines = text(raw).splitlines()
    require(lines and lines[0].split() == ["UID", "PID", "NAME"], "Unrecognized Android process listing")
    rows = []
    seen = set()
    for line in lines[1:]:
        fields = line.split(maxsplit=2)
        require(len(fields) == 3 and all(re.fullmatch(r"[0-9]+", word) for word in fields[:2]),
                "Ambiguous Android process row")
        uid, pid = map(int, fields[:2])
        require(pid > 0 and pid not in seen, "Invalid or duplicate process ID")
        seen.add(pid)
        rows.append(Process(uid, pid, fields[2]))
    require(rows, "No process rows")
    return rows


def app_process_known(rows, pid, uid):
    return Process(uid, pid, APP_ID) in rows


def package_processes(rows, app_uid, test_uid):
    related = []
    for row in rows:
        for name, uid in ((APP_ID, app_uid), (TEST_ID, test_uid)):
            if row.name == name or row.name.startswith(name + ":"):
                require(row.uid == uid, f"Unexpected UID for {row.name}")
                related.append(row)
                break
        else:
            require(row.uid not in (app_uid, test_uid), f"Unexpected process name on installed UID: {row.name}")
    return related


def validate_instrumentation(raw, selector):
    class_name, method = selector.split("#")
    lines = text(raw).splitlines()
    require(lines and lines[0] == GUEST_START and lines[-1] == GUEST_END + "0",
            "Missing or failed guest launch and exit framing")
    marks = [line for line in lines if line == GUEST_START or line.startswith(GUEST_END)]
    require(marks == [GUEST_START, GUEST_END + "0"], "Duplicate guest launch or exit framing")
    bundle = {}
    result_fields = set()
    statuses = []
    summaries = []
    terminals = []
    for index, line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, separator, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(separator and key and key not in bundle, "Malformed or repeated instrumentation status field")
            bundle[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            code = re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?[0-9]+)", line)
            require(code and bundle.get("class") == class_name and bundle.get("test") == method
                    and bundle.get("current") == "1" and bundle.get("numtests") == "1",
                    "Wrong test identity, status or count")
            statuses.append((index, int(code[1])))
            bundle.clear()
        elif line.startswith("INSTRUMENTATION_RESULT:"):
            key, separator, value = line.removeprefix("INSTRUMENTATION_RESULT:").strip().partition("=")
            require(separator and key and key not in result_fields, "Malformed or repeated test runner result")
            require(key.casefold() not in {"shortmsg", "longmsg", "failure", "error", "stack"},
                    f"Instrumentation {key}: {value}")
            result_fields.add(key)
        elif line.startswith("INSTRUMENTATION_CODE:"):
            terminals.append((index, line))
        elif line.startswith("OK ("):
            summaries.append((index, line))
        elif line.startswith(("INSTRUMENTATION_FAILED:", "INSTRUMENTATION_ABORTED:")) or "FAILURES!!!" in line:
            raise QualificationError("Android instrumentation reported failure")
    require(not bundle and [code for _, code in statuses] == [1, 0],
            "Expected one exact start and one passing completion")
    require([line for _, line in summaries] == ["OK (1 test)"] and
            [line for _, line in terminals] == ["INSTRUMENTATION_CODE: -1"],
            "Expected one successful test summary and terminal")
    require(0 < statuses[0][0] < statuses[1][0] < summaries[0][0] < terminals[0][0] < len(lines) - 1,
            "Raw instrumentation evidence is out of order")


def validate_junit(path, selector):
    class_name, method = selector.split("#")
    suite = ET.fromstring(path.read_bytes())
    require(suite.tag == "testsuite" and [suite.get(key) for key in ("tests", "failures", "errors", "skipped")]
            == ["1", "0", "0", "0"], "JUnit does not report one passing method")
    require(len(suite) == 1 and suite[0].tag == "testcase" and len(suite[0]) == 0
            and suite[0].get("classname") == class_name and suite[0].get("name") == method,
            "JUnit method or outcome differs")


def layout_is_exact(layout):
    require(isinstance(layout, dict) and layout.keys() == LAYOUT.keys(), "Legacy layout field set differs")
    for key, expected in LAYOUT.items():
        actual = layout[key]
        if isinstance(expected, str):
            require(actual == expected, f"Legacy layout differs at {key}")
        else:
            require(type(actual) in (int, float) and actual == expected, f"Legacy layout differs at {key}")


def validate_seed(snapshot, uid, seen_pids):
    record = json_record(snapshot[SEED],
                         ("protocolVersion", "packageName", "versionCode", "uid", "pid", "userSerial",
                          "project", "layout", "photos", "documentVersion"), "Old seed receipt")
    require(all(type(record[key]) is int and record[key] == expected for key, expected in
                (("protocolVersion", 1), ("versionCode", 23), ("documentVersion", 1), ("uid", uid)))
            and record["packageName"] == APP_ID and integer(record["userSerial"]),
            "Old seed app, user or version differs")
    require(integer(record["pid"], 1) and record["pid"] in seen_pids, "Old seed PID was not observed in the old phase")
    old = exact_keys(record["project"],
                     ("name", "id", "version", "payloadPath", "payloadSize", "payloadSha256",
                      "identityPath", "identitySize", "identitySha256"), "Old named receipt")
    payload_sha = sha256(snapshot[PAYLOAD])
    require(old["name"] == PROJECT and canonical_uuid(old["id"])
            and old["payloadPath"] == PAYLOAD and old["identityPath"] == IDENTITY,
            "Old named receipt has the wrong project, UUID or path")
    require(integer(old["payloadSize"], 1) and old["payloadSize"] == len(snapshot[PAYLOAD])
            and old["payloadSha256"] == payload_sha == old["version"], "Exact old payload identity differs")
    require(integer(old["identitySize"], 1) and old["identitySize"] == 36 == len(snapshot[IDENTITY])
            and old["identitySha256"] == sha256(snapshot[IDENTITY])
            and snapshot[IDENTITY] == old["id"].encode("ascii"), "Exact old UUID file differs")
    layout_is_exact(record["layout"])
    payload = json_record(snapshot[PAYLOAD], (*LAYOUT, "version", "photos"), "Raw legacy Collage")
    require(type(payload["version"]) is int and payload["version"] == 1, "Raw Collage is not v1")
    layout_is_exact({field: payload[field] for field in LAYOUT})
    require(isinstance(record["photos"], list) and len(record["photos"]) == 2
            and isinstance(payload["photos"], list) and len(payload["photos"]) == 2,
            "Old Collage does not contain exactly two ordered photos")
    tile_ids, uris, recipes = set(), set(), []
    for receipt, photo, (size, sha) in zip(record["photos"], payload["photos"], SOURCES):
        exact_keys(receipt, ("id", "uri", "size", "sha256", "editVersion"), "Old source receipt")
        exact_keys(photo, ("id", "uri", "edits"), "Raw legacy photo")
        uri = receipt["uri"]
        require(isinstance(uri, str) and re.fullmatch(r"content://media/(?:external|external_primary)/images/media/[1-9][0-9]*", uri)
                and uri == photo["uri"] and uri not in uris and canonical_uuid(receipt["id"])
                and receipt["id"] == photo["id"] and receipt["id"] not in tile_ids,
                "Old photo locator, tile identity or order differs")
        require(type(receipt["size"]) is int and receipt["size"] == size and receipt["sha256"] == sha
                and type(receipt["editVersion"]) is int and receipt["editVersion"] == 1,
                "Old source content or edit version differs")
        recipe = photo["edits"]
        require(isinstance(recipe, str) and recipe.isascii()
                and [line for line in recipe.splitlines() if line.startswith("version=")] == ["version=1"],
                "Old edit recipe is not ASCII v1")
        recipes.append(recipe)
        uris.add(uri)
        tile_ids.add(receipt["id"])
    require(recipes[0] == recipes[1], "The two untouched old edit recipes differ")
    return record


def validate_receiver(raw, seed_raw, old, uid, new_pids):
    record = json_record(raw, ("protocolVersion", "seedSha256", "uid", "pid", "userSerial"), "Receiver receipt")
    require(type(record["protocolVersion"]) is int and record["protocolVersion"] == 1
            and record["seedSha256"] == sha256(seed_raw)
            and type(record["uid"]) is int and record["uid"] == uid
            and integer(record["userSerial"]) and record["userSerial"] == old["userSerial"],
            "Receiver receipt does not bind the exact seed and same installed user")
    require(integer(record["pid"], 1) and record["pid"] != old["pid"] and record["pid"] in new_pids,
            "Receiver PID is absent from its phase or equal to the seed PID")
    return record


@dataclass(frozen=True)
class CommandEvidence:
    process: subprocess.CompletedProcess[bytes]
    receipts: tuple[tuple[Path, bytes, bool], ...]


def attempt_receipt(path, data, errors, *, append=False):
    try:
        if append:
            with path.open("ab") as output:
                output.write(data)
        else:
            keep(path, data)
    except OSError as error:
        errors.append((path, error))


def execute(command, timeout):
    try:
        return subprocess.run(command, input=b"", capture_output=True, timeout=timeout, check=False)
    except subprocess.TimeoutExpired as error:
        return subprocess.CompletedProcess(command, 124, error.stdout or b"", error.stderr or b"")
    except OSError as error:
        return subprocess.CompletedProcess(command, 127, b"", str(error).encode("utf-8", errors="backslashreplace"))


class Coordinator:
    def __init__(self, args, run_command=execute, clock=time.monotonic, pause=time.sleep):
        self.args = args
        self.run_command = run_command
        self.clock = clock
        self.pause = pause
        self.overall_deadline = clock() + DRIVER_SECONDS
        self.stage_name = None
        self.directory = None
        self.deadline = None
        self.sequence = 0
        self.first_failure = None
        self.completed = []
        self.digests = {}
        self.installed = None
        self.seed = None
        self.seed_hash = None
        self.stop_outcome = None
        self.reopened = None
        self.apks = {}
        self.converter = None

    def remember_failure(self, error):
        if self.first_failure is None:
            self.first_failure = {"stage": self.stage_name, "type": type(error).__name__, "message": str(error)}
            try:
                keep_json(self.args.receipts / "first-failure.json", self.first_failure)
            except OSError as save_error:
                error.add_note(f"First-failure receipt write failed: {save_error}")

    def stage(self, name, action, *args):
        folder, seconds = STAGES[name]
        self.stage_name = name
        self.directory = self.args.receipts / folder
        self.directory.mkdir(parents=True, exist_ok=False)
        self.deadline = min(self.clock() + seconds, self.overall_deadline - FINAL_RESERVE)
        self.sequence = 0
        try:
            result = action(*args)
            self.remaining()
            self.completed.append(name)
            return result
        except Exception as error:
            self.remember_failure(error)
            raise

    def remaining(self):
        remaining = min(self.deadline, self.overall_deadline - FINAL_RESERVE) - self.clock()
        require(remaining > 0, f"{self.stage_name}: stage deadline exceeded")
        return remaining

    def command(self, label, argv, seconds=10):
        self.sequence += 1
        polling = self.stage_name in {"old-execution", "new-execution"} and label in {
            "processes", "guest-terminal-poll"
        }
        prefix = self.directory / f"{self.sequence:04d}-{label}"
        if not polling:
            keep_json(prefix.with_suffix(prefix.suffix + ".argv.json"), argv)
        result = self.run_command(argv, min(seconds, self.remaining()))
        if polling:
            entry = {
                "sequence": self.sequence, "argv": argv, "exit": result.returncode,
                "stdoutBase64": base64.b64encode(result.stdout).decode("ascii"),
                "stderrBase64": base64.b64encode(result.stderr).decode("ascii"),
            }
            data = (json.dumps(entry, separators=(",", ":")) + "\n").encode("utf-8")
            receipts = ((self.directory / "poll-commands.jsonl", data, True),)
        else:
            receipts = tuple((Path(str(prefix) + suffix), data, False)
                             for suffix, data in ((".stdout", result.stdout), (".stderr", result.stderr),
                                                  (".status", f"{result.returncode}\n".encode("ascii"))))
        return CommandEvidence(result, receipts)

    def adb(self, label, *arguments, seconds=10):
        return self.command(label, ["adb", "-s", self.args.serial, *arguments], seconds)

    def shell(self, label, *arguments, seconds=10):
        return self.adb(label, "shell", "-T", "-n", shlex.join(arguments), seconds=seconds)

    def app_shell(self, label, script, seconds=12):
        return self.shell(label, "/system/bin/run-as", APP_ID, "--user", USER, "/system/bin/sh", "-c", script,
                          seconds=seconds)

    @staticmethod
    def checked(evidence, description, *, validate=None, receipts=()):
        result = evidence.process
        primary = None
        try:
            require(result.returncode == 0, f"{description}: exit {result.returncode}")
            value = result.stdout if validate is None else validate(result)
        except Exception as error:
            primary = error
        errors = []
        for path, data, append in evidence.receipts:
            attempt_receipt(path, data, errors, append=append)
        for path, data in receipts:
            attempt_receipt(path, data, errors)
        if primary is not None:
            for path, error in errors:
                primary.add_note(f"Could not write receipt {path.name}: {error}")
            raise primary
        if errors:
            path, error = errors[0]
            failure = QualificationError(f"{description}: could not write receipt {path.name}: {error}")
            for path, secondary in errors[1:]:
                failure.add_note(f"Could not write receipt {path.name}: {secondary}")
            raise failure from error
        return value

    def assert_user(self):
        self.checked(self.shell("active-user", "cmd", "activity", "get-current-user", seconds=8),
                     "Read active Android user",
                     validate=lambda result: require(text(result.stdout).strip() == USER,
                                                     "Expected active Android user 0"))

    def host_apk_hash(self, file):
        result = hashlib.sha256()
        with file.open("rb") as source:
            while chunk := source.read(1024 * 1024):
                self.remaining()
                result.update(chunk)
        return result.hexdigest()

    def package(self, package, with_version=False, validate_record=None):
        flags = ("--show-versioncode",) if with_version else ()

        def parse_record(result):
            record = parse_package(result.stdout, package, with_version)
            if validate_record is not None:
                validate_record(record)
            return record

        return self.checked(
            self.shell("package-identity", "pm", "list", "packages", "-U", *flags, "--user", USER, package,
                       seconds=8),
            f"Read installed package {package}", validate=parse_record)

    def admission(self):
        manifest = self.args.apk_manifest.read_bytes()
        keep(self.directory / "apk-manifest.json", manifest)
        self.digests = read_apk_manifest(manifest)
        self.apks = {label: getattr(self.args, attribute).resolve(strict=True)
                     for label, attribute in zip(APK_KEYS, ("old_app", "old_test", "new_app", "new_test"))}
        require(len(set(self.apks.values())) == len(APK_KEYS), "Host APK paths overlap across labels")
        for label, apk in self.apks.items():
            require(apk.is_file() and self.host_apk_hash(apk) == self.digests[label],
                    f"Supplied {label} APK identity differs from the canonical manifest")
        self.converter = self.args.junit_converter.resolve(strict=True)
        require(git_blob(self.converter.read_bytes()) == CONVERTER_BLOB, "Stock JUnit converter bytes differ")
        self.checked(self.adb("guest-state", "get-state", seconds=8), "Read serial state",
                     validate=lambda result: require(result.stdout == b"device\n",
                                                     "Requested Android guest is not ready"))
        self.checked(self.shell("guest-api", "getprop", "ro.build.version.sdk", seconds=8), "Read guest SDK",
                     validate=lambda result: require(text(result.stdout).strip() == str(self.args.api),
                                                     "Guest SDK differs from this invocation"))
        self.assert_user()
        for package in (APP_ID, TEST_ID):
            self.package(package, validate_record=lambda record: require(
                record is None, f"Expected clean user-0 install slot for {package}"))

    def observe_apk(self, package, label, expected_version):
        def validate_identity(record):
            require(record is not None, f"Installed package missing: {package}")
            if expected_version is not None:
                require(record["versionCode"] == expected_version, f"Wrong installed app version for {label}")

        record = self.package(package, with_version=expected_version is not None,
                              validate_record=validate_identity)
        path = self.checked(self.shell("installed-path", "pm", "path", "--user", USER, package, seconds=8),
                            f"Read installed path for {package}",
                            validate=lambda result: installed_path(result.stdout))

        def validate_hash(result):
            checksum = re.fullmatch(rf"({HEX})  {re.escape(path)}\n?", text(result.stdout))
            require(checksum and checksum[1] == self.digests[label], f"Installed APK bytes differ for {label}")
            return checksum[1]

        checksum = self.checked(self.shell("installed-sha256", "sha256sum", path, seconds=30),
                                f"Hash installed {package}", validate=validate_hash)
        return {"package": package, "uid": record["uid"], "file": path, "sha256": checksum,
                "versionCode": expected_version}

    def install(self, replacement):
        self.assert_user()
        app_label, test_label, version = ("newApp", "newTest", 29) if replacement else ("oldApp", "oldTest", 23)
        for label, test in ((app_label, False), (test_label, True)):
            apk = self.apks[label]
            require(self.host_apk_hash(apk) == self.digests[label], f"APK {label} changed before installation")
            flags = (["-r"] if replacement else []) + (["-t"] if test else [])
            self.checked(self.adb("install-" + label, "install", "--user", USER, *flags, str(apk), seconds=50),
                         f"Install {label}", validate=lambda result: validate_install(result, label))
        self.assert_user()
        app = self.observe_apk(APP_ID, app_label, version)
        test = self.observe_apk(TEST_ID, test_label, None)
        require(app["uid"] != test["uid"], "Installed app and test unexpectedly share the package UID")
        def validate_runner(result):
            rows = [row for row in text(result.stdout).splitlines()
                    if row.startswith("instrumentation:" + TEST_ID + "/")]
            require(rows == [f"instrumentation:{RUNNER} (target={APP_ID})"],
                    "Wrong or overlapping installed test runner")

        self.checked(self.shell("installed-instrumentation", "pm", "list", "instrumentation", APP_ID, seconds=8),
                     "Read the installed ordinary instrumentation", validate=validate_runner)
        installed = {"user": int(USER), "app": app, "test": test}
        keep_json(self.directory / "installed-apks.json", installed)
        if self.installed is not None:
            require(replacement and (app["uid"], test["uid"]) == self.uids,
                    "Ordinary package UIDs changed during in-place replacement")
        self.installed = installed

    @property
    def uids(self):
        return self.installed["app"]["uid"], self.installed["test"]["uid"]

    def processes(self, seconds=5):
        return self.checked(self.shell("processes", "ps", "-A", "-o", "UID,PID,NAME", seconds=seconds),
                            "Observe Android processes", validate=lambda result: parse_processes(result.stdout))

    def dispatch(self, selector, phase):
        self.checked(self.shell("guest-tools", "/system/bin/sh", "-c", "command -v setsid && command -v am",
                                seconds=8),
                     "Admit durable guest tools",
                     validate=lambda result: require(
                         text(result.stdout).splitlines() == ["/system/bin/setsid", "/system/bin/am"],
                         "Expected the stock Android guest executables"))

        def validate_folder(result):
            path = text(result.stdout).removesuffix("\n")
            require(re.fullmatch(GUEST_FOLDER, path), "Unrecognized guest phase directory")
            return path

        remote = self.checked(self.shell("guest-folder", "mktemp", "-d", "/data/local/tmp/gz-s02-collage.XXXXXXXX",
                                         seconds=8),
                              "Create private guest phase directory", validate=validate_folder)
        keep(self.directory / "guest-path.txt", (remote + "\n").encode("ascii"))
        script = self.directory / "guest-instrumentation.sh"
        keep(script, GUEST_SCRIPT.encode("ascii"))
        self.checked(self.adb("push-guest-script", "push", str(script), remote + "/instrument.sh", seconds=12),
                     "Stage the one guest phase command")
        launch = shlex.join(["setsid", "/system/bin/sh", remote + "/instrument.sh", USER, selector, RUNNER])
        launch += " </dev/null >" + shlex.quote(remote + "/launcher.txt") + " 2>&1 &"
        first = None
        pids = set()
        try:
            result = self.shell("instrument-dispatch", "/system/bin/sh", "-c", launch, seconds=8)
            self.checked(result, phase + " instrumentation dispatch",
                         receipts=((self.directory / "transport-exit-code.txt",
                                    f"{result.process.returncode}\n".encode("ascii")),))
            terminal = shlex.quote(remote + "/terminal.txt")
            poll = f"if [ -s {terminal} ]; then printf 'complete\\n'; else printf 'pending\\n'; fi"
            capture_deadline = min(self.clock() + GUEST_SECONDS, self.deadline - CAPTURE_RESERVE)
            def guest_remaining():
                remaining = capture_deadline - self.clock()
                require(remaining > 0, phase + " guest terminal timed out")
                return remaining

            def terminal_state(result):
                require(result.stdout in (b"complete\n", b"pending\n"), "Unrecognized guest terminal state")
                return result.stdout

            while True:
                pids.update(row.pid for row in self.processes(seconds=min(5, guest_remaining()))
                            if row.uid == self.uids[0] and row.name == APP_ID)
                state = self.checked(self.shell("guest-terminal-poll", "/system/bin/sh", "-c", poll,
                                                seconds=min(5, guest_remaining())),
                                     "Observe guest terminal", validate=terminal_state)
                remaining = guest_remaining()
                if state == b"complete\n":
                    break
                self.pause(min(1, remaining))
        except Exception as error:
            first = error
            self.remember_failure(error)
        names = (("instrumentation.txt", "instrumentation.txt"),
                 ("instrumentation.stderr.txt", "instrumentation.stderr.txt"),
                 ("terminal.txt", "guest-exit-code.txt"),
                 ("launcher.txt", "guest-launcher.txt"))
        for remote_name, filename in names:
            try:
                result = self.adb("collect-" + remote_name, "exec-out", "cat", remote + "/" + remote_name,
                                  seconds=12)
                self.checked(result, "Read guest " + remote_name,
                             receipts=((self.directory / filename, result.process.stdout),))
            except Exception as error:
                if first is None:
                    first = error
                    self.remember_failure(error)
                elif first is not error:
                    first.add_note(str(error))
        if first is not None:
            raise first
        raw = self.directory / "instrumentation.txt"
        junit = self.directory / "junit.xml"
        try:
            paths = [remote + "/" + filename for filename, _ in names]
            def validate_execution(result):
                expected = [sha256((self.directory / filename).read_bytes()) + "  " + guest
                            for guest, (_, filename) in zip(paths, names)]
                require(text(result.stdout).splitlines() == expected, "Guest and host execution receipts differ")
                require((self.directory / "guest-exit-code.txt").read_bytes() == b"0\n",
                        phase + " guest am did not exit zero")
                validate_instrumentation(raw.read_bytes(), selector)

            self.checked(self.shell("guest-receipt-hashes", "sha256sum", *paths, seconds=8),
                         "Hash the guest execution receipts", validate=validate_execution)
        except Exception as error:
            first = error
            self.remember_failure(error)
        try:
            result = self.command("stock-junit-converter",
                                  [sys.executable, str(self.converter), "--raw", str(raw), "--output", str(junit)],
                                  seconds=30)
            self.checked(result, "Convert exact method raw receipt",
                         validate=lambda _: validate_junit(junit, selector))
        except Exception as error:
            if first is None:
                first = error
                self.remember_failure(error)
            elif first is not error:
                first.add_note(str(error))
        if first is not None:
            raise first
        keep_json(self.directory / "completed-method.json", {"selector": selector, "observedAppPids": sorted(pids)})
        return pids

    @staticmethod
    def absent_script(paths):
        lines = []
        for relative in paths:
            path = shlex.quote("files/" + relative)
            message = shlex.quote("Unexpected inherited raw path: " + relative)
            lines.append(f"if [ -e {path} ] || [ -L {path} ]; then printf '%s\\n' {message} >&2; exit 66; fi")
        return "\n".join(lines)

    @staticmethod
    def sidecars(marker):
        return [marker + ".bak", marker + ".new", "." + marker + ".part", marker + ".part"]

    def saved_sidecars(self):
        transactions = [PAYLOAD + suffix for suffix in (".save-pending", ".save-previous")]
        return [PAYLOAD + ".bak", PAYLOAD + ".new", IDENTITY + ".bak", IDENTITY + ".new",
                *[path + suffix for path in transactions for suffix in ("", ".bak", ".new")],
                *self.sidecars(SEED), *self.sidecars(RECEIVER)]

    def admit_seed_files(self):
        paths = [SEED, RECEIVER, PAYLOAD, IDENTITY, *self.saved_sidecars()]
        self.checked(self.app_shell("admit-empty-files", self.absent_script(paths)),
                     "Verify fresh raw app file paths before the old selector")

    def app_metadata(self, paths, receiver_wanted):
        absent = self.saved_sidecars() + ([] if receiver_wanted else [RECEIVER])
        commands = ["set -eu", self.absent_script(absent)]
        for relative in paths:
            path = shlex.quote("files/" + relative)
            commands.append(f"[ -f {path} ] && [ ! -L {path} ] || exit 67")
            commands.append(f"size=$(wc -c < {path})")
            commands.append(f"checksum=$(sha256sum {path})")
            commands.append(f"printf '%s\\t%s\\t%s\\n' {path} \"$size\" \"${{checksum%% *}}\"")
        def parse_metadata(result):
            rows = [line.split("\t") for line in text(result.stdout).splitlines()]
            require(len(rows) == len(paths), "Incomplete scoped raw metadata")
            metadata = {}
            for row, relative in zip(rows, paths):
                require(len(row) == 3 and row[0] == "files/" + relative and
                        re.fullmatch(r"[0-9]+", row[1].strip()) and digest(row[2]),
                        "Malformed scoped raw metadata")
                size = int(row[1].strip())
                limit = 3_000_000 if relative == PAYLOAD else 64 * 1024
                require(0 < size <= limit, f"Unusable raw length for {relative}: {size}")
                metadata[relative] = (size, row[2])
            return metadata

        return self.checked(self.app_shell("inspect-raw-family", "\n".join(commands)),
                            "Read raw seed paths, lengths, hashes and sidecar absence", validate=parse_metadata)

    def snapshot(self, label, receiver_wanted=False):
        paths = [SEED, PAYLOAD, IDENTITY] + ([RECEIVER] if receiver_wanted else [])
        before = self.app_metadata(paths, receiver_wanted)
        snapshot = {}
        for relative in paths:
            local = self.directory / label / "files" / relative
            local.parent.mkdir(parents=True, exist_ok=True)
            result = self.adb("copy-raw-file", "exec-out", "/system/bin/run-as", APP_ID, "--user", USER,
                              "cat", "files/" + relative, seconds=10)

            def validate_copy(command):
                require((len(command.stdout), sha256(command.stdout)) == before[relative],
                        "Guest and host raw bytes differ for " + relative)
                return command.stdout

            snapshot[relative] = self.checked(result, "Copy raw " + relative, validate=validate_copy,
                                              receipts=((local, result.process.stdout),))
        after = self.app_metadata(paths, receiver_wanted)
        require(before == after, "Raw files or sidecars changed while being captured")
        keep_json(self.directory / label / "files.json", {p: {"size": b[0], "sha256": b[1]}
                                                         for p, b in before.items()})
        return snapshot

    def bind_seed(self, old_pids):
        snapshot = self.snapshot("seed")
        self.seed = validate_seed(snapshot, self.uids[0], old_pids)
        self.seed_hash = sha256(snapshot[SEED])
        return snapshot

    def require_no_package_process(self, rows):
        require(not package_processes(rows, *self.uids), "An old app or test process is still present")
        require(all(row.pid != self.seed["pid"] for row in rows), "Old seed PID is still present or reused")

    def stop(self):
        self.assert_user()
        rows = self.processes()
        pid, app_uid = self.seed["pid"], self.uids[0]
        live = app_process_known(rows, pid, app_uid)
        require(all(row.pid != pid or live for row in rows), "Old seed PID identity is now ambiguous")
        require(all(row.uid != app_uid or row.name != APP_ID or row.pid == pid for row in rows),
                "An unexpected main application process replaced the seed before stop")
        related_before = package_processes(rows, *self.uids)
        before = "live-seed" if live else ("seed-absent-related-process-present" if related_before else "already-absent")
        keep_json(self.directory / "before-stop.json", {"seedPid": pid, "state": before})
        status = self.shell("force-stop", "am", "force-stop", "--user", USER, APP_ID, seconds=12)
        self.checked(status, "Stop the exact old application",
                     validate=lambda result: require(result.stdout == b"", "Old force-stop output is unexpected"))
        test_stop_issued = False
        seed_may_be_live = live
        for sample in range(6):
            rows = self.processes()
            seed_present = any(row.pid == pid for row in rows)
            require(not seed_present or (seed_may_be_live and app_process_known(rows, pid, app_uid)),
                    "Old seed PID was reused during stop")
            seed_may_be_live = seed_present
            related = package_processes(rows, *self.uids)
            if not related:
                break
            # Keep one of the existing probes available to verify absence after the second stop.
            if not test_stop_issued and sample < 5 and len(related) == 1 and related[0].name == TEST_ID:
                survivor = related[0]
                keep_json(self.directory / "test-before-stop.json", {
                    "user": int(USER), "uid": survivor.uid, "pid": survivor.pid, "name": survivor.name
                })
                test_stop_issued = True
                test_status = self.shell("test-force-stop", "am", "force-stop", "--user", USER, TEST_ID, seconds=12)
                self.checked(test_status, "Stop the surviving old test package",
                             validate=lambda result: require(
                                 result.stdout == b"", "Old test force-stop output is unexpected"))
            self.pause(min(1, self.remaining()))
        self.require_no_package_process(rows)
        self.stop_outcome = before
        keep_json(self.directory / "stop-outcome.json", {"seedPid": pid, "before": before, "after": "absent"})
        return self.snapshot("after-stop")

    def pre_receiver(self, original):
        self.assert_user()
        self.require_no_package_process(self.processes())
        require(self.snapshot("before-dispatch") == original, "Exact old raw files changed across replacement")

    def bind_receiver(self, original, new_pids):
        self.assert_user()
        snapshot = self.snapshot("after-receiver", receiver_wanted=True)
        require(all(snapshot[path] == old for path, old in original.items()),
                "Receiver changed the exact old seed, payload or named UUID")
        self.reopened = validate_receiver(snapshot[RECEIVER], original[SEED], self.seed, self.uids[0], new_pids)

    def run(self):
        self.stage("admission", self.admission)
        self.stage("old-install", self.install_and_admit_seed)
        old_pids = self.stage("old-execution", self.dispatch, self.args.old_selector, "Old seed")
        original = self.stage("old-custody", self.bind_seed, old_pids)
        self.stage("stop", self.stop_and_check, original)
        self.stage("replacement", self.install, True)
        self.stage("pre-receiver", self.pre_receiver, original)
        new_pids = self.stage("new-execution", self.dispatch, self.args.new_selector, "Receiver")
        self.stage("new-custody", self.bind_receiver, original, new_pids)

    def install_and_admit_seed(self):
        self.install(False)
        require(not package_processes(self.processes(), *self.uids), "An old process ran before seed dispatch")
        self.admit_seed_files()

    def stop_and_check(self, original):
        require(self.stop() == original, "Exact old raw bytes changed across stop")

    def finish(self, status):
        summary = {
            "version": 1,
            "api": self.args.api,
            "serial": self.args.serial,
            "user": int(USER),
            "oldSelector": self.args.old_selector,
            "newSelector": self.args.new_selector,
            "status": "passed" if status == 0 else "failed",
            "completedStages": self.completed,
            "firstFailure": self.first_failure,
            "seedSha256": self.seed_hash,
            "seedPid": self.seed["pid"] if self.seed else None,
            "receiverPid": self.reopened["pid"] if self.reopened else None,
            "stopOutcome": self.stop_outcome,
        }
        keep_json(self.args.receipts / "summary.json", summary)
        keep(self.args.receipts / "driver-exit.txt", f"{status}\n".encode("ascii"))


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for label in ("old-app", "old-test", "new-app", "new-test", "apk-manifest", "junit-converter", "receipts"):
        parser.add_argument("--" + label, required=True, type=Path)
    parser.add_argument("--api", required=True, choices=(29, 35), type=int)
    parser.add_argument("--old-selector", required=True)
    parser.add_argument("--new-selector", required=True)
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    args = parser.parse_args(argv)
    if not args.serial or not re.fullmatch(SERIAL, args.serial):
        parser.error("An explicit ADB serial or ANDROID_SERIAL is required")
    if args.old_selector != OLD_SELECTOR or not re.fullmatch(SELECTOR, args.new_selector):
        parser.error("Expected the exact v23 seed and one full ordinary receiver method selector")
    if args.old_selector == args.new_selector:
        parser.error("The v23 seed and reader must have distinct selectors")
    return args


def main(argv=None):
    args = parse_args(argv)
    args.receipts.mkdir(parents=True, exist_ok=True)
    if any(args.receipts.iterdir()):
        print("Qualification receipts must use a new or empty directory", file=sys.stderr)
        return 1
    coordinator = Coordinator(args)
    status = 0
    try:
        coordinator.run()
    except Exception as error:
        status = 1
        coordinator.remember_failure(error)
        print(f"{coordinator.stage_name}: {coordinator.first_failure['message']}", file=sys.stderr)
        for note in getattr(error, "__notes__", ()):
            print(note, file=sys.stderr)
    try:
        coordinator.finish(status)
    except OSError as error:
        print(f"Final qualification receipt write failed: {error}", file=sys.stderr)
        return 1
    return status


if __name__ == "__main__":
    sys.exit(main())
