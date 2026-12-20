#!/usr/bin/env python3
"""Qualify a released Regular Contrast edit with an intentional live-guest stop."""

import argparse
import base64
from dataclasses import dataclass
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shlex
import struct
import subprocess
import sys
import time
from urllib.parse import urlsplit
import uuid
import xml.etree.ElementTree as ET


CLASS = "com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest"
METHOD = "verifyNativeRecovery"
SELECTOR = f"{CLASS}#{METHOD}"
RUNNER_CLASS = "androidx.test.runner.AndroidJUnitRunner"
USER = "0"
SEED = "regular-released-contrast-seed"
REOPEN = "regular-released-contrast-reopen"
SEED_FILE = "regular-released-contrast-receipt.json"
REOPEN_FILE = "regular-released-contrast-reopen-proof.json"
CALLBACK_EXIT = "regular-released-contrast-callback-exit.json"
CATALOG = "native-work-v1/catalog.json"
NAMED_INDEX = "gz-photo-projects-v2/index.json"
NAMED_CUTOVER = "gz-photo-projects-v2/cutover"
ORIGINAL = "regular-hdr-v1/r12-standalone-original/source.png"
CONVERTER_BLOB = "788062131dd6045f37009023d2ed5c8186ca0cbe"
HEX = r"[0-9a-f]{64}"
UUID = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
APK_PATH = r"/data/app/(?:[A-Za-z0-9_.+=~-]+/)+base\.apk"
GUEST_DIR = r"/data/local/tmp/gz-s03-released\.[A-Za-z0-9]{8}"
REMOTE_FILES = ("instrumentation.txt", "instrumentation.stderr.txt", "terminal.txt", "launcher.txt")
START = "GZ_SHARD_INSTRUMENTATION_START"
EXIT = "GZ_SHARD_INSTRUMENTATION_EXIT="
SEED_CRASH = "INSTRUMENTATION_RESULT: shortMsg=Process crashed."
SEED_TERMINAL = "INSTRUMENTATION_CODE: 0"
SEED_READY_SECONDS = 480
AFTER_MARKER_STOP_SECONDS = 60
REOPEN_GUEST_SECONDS = 540
FINAL_RESERVE = 15
STAGES = {
    "admission": 45,
    "install": 210,
    "seed": 600,
    "stop": 60,
    "seed-capture": 105,
    "reopen": 660,
    "reopen-custody": 105,
}
API29_DEX_SECONDS = 360
GUEST_SCRIPT = """#!/system/bin/sh
set -u
folder=$1
mkdir "$folder/claimed" || exit 1
{
    printf 'GZ_SHARD_INSTRUMENTATION_START\\n'
    /system/bin/am instrument --user "$2" -w -r -e class "$3" -e u1ProcessPhase "$4" "$5"
    status=$?
    printf '\\nGZ_SHARD_INSTRUMENTATION_EXIT=%s\\n' "$status"
} > "$folder/instrumentation.txt" 2> "$folder/instrumentation.stderr.txt"
printf '%s\\n' "$status" > "$folder/terminal.partial" &&
    mv "$folder/terminal.partial" "$folder/terminal.txt"
"""


class QualificationError(RuntimeError):
    pass


class ReceiverMethodFailure(QualificationError):
    pass


def require(condition, reason):
    if not condition:
        raise QualificationError(reason)


def utf8(raw):
    return raw.decode("utf-8", errors="strict")


def sha256(raw):
    return hashlib.sha256(raw).hexdigest()


def git_blob(raw):
    return hashlib.sha1(f"blob {len(raw)}\0".encode("ascii") + raw).hexdigest()


def is_digest(value):
    return isinstance(value, str) and re.fullmatch(HEX, value) is not None


def is_int(value, at_least=0):
    return type(value) is int and value >= at_least


def number(value):
    return type(value) in (int, float) and -1 <= value <= 1 and math.isfinite(value)


def float32(value):
    return struct.unpack(">f", struct.pack(">f", value))[0]


def is_uuid(value):
    return isinstance(value, str) and re.fullmatch(UUID, value) is not None and str(uuid.UUID(value)) == value


def exact_fields(value, fields, label):
    require(isinstance(value, dict) and set(value) == set(fields), f"{label}: unexpected fields")
    return value


def json_record(raw, label, fields=None):
    def unique(pairs):
        value = {}
        for key, item in pairs:
            require(key not in value, f"{label}: duplicate field {key}")
            value[key] = item
        return value

    def reject_constant(token):
        raise QualificationError(f"{label}: invalid JSON constant {token}")

    value = json.loads(utf8(raw), object_pairs_hook=unique, parse_constant=reject_constant)
    require(isinstance(value, dict), f"{label}: expected a JSON object")
    return exact_fields(value, fields, label) if fields else value


def read_manifest(raw):
    doc = json_record(raw, "APK manifest",
                      ("version", "appPackage", "testPackage", "versionCode", "appSha256", "testSha256"))
    allowed = ("com.greenezone.gzphotoeditor", "com.greenezone.gzphotoeditor.phonetest.v29")
    require(type(doc["version"]) is int and doc["version"] == 1 and
            type(doc["versionCode"]) is int and doc["versionCode"] == 29 and doc["appPackage"] in allowed and
            doc["testPackage"] == doc["appPackage"] + ".test",
            "Wrong signed app/test package or version")
    require(is_digest(doc["appSha256"]) and is_digest(doc["testSha256"])
            and doc["appSha256"] != doc["testSha256"], "Invalid or overlapping APK SHA-256 values")
    return doc


def read_ref(value, label):
    exact_fields(value, ("id", "revision"), label)
    require(is_uuid(value["id"]) and is_int(value["revision"], 1), f"Invalid {label} ref")
    return value


def read_seed(raw, app, uid):
    marker = json_record(raw, "Released seed", (
        "protocolVersion", "seedPid", "uid", "sourceUri", "sourceSha", "catalogRevision", "active",
        "named", "fingerprint", "committedContrast", "releasedContrast", "committedContentRevision",
        "releasedContentRevision", "raw", "callbackInFlight",
    ))
    require(type(marker["protocolVersion"]) is int and marker["protocolVersion"] == 1
            and is_int(marker["uid"], 10000) and marker["uid"] == uid and is_int(marker["seedPid"], 1),
            "Seed marker is not attributable to the installed app")
    require(marker["callbackInFlight"] is True, "The released callback is not marked in flight")
    require(is_int(marker["catalogRevision"], 1) and is_digest(marker["fingerprint"]),
            "Invalid seed checkpoint revision or fingerprint")
    active = read_ref(marker["active"], "Seed active")
    require(active["revision"] <= marker["catalogRevision"], "Seed ref is newer than the prior catalog")
    named = exact_fields(marker["named"], ("id", "name", "version"), "Seed named photo")
    require(is_uuid(named["id"]) and isinstance(named["name"], str) and
            named["name"] and named["name"] == named["name"].strip() and is_digest(named["version"]),
            "Invalid seed named binding")
    require(isinstance(marker["sourceUri"], str), "Invalid seed original locator")
    uri = urlsplit(marker["sourceUri"])
    require(uri.scheme == "content" and uri.netloc == app + ".hdrmerge" and not uri.query and not uri.fragment
            and uri.path.endswith("/r12-standalone-original/source.png") and is_digest(marker["sourceSha"]),
            "Unexpected seed original locator or SHA-256")
    prior = marker["committedContentRevision"]
    require(is_int(prior) and type(marker["releasedContentRevision"]) is int
            and marker["releasedContentRevision"] == prior + 1,
            "Seed marker does not establish exactly one released content revision")
    committed, released = marker["committedContrast"], marker["releasedContrast"]
    require(number(committed) and number(released), "Invalid seed Contrast values")
    # The fixture compares Kotlin Float values and adds its single-precision delta before comparing.
    baseline = float32(committed)
    require(float32(0.15) <= baseline <= float32(0.60)
            and float32(released) >= float32(baseline + float32(0.20)),
            "Released Contrast does not advance the calibrated committed baseline")
    raw_files = marker["raw"]
    require(isinstance(raw_files, dict) and all(is_digest(d) for d in raw_files.values()),
            "Missing raw SHA-256 map")
    name_key = base64.urlsafe_b64encode(named["name"].encode("utf-8")).decode("ascii").rstrip("=")
    sidecar = f"named-project-identities/photo/{name_key}.id"
    families = (rf"native-work-v1/manifests/{HEX}\.json", rf"native-work-v1/records/{HEX}\.raw",
                rf"gz-photo-projects-v2/records/{UUID}\.raw")
    require(all(path in (CATALOG, NAMED_INDEX, NAMED_CUTOVER, ORIGINAL, sidecar)
                or any(re.fullmatch(family, path) for family in families) for path in raw_files),
            "Seed raw map has an out-of-scope app-private path")
    require({CATALOG, NAMED_INDEX, NAMED_CUTOVER, ORIGINAL, sidecar} <= raw_files.keys()
            and all(any(re.fullmatch(family, path) for path in raw_files) for family in families)
            and raw_files[ORIGINAL] == marker["sourceSha"], "Incomplete seed raw custody")
    require(raw_files[sidecar] == sha256(named["id"].encode("ascii")), "Seed named UUID file differs")
    return marker


def read_reopen(raw, seed_bytes, seed, uid, observed):
    proof = json_record(raw, "Released reopen", (
        "protocolVersion", "seedSha256", "seedPid", "pid", "uid", "restoredContrast", "freshContrast",
        "restored", "edited", "undone", "restoredContentRevision", "editedContentRevision", "undoneContentRevision",
    ))
    require(type(proof["protocolVersion"]) is int and proof["protocolVersion"] == 1
            and proof["seedSha256"] == sha256(seed_bytes) and type(proof["uid"]) is int and proof["uid"] == uid
            and type(proof["seedPid"]) is int and proof["seedPid"] == seed["seedPid"]
            and is_int(proof["pid"], 1) and proof["pid"] != seed["seedPid"] and proof["pid"] in observed,
            "Reopen proof did not bind a distinct observed same-user app PID to the exact seed")
    restored, edited, undone = (read_ref(proof[key], "Reopen " + key) for key in ("restored", "edited", "undone"))
    revision = seed["committedContentRevision"]
    require(restored == seed["active"] and restored["id"] == edited["id"] == undone["id"]
            and restored["revision"] < edited["revision"] < undone["revision"]
            and all(type(proof[field]) is int and proof[field] == revision + i
                    for i, field in enumerate(("restoredContentRevision", "editedContentRevision",
                                                "undoneContentRevision")))
            and number(proof["restoredContrast"]) and proof["restoredContrast"] == seed["committedContrast"]
            and number(proof["freshContrast"]) and float32(proof["freshContrast"]) <= float32(-0.35),
            "Reopen did not restore the prior checkpoint, make one fresh edit, and Undo once")
    return proof


@dataclass(frozen=True)
class Process:
    uid: int
    pid: int
    name: str


def process_rows(raw):
    lines = utf8(raw).splitlines()
    require(lines and lines[0].split() == ["UID", "PID", "NAME"], "Invalid process table")
    result, pids = [], set()
    for line in lines[1:]:
        fields = line.split(maxsplit=2)
        require(len(fields) == 3 and all(re.fullmatch(r"[0-9]+", x) for x in fields[:2]),
                "Malformed process row")
        uid, pid = map(int, fields[:2])
        require(pid > 0 and pid not in pids, "Ambiguous process ID")
        pids.add(pid)
        result.append(Process(uid, pid, fields[2]))
    require(result, "Empty process table")
    return result


def validate_raw(raw, phase, guest_status=None):
    rows = utf8(raw).splitlines()
    starts = [i for i, row in enumerate(rows) if row == START]
    ends = [(i, row) for i, row in enumerate(rows) if row.startswith(EXIT)]
    require(starts == [0], f"{phase}: absent or duplicate guest start")
    if guest_status is None:
        require(not ends, f"{phase}: guest completed before live stop")
    else:
        require(ends == [(len(rows) - 1, EXIT + str(guest_status))], f"{phase}: guest exit did not match")
    events, terminal, good, runner_results, runner_problems = [], [], [], [], []
    bundle = {}
    for index, row in enumerate(rows):
        if row.startswith("INSTRUMENTATION_STATUS: "):
            field, sep, value = row.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(sep and field and field not in bundle, f"{phase}: malformed instrumentation status")
            bundle[field] = value
        elif row.startswith("INSTRUMENTATION_STATUS_CODE:"):
            code = re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?[0-9]+)", row)
            require(code and bundle.get("class") == CLASS and bundle.get("test") == METHOD
                    and bundle.get("current") == "1" and bundle.get("numtests") == "1",
                    f"{phase}: wrong instrumentation case or count")
            events.append((index, int(code[1]), bundle.get("stack", "").strip()))
            bundle.clear()
        elif row.startswith("INSTRUMENTATION_CODE:"):
            require(re.fullmatch(r"INSTRUMENTATION_CODE: -?[0-9]+", row), f"{phase}: malformed runner terminal")
            terminal.append((index, row))
        elif row.startswith("OK ("):
            good.append((index, row))
        elif row.startswith("INSTRUMENTATION_RESULT:"):
            field, sep, value = row.removeprefix("INSTRUMENTATION_RESULT:").strip().partition("=")
            require(sep and field, f"{phase}: malformed runner result")
            runner_results.append((index, row))
            if field.casefold() in {"shortmsg", "longmsg", "error", "failure", "stack"}:
                runner_problems.append(row)
        elif row.startswith(("INSTRUMENTATION_ABORTED:", "INSTRUMENTATION_FAILED:")) or "FAILURES!!!" in row:
            runner_problems.append(row)
    require(not bundle, f"{phase}: partial instrumentation status")
    codes = [code for _, code, _ in events]
    if phase == SEED:
        require(codes == [1] and not good, "Seed must have one method start and zero completions")
        if guest_status is None:
            require(not terminal and not runner_results and not runner_problems,
                    "Seed runner terminated before the live stop")
        else:
            require([row for _, row in runner_results] == [SEED_CRASH] and runner_problems == [SEED_CRASH]
                    and [row for _, row in terminal] == [SEED_TERMINAL],
                    "Interrupted seed lacks the witnessed process-crash result and Android terminal 0")
            require(events[0][0] < runner_results[0][0] < terminal[0][0] < ends[0][0],
                    "Interrupted seed terminal is out of order")
            require(guest_status == 0, f"Interrupted seed guest shell exit {guest_status}, expected 0")
        return
    if codes in ([1, -1], [1, -2]) and len(terminal) == 1 and ends and (
            events[0][0] < events[1][0] < terminal[0][0] < ends[0][0]):
        _, code, stack = events[1]
        detail = f": {stack}" if stack else ""
        raise ReceiverMethodFailure(f"Reopen {SELECTOR} reported method status {code}{detail}")
    require(guest_status == 0 and codes == [1, 0] and not runner_problems
            and [row for _, row in good] == ["OK (1 test)"]
            and [row for _, row in terminal] == ["INSTRUMENTATION_CODE: -1"],
            "Reopen does not have one clean exact method pass")
    require(events[0][0] < events[1][0] < good[0][0] < terminal[0][0] < ends[0][0],
            "Reopen runner results are out of order")


def check_complete_receiver_failure(result):
    raw = result.stdout
    if not raw.endswith(b"\n"):
        return
    trailer = re.fullmatch(rb"GZ_SHARD_INSTRUMENTATION_EXIT=([0-9]{1,3})", raw.splitlines()[-1])
    if trailer is None or int(trailer[1]) > 255:
        return
    try:
        validate_raw(raw, REOPEN, int(trailer[1]))
    except ReceiverMethodFailure:
        raise
    except (QualificationError, UnicodeError):
        # Resolve any other qualification issue after all receiver receipts are collected.
        pass


def validate_junit(path):
    suite = ET.fromstring(path.read_bytes())
    require(suite.tag == "testsuite" and [suite.get(key) for key in ("tests", "errors", "failures", "skipped")]
            == ["1", "0", "0", "0"], "Reopen JUnit is not one clean method pass")
    require(len(suite) == 1 and suite[0].tag == "testcase" and len(suite[0]) == 0
            and suite[0].get("classname") == CLASS and suite[0].get("name") == METHOD,
            "Reopen JUnit case differs")


def write(path, data, append=False):
    with path.open("ab" if append else "xb") as output:
        output.write(data)


def write_json(path, record):
    write(path, (json.dumps(record, sort_keys=True, indent=2) + "\n").encode("utf-8"))


def execute(argv, seconds):
    try:
        return subprocess.run(argv, input=b"", capture_output=True, timeout=seconds, check=False)
    except subprocess.TimeoutExpired as error:
        return subprocess.CompletedProcess(argv, 124, error.stdout or b"", error.stderr or b"")
    except OSError as error:
        return subprocess.CompletedProcess(argv, 127, b"", str(error).encode("utf-8", errors="backslashreplace"))


def package_entry(raw, package, versioned=False):
    lines = utf8(raw).splitlines()
    require(all(re.fullmatch(r"package:[A-Za-z0-9_.]+(?: [A-Za-z]+:[0-9]+)+", line) for line in lines),
            "Malformed installed package listing")
    matches = [line.split()[1:] for line in lines if line.split()[0] == "package:" + package]
    require(len(matches) == 1, f"Expected one installed identity for {package}")
    fields = {}
    for entry in matches[0]:
        key, value = entry.split(":")
        require(key not in fields, "Duplicate installed package field")
        fields[key] = int(value)
    require(fields.keys() == ({"uid", "versionCode"} if versioned else {"uid"})
            and 10000 <= fields["uid"] < 100000, "Wrong installed user-0 package identity")
    return fields


def validate_success(result, label):
    stdout = utf8(result.stdout).splitlines()
    stderr = utf8(result.stderr).splitlines()
    bad_result = re.compile(r"\bINSTALL_(?:FAILED|PARSE_FAILED)(?:_[A-Z0-9_]+)?\b", re.IGNORECASE)
    bad_transport = re.compile(
        r"^(?:adb(?:\.exe)?:\s*)?(?:error|failure|failed|fatal|cannot|can't|could not|unable to|"
        r"exception|(?:java|android)\.[\w.]*exception|no devices(?:/emulators)? found|"
        r"more than one device/emulator|device(?: [^:\n]+)? (?:offline|unauthorized|not found)|"
        r"protocol fault|connection (?:refused|reset)|transport (?:error|closed|disconnected)|"
        r"closed|unknown command|insufficient permissions)\b", re.IGNORECASE)
    for stream, lines in (("stdout", stdout), ("stderr", stderr)):
        for row in lines:
            require(not (bad_result.search(row) or bad_transport.match(row.lstrip())),
                    f"{label} reported failure on {stream}: {row}")
    require(stdout and stdout[-1] == "Success" and stdout.count("Success") == 1 and "Success" not in stderr,
            f"{label} did not report one exact Success")


def family(path):
    return [path + suffix for suffix in (".bak", ".new", ".save-pending", ".save-pending.bak", ".save-pending.new",
                                         ".save-previous", ".save-previous.bak", ".save-previous.new")]


def marker_stages(path):
    return [*family(path), path + ".part", path + ".tmp", "." + path + ".part", "." + path + ".tmp"]


def callback_exit_paths():
    return [CALLBACK_EXIT, *marker_stages(CALLBACK_EXIT)]


def assert_absent(paths):
    commands = []
    for relative in paths:
        path = shlex.quote("files/" + relative)
        failure = shlex.quote("Unexpected raw path: " + relative)
        commands.append(f"if [ -e {path} ] || [ -L {path} ]; then printf '%s\\n' {failure} >&2; exit 66; fi")
    return "\n".join(commands)


class Coordinator:
    def __init__(self, args, run_command=execute, clock=time.monotonic, pause=time.sleep):
        self.args = args
        self.root = args.receipts
        self.call = run_command
        self.clock = clock
        self.pause = pause
        self.total_seconds = sum(STAGES.values()) + FINAL_RESERVE + (API29_DEX_SECONDS if args.api == 29 else 0)
        self.limit = clock() + self.total_seconds
        self.deadline = self.limit - FINAL_RESERVE
        self.stage_name = "admission"
        self.directory = self.root
        self.sequence = 0
        self.completed = []
        self.first_failure = None
        self.manifest = None
        self.installed = None
        self.active_guest = None
        self.seed = None
        self.seed_bytes = None
        self.marker_clock = None
        self.seed_guest_status = None
        self.reopened = None
        self.stopped = False

    @property
    def app(self):
        return self.manifest["appPackage"]

    @property
    def test(self):
        return self.manifest["testPackage"]

    @property
    def runner(self):
        return f"{self.test}/{RUNNER_CLASS}"

    def remaining(self, end=None):
        remaining = min(self.deadline, end) - self.clock() if end is not None else self.deadline - self.clock()
        require(remaining > 0, f"{self.stage_name}: deadline expired")
        return remaining

    def begin(self, name, cap, reserve=FINAL_RESERVE):
        self.stage_name = name
        self.directory = self.root / name
        self.directory.mkdir(exist_ok=False)
        self.sequence = 0
        self.deadline = min(self.clock() + cap, self.limit - reserve)
        self.remaining()

    def stage(self, key, function, *args):
        cap = STAGES[key] + (API29_DEX_SECONDS if key == "install" and self.args.api == 29 else 0)
        self.begin(key, cap)
        result = function(*args)
        self.remaining()
        self.completed.append(key)
        return result

    def command(self, label, argv, seconds=10, *, validate=None, poll=False, alias=None, end=None):
        self.sequence += 1
        prefix = self.directory / f"{self.sequence:04d}-{label}"
        if not poll:
            write_json(Path(str(prefix) + ".argv.json"), argv)
        result = self.call(argv, min(seconds, self.remaining(end)))
        primary = None
        try:
            require(result.returncode == 0, f"{label}: exit {result.returncode}")
            value = result.stdout if validate is None else validate(result)
        except Exception as error:
            primary = error
        if poll:
            record = {
                "sequence": self.sequence, "argv": argv, "exit": result.returncode,
                "stdoutBase64": base64.b64encode(result.stdout).decode("ascii"),
                "stderrBase64": base64.b64encode(result.stderr).decode("ascii"),
            }
            receipts = [(self.directory / "poll-commands.jsonl",
                         (json.dumps(record, separators=(",", ":")) + "\n").encode(), True)]
        else:
            receipts = [(Path(str(prefix) + suffix), data, False) for suffix, data in
                        ((".stdout", result.stdout), (".stderr", result.stderr),
                         (".status", f"{result.returncode}\n".encode("ascii")))]
        if alias is not None:
            filename, source = alias
            data = result.stdout if source == "stdout" else f"{result.returncode}\n".encode("ascii")
            receipts.append((self.directory / filename, data, False))
        failures = []
        for path, data, append in receipts:
            try:
                write(path, data, append=append)
            except OSError as error:
                failures.append((path.name, error))
        if primary is not None:
            for name, error in failures:
                primary.add_note(f"Could not write receipt {name}: {error}")
            raise primary
        if failures:
            name, error = failures[0]
            first = QualificationError(f"{label}: could not write receipt {name}: {error}")
            for name, later in failures[1:]:
                first.add_note(f"Could not write receipt {name}: {later}")
            raise first from error
        return value

    def adb(self, label, *argv, **options):
        return self.command(label, ["adb", "-s", self.args.serial, *argv], **options)

    def shell(self, label, *argv, **options):
        return self.adb(label, "shell", "-T", "-n", shlex.join(argv), **options)

    def app_shell(self, label, script, **options):
        return self.shell(label, "/system/bin/run-as", self.app, "--user", USER, "/system/bin/sh", "-c", script,
                          **options)

    def prop(self, prop, expected):
        self.shell("guest-" + prop, "getprop", prop, seconds=8,
                   validate=lambda result: require(utf8(result.stdout).strip() == expected,
                                                   f"{prop} differs from the admitted guest"))

    def user(self, end=None):
        self.shell("active-user", "cmd", "activity", "get-current-user", seconds=8, end=end,
                   validate=lambda result: require(utf8(result.stdout).strip() == USER, "Guest user is not 0"))

    def file_sha(self, file):
        digest = hashlib.sha256()
        with file.open("rb") as source:
            while chunk := source.read(1024 * 1024):
                self.remaining()
                digest.update(chunk)
        return digest.hexdigest()

    def admission(self):
        raw = self.args.apk_manifest.read_bytes()
        write(self.directory / "apk-manifest.json", raw)
        self.manifest = read_manifest(raw)
        self.apks = (self.args.app.resolve(strict=True), self.args.test_apk.resolve(strict=True))
        self.checksums = (self.manifest["appSha256"], self.manifest["testSha256"])
        require(self.apks[0] != self.apks[1], "App and test APK paths overlap")
        for apk, expected in zip(self.apks, self.checksums):
            require(apk.is_file() and self.file_sha(apk) == expected, f"Signed input bytes differ: {apk.name}")
        self.converter = self.args.junit_converter.resolve(strict=True)
        require(git_blob(self.converter.read_bytes()) == CONVERTER_BLOB, "Unexpected ordinary JUnit converter")
        self.adb("serial-state", "get-state", seconds=8,
                 validate=lambda result: require(result.stdout == b"device\n", "Guest serial is unavailable"))
        self.prop("ro.build.version.sdk", str(self.args.api))
        self.prop("sys.boot_completed", "1")
        self.prop("dalvik.vm.heapgrowthlimit", "256m" if self.args.api == 29 else "192m")
        self.user()

        def clean_inventory(result):
            items = utf8(result.stdout).splitlines()
            require("package:android" in items, "No Android package in the installed user-0 inventory")
            require(all(f"package:{item}" not in items for item in (self.app, self.test)),
                    "The one-install guest already contains an admitted qualification package")

        self.shell("preinstall-inventory", "pm", "list", "packages", "-u", "--user", USER, seconds=8,
                   validate=clean_inventory)

    def verify_installed(self):
        self.user()
        snapshot = []
        for package, expected in zip((self.app, self.test), self.checksums):
            is_app = package == self.app
            flags = ("--show-versioncode",) if is_app else ()

            def identity(result):
                entry = package_entry(result.stdout, package, is_app)
                if is_app:
                    require(entry["versionCode"] == 29, "Installed app version is not 29")
                return entry["uid"]

            uid = self.shell("installed-uid", "pm", "list", "packages", "-U", *flags, "--user", USER, package,
                             seconds=8, validate=identity)

            def one_path(result):
                match = re.fullmatch(rf"package:({APK_PATH})\n?", utf8(result.stdout))
                require(match and not {".", ".."}.intersection(match[1].split("/")), "Expected one valid base APK")
                return match[1]

            apk = self.shell("installed-path", "pm", "path", "--user", USER, package, seconds=8, validate=one_path)

            def installed_sha(result):
                row = re.fullmatch(rf"({HEX})  {re.escape(apk)}\n?", utf8(result.stdout))
                require(row and row[1] == expected, f"Installed signed APK bytes differ: {package}")

            self.shell("installed-hash", "sha256sum", apk, seconds=30, validate=installed_sha)
            snapshot.append({"package": package, "uid": uid, "path": apk, "sha256": expected})

        def verify_runner(result):
            matching = [line for line in utf8(result.stdout).splitlines()
                        if line.startswith(f"instrumentation:{self.test}/")]
            require(matching == [f"instrumentation:{self.runner} (target={self.app})"],
                    "Installed runner and target differ")

        self.shell("installed-runner", "pm", "list", "instrumentation", self.app, seconds=8, validate=verify_runner)
        require(snapshot[0]["uid"] != snapshot[1]["uid"], "App and test installed with one package UID")
        write_json(self.directory / "installed-pair.json", snapshot)
        if self.installed is None:
            self.installed = snapshot
        else:
            require(self.installed == snapshot, "The installed APK pair, paths or UIDs changed")

    def install(self):
        for index, (apk, expected) in enumerate(zip(self.apks, self.checksums)):
            require(self.file_sha(apk) == expected, "Supplied APK changed before install")
            label = ("app-install", "test-install")[index]
            flags = ("-t",) if index else ()
            self.adb(label, "install", "--user", USER, *flags, str(apk), seconds=50,
                     validate=lambda result: validate_success(result, label))
        if self.args.api == 29:
            for package in (self.test, self.app):
                self.shell("dex-verify", "cmd", "package", "compile", "-m", "verify", package, seconds=180,
                           validate=lambda result: validate_success(result, f"DEX verify {package}"))
        self.verify_installed()
        self.app_shell("admit-empty-proof", assert_absent(
            [SEED_FILE, REOPEN_FILE, CATALOG, *marker_stages(SEED_FILE), *marker_stages(REOPEN_FILE),
             *family(CATALOG), *callback_exit_paths()]), seconds=8)

    def processes(self, end=None, poll=False):
        return self.shell("process-list", "ps", "-A", "-o", "UID,PID,NAME", seconds=5,
                          end=end, poll=poll, validate=lambda result: process_rows(result.stdout))

    def app_uid(self):
        return self.installed[0]["uid"]

    def related(self, rows):
        owned = []
        for row in rows:
            for package, entry in zip((self.app, self.test), self.installed):
                if row.name == package or row.name.startswith(package + ":"):
                    require(row.uid == entry["uid"], f"Unexpected UID for {row.name}")
                    owned.append(row)
        return owned


    def launch(self, phase):
        self.shell("guest-tools", "/system/bin/sh", "-c", "command -v setsid && command -v am", seconds=8,
                   validate=lambda result: require(
                       utf8(result.stdout).splitlines() == ["/system/bin/setsid", "/system/bin/am"],
                       "Expected the admitted durable guest executables"))

        def guest_path(result):
            remote = utf8(result.stdout).removesuffix("\n")
            require(re.fullmatch(GUEST_DIR, remote), "Invalid private guest phase folder")
            return remote

        remote = self.shell("guest-phase-dir", "mktemp", "-d", "/data/local/tmp/gz-s03-released.XXXXXXXX",
                            seconds=8, validate=guest_path)
        self.active_guest = (phase, remote)
        self.collected = set()
        write_json(self.directory / "guest-phase.json", {"phase": phase, "path": remote, "selector": SELECTOR})
        script = self.directory / "guest-instrumentation.sh"
        write(script, GUEST_SCRIPT.encode("ascii"))
        self.adb("push-guest-script", "push", str(script), remote + "/instrument.sh", seconds=12)
        argv = ["setsid", "/system/bin/sh", remote + "/instrument.sh", remote, USER, SELECTOR, phase, self.runner]
        command = shlex.join(argv) + " </dev/null >" + shlex.quote(remote + "/launcher.txt") + " 2>&1 &"
        self.shell("detached-dispatch", "/system/bin/sh", "-c", command, seconds=8,
                   alias=("transport-exit-code.txt", "status"))
        return remote

    def terminal_ready(self, remote, end):
        path = shlex.quote(remote + "/terminal.txt")
        script = f"if [ -s {path} ]; then printf 'ready\\n'; else printf 'pending\\n'; fi"

        def terminal_state(result):
            require(result.stdout in (b"ready\n", b"pending\n"), "Invalid guest terminal probe")
            return result.stdout == b"ready\n"

        return self.shell("guest-terminal", "/system/bin/sh", "-c", script, seconds=5, poll=True, end=end,
                          validate=terminal_state)

    def seed_marker_ready(self, end):
        path = shlex.quote("files/" + SEED_FILE)
        script = (f"if [ -L {path} ]; then exit 67; elif [ -s {path} ] && [ -f {path} ]; "
                  f"then printf 'ready\\n'; elif [ -e {path} ] && [ ! -f {path} ]; "
                  "then exit 67; else printf 'pending\\n'; fi")

        def state(result):
            require(result.stdout in (b"ready\n", b"pending\n"), "Invalid scoped seed marker probe")
            return result.stdout == b"ready\n"

        return self.app_shell("seed-marker-probe", script, seconds=5, end=end, poll=True, validate=state)

    def read_app(self, relative, alias, *, end=None, validate=None):
        return self.adb("copy-app-file", "exec-out", "/system/bin/run-as", self.app, "--user", USER, "cat",
                        "files/" + relative, seconds=10, end=end, alias=(alias, "stdout"), validate=validate)

    def inspect_app(self, paths, absent, end=None, expected=None):
        commands = ["set -eu", assert_absent(absent)]
        for relative in paths:
            path = shlex.quote("files/" + relative)
            commands.append(f"[ -f {path} ] && [ ! -L {path} ] || exit 67")
            commands.append(f"checksum=$(sha256sum {path})")
            commands.append(f"printf '%s\\t%s\\n' {path} \"${{checksum%% *}}\"")

        def inspect(result):
            rows = [line.split("\t") for line in utf8(result.stdout).splitlines()]
            require(len(rows) == len(paths), "Scoped raw file receipt is incomplete")
            exact = {}
            for row, path in zip(rows, paths):
                require(len(row) == 2 and row[0] == "files/" + path and is_digest(row[1]),
                        "Malformed scoped raw SHA-256 row")
                exact[path] = row[1]
            if expected is not None:
                require(exact == expected, "Expected old raw or receiver marker SHA-256 changed")
            return exact

        return self.app_shell("inspect-raw-files", "\n".join(commands), seconds=14, end=end, validate=inspect)

    def raw_state(self, name, include_catalog, end=None):
        expected = {SEED_FILE: sha256(self.seed_bytes), **self.seed["raw"]}
        absent = [REOPEN_FILE, *marker_stages(REOPEN_FILE), *marker_stages(SEED_FILE), *callback_exit_paths()]
        for path in self.seed["raw"]:
            absent.extend(family(path))
        hashes = self.inspect_app(tuple(expected), absent, end, expected=expected)
        write_json(self.directory / (name + "-raw-sha256.json"), hashes)
        if not include_catalog:
            return

        def decode_catalog(result):
            require(sha256(result.stdout) == hashes[CATALOG], "Retrieved catalog differs from the raw proof")
            catalog = json_record(result.stdout, "Raw old catalog")
            active = catalog.get("active")
            require(type(catalog.get("version")) is int and catalog["version"] == 1
                    and catalog.get("route") == "REGULAR" and type(catalog.get("revision")) is int
                    and catalog["revision"] == self.seed["catalogRevision"] and isinstance(active, dict)
                    and {"id": active.get("id"), "revision": active.get("revision")} == self.seed["active"]
                    and active.get("mode") == "REGULAR" and is_digest(active.get("manifest")),
                    "Raw catalog does not identify the earlier Regular checkpoint")
            return active["manifest"]

        active_manifest = self.read_app(CATALOG, name + "-catalog.json", end=end, validate=decode_catalog)
        relative = "native-work-v1/manifests/" + active_manifest + ".json"
        require(hashes.get(relative) == active_manifest, "The exact old active manifest is missing from the proof")

        def decode_manifest(result):
            require(sha256(result.stdout) == active_manifest, "Retrieved old manifest bytes differ")
            manifest = json_record(result.stdout, "Raw old active manifest")
            records = manifest.get("records")
            require(manifest.get("id") == self.seed["active"]["id"] and manifest.get("mode") == "REGULAR"
                    and isinstance(records, list) and records
                    and all(is_digest(record) and hashes.get("native-work-v1/records/" + record + ".raw") == record
                            for record in records),
                    "The selected prior manifest and all records are not bound by the exact raw proof")

        self.read_app(relative, name + "-active-manifest.json", end=end, validate=decode_manifest)

    def old_seed(self):
        remote = self.launch(SEED)
        cutoff = min(self.deadline, self.clock() + SEED_READY_SECONDS)
        while True:
            require(not self.terminal_ready(remote, cutoff), "Seed ended before publishing a live stop marker")
            if self.seed_marker_ready(cutoff):
                self.marker_clock = self.clock()
                break
            self.pause(min(1, self.remaining(cutoff)))
        end = self.marker_clock + AFTER_MARKER_STOP_SECONDS

        def parse(result):
            self.seed = read_seed(result.stdout, self.app, self.app_uid())
            return result.stdout

        self.seed_bytes = self.read_app(SEED_FILE, "seed-marker.json", end=end, validate=parse)
        self.raw_state("before-stop", include_catalog=True, end=end)
        self.adb("live-seed-prefix", "exec-out", "cat", remote + "/instrumentation.txt", seconds=10, end=end,
                 alias=("instrumentation.pre-stop.txt", "stdout"),
                 validate=lambda result: validate_raw(result.stdout, SEED))

    def stop(self):
        _, remote = self.active_guest
        end = self.marker_clock + AFTER_MARKER_STOP_SECONDS
        self.user(end=end)
        require(not self.terminal_ready(remote, end), "Seed terminal appeared before stop admission")
        self.app_shell("callback-exit-absence", assert_absent(callback_exit_paths()), seconds=8, end=end)
        pid = self.seed["seedPid"]
        rows = self.processes(end=end)
        exact = Process(self.app_uid(), pid, self.app)
        require([row for row in self.related(rows) if row.name == self.app] == [exact],
                "The exact unsuffixed seed PID is not live")
        self.shell("force-stop", "am", "force-stop", "--user", USER, self.app, seconds=12, end=end,
                   alias=("force-stop.status.txt", "status"),
                   validate=lambda result: require(result.stdout == b"", "Unexpected force-stop output"))
        for _ in range(6):
            rows = self.processes()
            if not self.related(rows) and all(row.pid != pid for row in rows):
                self.stopped = True
                break
            self.pause(min(1, self.remaining()))
        require(self.stopped, "App/test processes or the exact seed PID survived the stop")
        write_json(self.directory / "stop.json", {"user": int(USER), "uid": self.app_uid(),
                                                "seedPid": pid, "before": "live", "after": "absent"})

    def collect_guest(self, remote, end=None, only_remaining=False, observe_receiver=False):
        first = None
        method_failure = None
        for filename in REMOTE_FILES:
            if only_remaining and filename in self.collected:
                continue
            self.collected.add(filename)
            validate = check_complete_receiver_failure if observe_receiver and filename == "instrumentation.txt" else None
            try:
                self.adb("collect-" + filename, "exec-out", "cat", remote + "/" + filename,
                         seconds=9, end=end, alias=(filename, "stdout"), validate=validate)
            except ReceiverMethodFailure as error:
                method_failure = error
            except Exception as error:
                if first is None:
                    first = error
                else:
                    first.add_note(str(error))
        if first is not None:
            if method_failure is not None:
                method_failure.add_note(str(first))
                for note in getattr(first, "__notes__", ()):
                    method_failure.add_note(note)
                raise method_failure
            raise first
        return method_failure

    def verify_guest_files(self, remote):
        paths = [remote + "/" + name for name in REMOTE_FILES]

        def verify(result):
            expected = [sha256((self.directory / name).read_bytes()) + "  " + path
                        for path, name in zip(paths, REMOTE_FILES)]
            require(utf8(result.stdout).splitlines() == expected, "Guest execution receipt hashes differ")
            status = (self.directory / "terminal.txt").read_bytes()
            match = re.fullmatch(rb"([0-9]{1,3})\n", status)
            require(match and int(match[1]) <= 255, "Absent or malformed guest exit evidence")
            return int(match[1])

        return self.shell("guest-capture-sha256", "sha256sum", *paths, seconds=8, validate=verify)

    def interrupted_seed(self):
        _, remote = self.active_guest
        require(self.stopped, "Missing exact live seed stop")
        end = min(self.deadline - 62, self.clock() + 35)
        while not self.terminal_ready(remote, end):
            self.pause(min(1, self.remaining(end)))
        self.collect_guest(remote)
        self.seed_guest_status = self.verify_guest_files(remote)
        validate_raw((self.directory / "instrumentation.txt").read_bytes(), SEED, self.seed_guest_status)
        self.active_guest = None
        self.raw_state("after-stop", include_catalog=False)
        write_json(self.directory / "interrupted-seed.json", {
            "selector": SELECTOR, "phase": SEED, "starts": 1, "methodCompletions": 0,
            "guestExit": self.seed_guest_status, "seedPid": self.seed["seedPid"],
            "kind": "live-stop-interruption",
        })

    def receiver(self):
        self.verify_installed()
        rows = self.processes()
        require(not self.related(rows) and all(row.pid != self.seed["seedPid"] for row in rows),
                "An app process restarted before the independent reopen")
        self.app_shell("admit-fresh-receiver-proof",
                       assert_absent([REOPEN_FILE, *marker_stages(REOPEN_FILE), *callback_exit_paths()]), seconds=8)
        remote = self.launch(REOPEN)
        end = min(self.deadline - 80, self.clock() + REOPEN_GUEST_SECONDS)
        observed = set()
        while True:
            observed.update(row.pid for row in self.processes(end=end, poll=True)
                            if row.uid == self.app_uid() and row.name == self.app)
            if self.terminal_ready(remote, end):
                break
            self.pause(min(1, self.remaining(end)))
        primary = self.collect_guest(remote, observe_receiver=True)
        try:
            status = self.verify_guest_files(remote)
        except Exception as error:
            if primary is None:
                raise
            primary.add_note(str(error))
            raise primary
        raw = self.directory / "instrumentation.txt"
        report = self.directory / "junit.xml"
        try:
            validate_raw(raw.read_bytes(), REOPEN, status)
        except Exception as error:
            if primary is None:
                primary = error
            elif str(primary) != str(error):
                primary.add_note(str(error))
        try:
            self.command("stock-junit", [sys.executable, str(self.converter), "--raw", str(raw), "--output", str(report)],
                         seconds=30, validate=lambda _: validate_junit(report))
        except Exception as error:
            if primary is None:
                primary = error
            else:
                primary.add_note(str(error))
        if primary is not None:
            raise primary
        self.active_guest = None
        write_json(self.directory / "method.json", {"selector": SELECTOR, "phase": REOPEN,
                                                   "observedAppPids": sorted(observed)})
        return observed

    def receiver_custody(self, observed):
        before = self.inspect_app([REOPEN_FILE], marker_stages(REOPEN_FILE))

        def verify(result):
            require(sha256(result.stdout) == before[REOPEN_FILE], "Receiver marker bytes changed during capture")
            return read_reopen(result.stdout, self.seed_bytes, self.seed, self.app_uid(), observed)

        self.reopened = self.read_app(REOPEN_FILE, "reopen-proof.json", validate=verify)
        self.inspect_app([REOPEN_FILE], marker_stages(REOPEN_FILE), expected=before)

    def run(self):
        self.stage("admission", self.admission)
        self.stage("install", self.install)
        self.stage("seed", self.old_seed)
        self.stage("stop", self.stop)
        self.stage("seed-capture", self.interrupted_seed)
        observed = self.stage("reopen", self.receiver)
        self.stage("reopen-custody", self.receiver_custody, observed)

    def failure_capture(self, failure):
        if self.active_guest is None or len(self.collected) == len(REMOTE_FILES):
            return
        try:
            self.begin("failure-capture", 11, reserve=3)
            _, remote = self.active_guest
            self.collect_guest(remote, only_remaining=True)
        except Exception as error:
            failure.add_note(f"Additional guest capture failed: {error}")

    def finish(self, failure):
        if failure is not None:
            first = {"stage": self.stage_name, "type": type(failure).__name__, "message": str(failure)}
            try:
                write_json(self.root / "first-failure.json", first)
            except OSError as issue:
                failure.add_note(f"Could not write first-failure.json: {issue}")
            self.failure_capture(failure)
        else:
            first = None
        status = 1 if failure is not None else 0
        summary = {
            "version": 1, "api": self.args.api, "serial": self.args.serial, "user": int(USER),
            "selector": SELECTOR, "seedPhase": SEED, "reopenPhase": REOPEN,
            "status": "passed" if status == 0 else "failed", "completedStages": self.completed,
            "firstFailure": first, "seedPid": self.seed["seedPid"] if self.seed else None,
            "seedStopped": self.stopped, "seedGuestExit": self.seed_guest_status,
            "reopenPid": self.reopened["pid"] if self.reopened else None,
        }
        for file, write_result in (("summary.json", lambda path: write_json(path, summary)),
                                   ("driver-exit.txt", lambda path: write(path, f"{status}\n".encode("ascii")))):
            try:
                write_result(self.root / file)
            except OSError as error:
                if failure is None:
                    failure = error
                    status = 1
                else:
                    failure.add_note(f"Could not write {file}: {error}")
        if failure is not None:
            print(failure, file=sys.stderr)
            for note in getattr(failure, "__notes__", ()):
                print(note, file=sys.stderr)
        return status


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ("app", "test-apk", "apk-manifest", "junit-converter", "receipts"):
        parser.add_argument("--" + flag, required=True, type=Path)
    parser.add_argument("--api", required=True, type=int, choices=(29, 35))
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    args = parser.parse_args(argv)
    if not args.serial or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.:-]*", args.serial):
        parser.error("An explicit ADB serial or existing ANDROID_SERIAL is required.")
    return args


def main(argv=None):
    args = parse_args(argv)
    args.receipts.mkdir(parents=True, exist_ok=True)
    if any(args.receipts.iterdir()):
        print("A new or empty receipt directory is required.", file=sys.stderr)
        return 1
    coordinator = Coordinator(args)
    try:
        coordinator.run()
    except Exception as failure:
        return coordinator.finish(failure)
    return coordinator.finish(None)


if __name__ == "__main__":
    sys.exit(main())
