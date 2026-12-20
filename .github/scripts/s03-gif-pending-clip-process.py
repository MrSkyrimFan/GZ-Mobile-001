#!/usr/bin/env python3
"""Scope the imported-GIF live-stop check to one exact app/test installation."""

import argparse
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import time
import types
import uuid


CLASS = "com.greenezone.gzphotoeditor.GifPendingClipTest"
METHOD = "pendingClipKeepsNewerNativeWorkAcrossColdMounts"
SELECTOR = f"{CLASS}#{METHOD}"
PHASE_ARGUMENT = "gifPendingClipProcessPhase"
SEED = "seed"
REOPEN = "reopen"
USER = "0"
APP = "com.greenezone.gzphotoeditor"
SEED_FILE = "gif-pending-clip-process-seed-v1.json"
EXIT_FILE = "gif-pending-clip-process-exit-v1.json"
REOPEN_FILE = "gif-pending-clip-process-reopen-v1.json"
ROOT_PATH = "gz_gif_last_root"
JOURNAL_PATH = "pending-exports/GIF.json"
RESOLUTION_PATH = "pending-exports/native-resolutions.json"
STAGE_FOLDER = "cache/gz-gif-export"
MEDIA_PARENT = "collage-package-sources-v1"
SOURCE = "source.gif"
FROZEN_OUTPUT = "frozen.gif"
NATIVE_OUTPUT = "native.gif"
NAME = "Pending clip baseline"
NAME_KEY = base64.urlsafe_b64encode(NAME.encode()).decode().rstrip("=")
NAMED_PATH = "gz_gif_projects/" + NAME_KEY + ".gzgif"
IDENTITY_PATH = "named-project-identities/gif/" + NAME_KEY + ".id"
SENTINEL = bytes((17, 31, 47, 83))
SENTINEL_SHA = hashlib.sha256(SENTINEL).hexdigest()
TRANSPORT_BLOB = "ef379ac48913a34bbf12490618f68f62bbd4d562"
TRANSPORT_SHA = "d441645b6187d45fce9123447b04a25838e548bd34189df0e18bfaee3845438a"
TRANSPORT_BYTES = 49_000
DIGEST = r"[0-9a-f]{64}"
LEAF = r"g2c-[A-Za-z0-9_-]{1,36}"
MARKER_MAX = 32_768
RAW_MAX = 12_000_000
SNAPSHOT_INPUT_MAX = 256 * 1024
AFTER_MARKER_STOP_SECONDS = 60
SEED_READY_SECONDS = 720
REOPEN_GUEST_SECONDS = 1020
STAGES = {
    "admission": 45,
    "install": 210,
    "seed": 840,
    "stop": 60,
    "seed-capture": 105,
    "reopen": 1320,
    "reopen-custody": 105,
}


class EvidenceError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise EvidenceError(message)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def digest(value):
    return isinstance(value, str) and re.fullmatch(DIGEST, value) is not None


def number(value, minimum=0, maximum=2**63 - 1):
    return type(value) is int and minimum <= value <= maximum


def canonical_id(value):
    try:
        parsed = uuid.UUID(value) if isinstance(value, str) else None
        return parsed is not None and str(parsed) == value and parsed.int != 0
    except ValueError:
        return False


def exact_fields(value, fields, label):
    require(isinstance(value, dict) and set(value) == set(fields), f"Unexpected {label} fields")


def json_object(raw, label):
    def reject_duplicate(pairs):
        obj = {}
        for key, value in pairs:
            require(key not in obj, f"Duplicate {label} key: {key}")
            obj[key] = value
        return obj

    def reject_constant(value):
        raise EvidenceError(f"Non-JSON {label} number: {value}")

    try:
        result = json.loads(raw.decode("utf-8"), object_pairs_hook=reject_duplicate, parse_constant=reject_constant)
    except (UnicodeError, ValueError, RecursionError) as issue:
        raise EvidenceError(f"Invalid {label} JSON") from issue
    require(isinstance(result, dict), f"Expected a {label} object")
    return result


def state_root(seed):
    return "cache/" + seed["stateDir"]


def media_root(seed):
    return "files/" + MEDIA_PARENT + "/" + seed["mediaDir"]


def stage_relative(seed):
    return STAGE_FOLDER + "/" + seed["frozen"]["stageKey"] + ".gif"


def expected_raw(seed):
    roots = ((state_root(seed), "state"), (media_root(seed), "media"))
    return {f"{directory}/{path}": checksum for directory, group in roots
            for path, checksum in seed["raw"][group].items()}


def read_seed(raw, app, uid):
    require(0 < len(raw) <= MARKER_MAX, "Invalid R5 seed receipt length")
    seed = json_object(raw, "R5 seed")
    exact_fields(seed, ("protocolVersion", "seedPid", "uid", "userSerial", "stateDir", "mediaDir",
                        "sourceUri", "active", "named", "frozen", "raw"), "R5 seed")
    require(type(seed["protocolVersion"]) is int and seed["protocolVersion"] == 1 and
            number(seed["seedPid"], 1, 2**31 - 1) and number(seed["uid"], 1, 2**31 - 1)
            and seed["uid"] == uid and number(seed["userSerial"]) and app == APP,
            "Wrong R5 seed protocol, PID, UID, user serial or ordinary app")
    for name in ("stateDir", "mediaDir"):
        require(isinstance(seed[name], str) and re.fullmatch(LEAF, seed[name]), f"Unowned R5 {name} leaf")
    source_uri = f"content://{app}.nativework/collage-package-sources/{seed['mediaDir']}/{SOURCE}"
    require(seed["sourceUri"] == source_uri, "R5 FileProvider URI does not address the admitted source")
    active, named, frozen, paths = (seed[key] for key in ("active", "named", "frozen", "raw"))
    exact_fields(active, ("ownerId", "revision", "seek", "position", "tab", "undoCount", "redoCount"),
                 "R5 active authority")
    require(canonical_id(active["ownerId"]) and number(active["revision"], 2) and
            type(active["seek"]) is int and active["seek"] == 1 and
            type(active["position"]) is int and active["position"] == 1 and active["tab"] == "PLAYBACK" and
            number(active["undoCount"], 1, 30) and number(active["redoCount"], 1, 30),
            "R5 active marker does not identify the expected frame, tab and history")
    exact_fields(named, ("id", "name", "version"), "R5 named authority")
    require(canonical_id(named["id"]) and named["name"] == NAME and digest(named["version"]),
            "Wrong R5 named authority")
    exact_fields(frozen, ("id", "stageKey", "destination"), "R5 frozen authority")
    require(canonical_id(frozen["id"]) and canonical_id(frozen["stageKey"]) and
            frozen["destination"] == source_uri, "R5 RETRY did not retain its exact refused original destination")
    exact_fields(paths, ("state", "media"), "R5 raw roots")
    exact_fields(paths["state"], (ROOT_PATH, JOURNAL_PATH, NAMED_PATH, IDENTITY_PATH, stage_relative(seed)),
                 "R5 raw state inventory")
    exact_fields(paths["media"], (SOURCE, FROZEN_OUTPUT, NATIVE_OUTPUT), "R5 raw media inventory")
    require(all(digest(value) for group in paths.values() for value in group.values()), "Malformed R5 raw SHA-256")
    require(paths["state"][NAMED_PATH] == named["version"] and
            paths["state"][IDENTITY_PATH] == sha(named["id"].encode("ascii")), "R5 named bytes do not bind its ID/version")
    require(paths["media"][FROZEN_OUTPUT] == paths["media"][NATIVE_OUTPUT] == SENTINEL_SHA and
            paths["state"][stage_relative(seed)] not in (paths["media"][SOURCE], SENTINEL_SHA),
            "R5 seed destinations or encoded frozen bytes differ")
    return seed


def validate_seed_authorities(seed, root_raw, journal_raw, raw_rows):
    expected = expected_raw(seed)
    require(isinstance(raw_rows, dict) and set(raw_rows) == set(expected), "Incomplete R5 raw comparison")
    for path, checksum in expected.items():
        row = raw_rows[path]
        exact_fields(row, ("size", "sha256"), "R5 raw receipt")
        require(number(row["size"], 1, RAW_MAX) and row["sha256"] == checksum,
                f"Raw R5 custody differs: {path}")
    root_record = raw_rows[f"{state_root(seed)}/{ROOT_PATH}"]
    journal_record = raw_rows[f"{state_root(seed)}/{JOURNAL_PATH}"]
    require(root_record == {"size": len(root_raw), "sha256": sha(root_raw)} and
            journal_record == {"size": len(journal_raw), "sha256": sha(journal_raw)},
            "Direct R5 root or journal bytes changed within the raw capture")
    for leaf in (FROZEN_OUTPUT, NATIVE_OUTPUT):
        require(raw_rows[f"{media_root(seed)}/{leaf}"]["size"] == len(SENTINEL),
                f"Wrong R5 sentinel extent: {leaf}")

    root = json_object(root_raw, "R5 root")
    exact_fields(root, ("version", "revision", "active", "owner", "route", "tool", "photo", "tab", "seek",
                        "position", "collapsed", "photoChrome", "videoChrome", "photoExpanded", "offerExport",
                        "owners", "undo", "redo", "identity", "recipes", "sources"), "R5 root")
    active, named = seed["active"], seed["named"]
    require(type(root["version"]) is int and root["version"] == 1 and
            number(root["revision"], 2) and root["revision"] == active["revision"] and
            type(root["seek"]) is int and root["seek"] == active["seek"] and
            type(root["position"]) is int and root["position"] == active["position"] and
            root["tab"] == active["tab"] and root["route"] == "VIDEO" and
            root["videoChrome"] is True and root["collapsed"] is False,
            "Raw R5 active view disagrees with the seed")
    recipes, identities, owners = (root[key] for key in ("recipes", "identity", "owners"))
    require(isinstance(recipes, list) and 2 <= len(recipes) <= 303 and
            all(isinstance(value, str) for value in recipes) and
            isinstance(identities, list) and 1 <= len(identities) <= 121 and
            isinstance(owners, list) and owners and
            all(number(value, 0, len(identities) - 1) for value in owners) and len(owners) == len(set(owners)),
            "Invalid R5 recipe or identity table")

    def recipe_index(value):
        return number(value, 0, len(recipes) - 1)

    owner = root["owner"]
    require(number(owner, 0, len(identities) - 1) and owner in owners, "R5 active owner is not in the raw owner table")
    identity = identities[owner]
    exact_fields(identity, ("id", "entry", "name", "project", "version", "saved"), "R5 active raw identity")
    require(identity["id"] == active["ownerId"] and identity["project"] == named["id"] and
            identity["name"] == named["name"] and identity["version"] == named["version"],
            "Raw R5 owner/named authority differs from the marker")
    require(recipe_index(root["active"]) and recipe_index(identity["entry"]) and recipe_index(identity["saved"])
            and root["active"] == identity["saved"] and bool(recipes[root["active"]]),
            "The raw R5 active recipe does not match the initial saved recipe")
    for direction, count in (("undo", active["undoCount"]), ("redo", active["redoCount"])):
        branch = root[direction]
        require(isinstance(branch, list) and len(branch) == count, f"Raw R5 {direction} count differs")
        for entry in branch:
            exact_fields(entry, ("doc", "owner", "name", "route", "selected"), f"R5 {direction} entry")
            require(recipe_index(entry["doc"]) and number(entry["owner"], 0, len(identities) - 1),
                    f"Invalid R5 {direction} recipe or owner index")
    redo = root["redo"][-1]
    require(redo["doc"] != root["active"] and recipes[redo["doc"]] and
            recipes[redo["doc"]] != recipes[root["active"]] and
            isinstance(identities[redo["owner"]], dict) and
            identities[redo["owner"]].get("id") == active["ownerId"],
            "R5 Redo does not carry a separate recipe for the same owner")

    sources = root["sources"]
    require(isinstance(sources, list) and 1 <= len(sources) <= 240, "Invalid R5 raw source table")
    bindings = {}
    for entry in sources:
        exact_fields(entry, ("owner", "uri", "bytes", "sha256"), "R5 raw source binding")
        require(canonical_id(entry["owner"]) and isinstance(entry["uri"], str) and entry["uri"] and
                number(entry["bytes"], 1, 512 * 1024 * 1024) and digest(entry["sha256"]),
                "Invalid R5 source identity")
        key = (entry["owner"], entry["uri"])
        require(key not in bindings, "Duplicate R5 raw source owner/URI")
        bindings[key] = {"size": entry["bytes"], "sha256": entry["sha256"]}
    require(bindings.get((active["ownerId"], seed["sourceUri"])) == raw_rows[f"{media_root(seed)}/{SOURCE}"],
            "The raw R5 owner/URI/size/digest does not bind the retained original")

    journal = json_object(journal_raw, "R5 journal")
    fields = ("version", "workspace", "phase", "id", "mime", "filename", "recipe", "destination",
              "nativeOwnerId", "restoreNativeDraft")
    exact_fields(journal, (*fields, "stageId") if "stageId" in journal else fields, "R5 RETRY journal")
    frozen = seed["frozen"]
    require(type(journal["version"]) is int and journal["version"] == 1 and journal["workspace"] == "GIF" and
            journal["phase"] == "RETRY" and journal["id"] == frozen["id"] and
            journal.get("stageId", journal["id"]) == frozen["stageKey"] and
            journal["nativeOwnerId"] == active["ownerId"] and journal["destination"] == seed["sourceUri"],
            "Raw R5 RETRY/destination/stage disagrees with the seed")
    require(journal["mime"] == "image/gif" and isinstance(journal["filename"], str) and journal["filename"] and
            isinstance(journal["recipe"], str) and journal["recipe"] and type(journal["restoreNativeDraft"]) is bool,
            "Malformed raw R5 frozen export recipe")


def read_reopen(raw, seed_bytes, seed, uid, observed):
    require(0 < len(raw) <= MARKER_MAX, "Invalid R5 receiver receipt length")
    proof = json_object(raw, "R5 receiver")
    exact_fields(proof, ("protocolVersion", "seedSha256", "seedPid", "pid", "uid", "userSerial",
                         "frozenSha256", "nativeSha256"), "R5 receiver")
    require(type(proof["protocolVersion"]) is int and proof["protocolVersion"] == 1 and
            proof["seedSha256"] == sha(seed_bytes) and number(proof["seedPid"], 1, 2**31 - 1)
            and proof["seedPid"] == seed["seedPid"] and number(proof["uid"], 1, 2**31 - 1)
            and proof["uid"] == uid == seed["uid"] and number(proof["userSerial"])
            and proof["userSerial"] == seed["userSerial"] and number(proof["pid"], 1, 2**31 - 1)
            and proof["pid"] != seed["seedPid"] and proof["pid"] in observed,
            "R5 receiver does not bind the exact seed and observed different PID on the same user")
    require(proof["frozenSha256"] == seed["raw"]["state"][stage_relative(seed)] and digest(proof["nativeSha256"]) and
            proof["nativeSha256"] not in (SENTINEL_SHA, proof["frozenSha256"], seed["raw"]["media"][SOURCE]),
            "R5 receiver does not report two distinct deliveries with exact frozen stage custody")
    return proof


def absent_script(paths):
    commands = []
    for relative in dict.fromkeys(paths):
        path = shlex.quote(relative)
        error = shlex.quote("Unexpected R5 raw path: " + relative)
        commands.append(f"if [ -e {path} ] || [ -L {path} ]; then printf '%s\\n' {error} >&2; exit 66; fi")
    return "\n".join(commands)


def raw_snapshot_script(paths, payloads, absent, exclusive_stage=None):
    directories = set()
    for path in paths:
        parts = path.split("/")[:-1]
        directories.update("/".join(parts[:size]) for size in range(1, len(parts) + 1))
    commands = ["set -eu"]
    for directory in sorted(directories):
        path = shlex.quote(directory)
        commands.append(f"[ -d {path} ] && [ ! -L {path} ] || exit 67")
    commands.append(absent_script(absent))
    if exclusive_stage is not None:
        directory, _ = exclusive_stage.rsplit("/", 1)
        directory = shlex.quote(directory)
        stage = shlex.quote(exclusive_stage)
        commands.extend((
            f"for observed in {directory}/* {directory}/.[!.]* {directory}/..?*; do",
            '    if [ ! -e "$observed" ] && [ ! -L "$observed" ]; then continue; fi',
            f'    [ "$observed" = {stage} ] || exit 66',
            "done",
        ))
    for relative in paths:
        path = shlex.quote(relative)
        commands.extend((
            f"[ -f {path} ] && [ ! -L {path} ] || exit 67",
            f'count=$(wc -c < {path})',
            'set -- $count',
            '[ "$#" -eq 1 ] && [ "$1" -gt 0 ] && [ "$1" -le ' + str(RAW_MAX) + " ] || exit 68",
            f'sum=$(sha256sum {path})',
            'printf \'sha\\t%s\\t%s\\t%s\\n\' ' + path + ' "$1" "${sum%% *}"',
        ))
    for relative in payloads:
        path = shlex.quote(relative)
        limit = MARKER_MAX if relative.endswith((SEED_FILE, REOPEN_FILE)) else RAW_MAX
        commands.extend((
            f'count=$(wc -c < {path})',
            'set -- $count',
            '[ "$#" -eq 1 ] && [ "$1" -gt 0 ] && [ "$1" -le ' + str(limit) + " ] || exit 68",
            'printf \'raw\\t%s\\t%s\\n\' ' + path + ' "$1"',
            f"cat {path}",
            "printf '\\n'",
        ))
    commands.append(absent_script(absent))
    return "\n".join(commands)


def snapshot_submission(script):
    require(isinstance(script, str) and script.startswith("set -eu\n") and script.isascii() and
            "\0" not in script and "\r" not in script,
            "Invalid R5 snapshot script declaration")
    body = script.encode("ascii")
    marker = "r5-snapshot-complete:" + sha(body)
    payload = body + ("\nprintf '%s\\n' " + marker + "\n").encode("ascii")
    require(len(payload) <= SNAPSHOT_INPUT_MAX, "R5 snapshot script exceeds its stdin bound")
    return payload, (marker + "\n").encode("ascii")


def execute_snapshot(argv, seconds, payload):
    try:
        return subprocess.run(argv, input=payload, capture_output=True, timeout=seconds, check=False)
    except subprocess.TimeoutExpired as error:
        return subprocess.CompletedProcess(argv, 124, error.stdout or b"", error.stderr or b"")
    except OSError as error:
        return subprocess.CompletedProcess(argv, 127, b"", str(error).encode("utf-8", errors="backslashreplace"))


def parse_raw_snapshot(raw, paths, payloads):
    source = io.BytesIO(raw)
    rows = {}
    for path in paths:
        header = source.readline()
        match = re.fullmatch(rb"sha\t" + re.escape(path.encode("ascii")) + rb"\t([0-9]{1,8})\t([0-9a-f]{64})\n",
                             header)
        require(match is not None and 0 < int(match[1]) <= RAW_MAX, "Malformed R5 scoped raw SHA/size row")
        rows[path] = {"size": int(match[1]), "sha256": match[2].decode("ascii")}
    values = {}
    for path in payloads:
        header = source.readline()
        match = re.fullmatch(rb"raw\t" + re.escape(path.encode("ascii")) + rb"\t([0-9]{1,8})\n", header)
        require(match is not None and int(match[1]) == rows[path]["size"], "Wrong R5 raw payload extent")
        value = source.read(int(match[1]))
        require(len(value) == int(match[1]) and source.read(1) == b"\n" and sha(value) == rows[path]["sha256"],
                "Incomplete or changed R5 raw payload")
        values[path] = value
    require(source.read(1) == b"", "Surplus R5 raw receipt bytes")
    return rows, values


def configure_transport(path):
    path = path.resolve(strict=True)
    require(path.is_file(), "Missing admitted live-stop transport")
    with path.open("rb") as stream:
        data = stream.read(TRANSPORT_BYTES + 1)
    require(len(data) == TRANSPORT_BYTES and sha(data) == TRANSPORT_SHA and
            hashlib.sha1(f"blob {len(data)}\0".encode("ascii") + data).hexdigest() == TRANSPORT_BLOB,
            "Unexpected immutable live-stop transport bytes")
    # Bind only this private module instance. The Regular driver on disk remains executable as supplied.
    module_name = "_gz_r5_transport_" + uuid.uuid4().hex
    transport = types.ModuleType(module_name)
    transport.__file__ = str(path)
    sys.modules[module_name] = transport
    exec(compile(data, str(path), "exec"), transport.__dict__)
    old_arg = '-e u1ProcessPhase "$4"'
    require(transport.GUEST_SCRIPT.count(old_arg) == 1, "Unexpected approved guest argv framing")
    transport.GUEST_SCRIPT = transport.GUEST_SCRIPT.replace(old_arg, f'-e {PHASE_ARGUMENT} "$4"', 1)
    exact_manifest = transport.read_manifest

    def ordinary_manifest(raw):
        value = exact_manifest(raw)
        require(value["appPackage"] == APP, "R5 requires the ordinary installed app package")
        return value

    transport.__dict__.update(
        CLASS=CLASS, METHOD=METHOD, SELECTOR=SELECTOR, SEED=SEED, REOPEN=REOPEN,
        SEED_FILE=SEED_FILE, REOPEN_FILE=REOPEN_FILE, CALLBACK_EXIT=EXIT_FILE,
        STAGES=STAGES, SEED_READY_SECONDS=SEED_READY_SECONDS, REOPEN_GUEST_SECONDS=REOPEN_GUEST_SECONDS,
        AFTER_MARKER_STOP_SECONDS=AFTER_MARKER_STOP_SECONDS, read_manifest=ordinary_manifest,
    )
    return transport


def make_coordinator(args, run_command=None, clock=time.monotonic, pause=time.sleep, *, run_snapshot=None):
    transport = configure_transport(args.live_stop_driver)
    ordinary_call = run_command or transport.execute
    snapshot_call = run_snapshot or execute_snapshot
    submission = None

    def dispatch(argv, seconds):
        if submission is None:
            return ordinary_call(argv, seconds)
        expected, payload = submission
        require(tuple(argv) == expected, "R5 stdin submission does not match its recorded command")
        require(run_command is None or run_snapshot is not None, "Injected R5 runner requires an explicit stdin runner")
        return snapshot_call(argv, seconds, payload)

    class R5Coordinator(transport.Coordinator):
        def snapshot_shell(self, label, script, *, seconds, validate, end=None):
            nonlocal submission
            require(submission is None, "An R5 snapshot submission is already active")
            payload, terminal = snapshot_submission(script)
            argv = ["adb", "-s", self.args.serial, "shell", "-T",
                    shlex.join(("/system/bin/run-as", self.app, "--user", USER, "/system/bin/sh", "-s"))]
            prefix = self.directory / f"{self.sequence + 1:04d}-{label}"
            transport.write(Path(str(prefix) + ".stdin"), payload)
            transport.write_json(Path(str(prefix) + ".stdin.json"), {"bytes": len(payload), "sha256": sha(payload)})

            def check_terminal(result):
                require(result.stdout.endswith(terminal), f"{label}: missing or different final R5 snapshot marker")
                return validate(result.stdout[:-len(terminal)])

            submission = (tuple(argv), payload)
            try:
                return self.command(label, argv, seconds, end=end, validate=check_terminal)
            finally:
                submission = None

        def admission(self):
            super().admission()
            transport.write_json(self.directory / "live-stop-kernel.json",
                                 {"blob": TRANSPORT_BLOB, "sha256": TRANSPORT_SHA, "bytes": TRANSPORT_BYTES})

        def install(self):
            for index, (apk, expected) in enumerate(zip(self.apks, self.checksums)):
                require(self.file_sha(apk) == expected, "Supplied APK changed before install")
                label = ("app-install", "test-install")[index]
                flags = ("-t",) if index else ()
                self.adb(label, "install", "--user", USER, *flags, str(apk), seconds=50,
                         validate=lambda result: transport.validate_success(result, label))
            if self.args.api == 29:
                for package in (self.test, self.app):
                    self.shell("dex-verify", "cmd", "package", "compile", "-m", "verify", package, seconds=180,
                               validate=lambda result: transport.validate_success(result, f"DEX verify {package}"))
            self.verify_installed()
            paths = [f"files/{leaf}" for name in (SEED_FILE, EXIT_FILE, REOPEN_FILE)
                     for leaf in (name, *transport.marker_stages(name))]
            self.app_shell("admit-empty-r5-proofs", absent_script(paths), seconds=8)

        def raw_guards(self, reopening=False):
            seed, state = self.seed, state_root(self.seed)
            def siblings(path):
                parent, _, leaf = path.rpartition("/")
                return [f"{parent}/{relative}" for relative in transport.marker_stages(leaf)]

            sidecars = [relative for path in expected_raw(seed) for relative in siblings(path)]
            if not reopening:
                resolution = f"{state}/{RESOLUTION_PATH}"
                sidecars.extend((resolution, *siblings(resolution)))
            sidecars.extend((f"{state}/{STAGE_FOLDER}/{seed['frozen']['id']}.part",
                             f"{state}/{STAGE_FOLDER}/{seed['frozen']['stageKey']}.part"))
            sidecars.extend(f"files/{path}" for path in transport.marker_stages(SEED_FILE))
            sidecars.extend(f"files/{path}" for path in (EXIT_FILE, *transport.marker_stages(EXIT_FILE)))
            if not reopening:
                sidecars.append(f"files/{REOPEN_FILE}")
            sidecars.extend(f"files/{path}" for path in transport.marker_stages(REOPEN_FILE))
            return sidecars

        def raw_state(self, name, include_catalog=False, end=None):
            # The inherited stop collector uses this hook after the guest has terminated.
            seed, state = self.seed, state_root(self.seed)
            root_path, journal_path = f"{state}/{ROOT_PATH}", f"{state}/{JOURNAL_PATH}"
            marker = f"files/{SEED_FILE}"
            expected = expected_raw(seed)
            paths = [marker, *expected]
            payloads = [marker, root_path, journal_path]
            script = raw_snapshot_script(paths, payloads, self.raw_guards(),
                                         exclusive_stage=f"{state}/{stage_relative(seed)}")

            def validate(raw_stdout):
                rows, raw = parse_raw_snapshot(raw_stdout, paths, payloads)
                require(raw[marker] == self.seed_bytes, "R5 seed marker changed during or after the stop")
                require(read_seed(raw[marker], self.app, self.app_uid()) == seed, "R5 seed authority changed")
                validate_seed_authorities(seed, raw[root_path], raw[journal_path],
                                          {path: rows[path] for path in expected})
                if name != "before-stop":
                    require(rows == self.prior_raw_rows, f"R5 raw custody changed at {name}")
                return rows, raw

            rows, raw = self.snapshot_shell("r5-raw-" + name, script, seconds=12, end=end, validate=validate)
            transport.write_json(self.directory / f"{name}-raw.json", rows)
            transport.write(self.directory / f"{name}-root.json", raw[root_path])
            transport.write(self.directory / f"{name}-journal.json", raw[journal_path])
            if name == "before-stop":
                self.prior_raw_rows = rows
            return rows

        def old_seed(self):
            remote = self.launch(SEED)
            cutoff = min(self.deadline, self.clock() + SEED_READY_SECONDS)
            while True:
                require(not self.terminal_ready(remote, cutoff), "R5 seed ended before publishing its live marker")
                if self.seed_marker_ready(cutoff):
                    self.marker_clock = self.clock()
                    break
                self.pause(min(1, self.remaining(cutoff)))
            end = self.marker_clock + AFTER_MARKER_STOP_SECONDS

            def parse(result):
                self.seed = read_seed(result.stdout, self.app, self.app_uid())
                return result.stdout

            self.seed_bytes = self.adb("copy-r5-seed", "exec-out", "/system/bin/run-as", self.app,
                                       "--user", USER, "cat", f"files/{SEED_FILE}", seconds=8, end=end,
                                       alias=("seed-marker.json", "stdout"), validate=parse)
            self.raw_state("before-stop", end=end)
            self.adb("live-seed-prefix", "exec-out", "cat", remote + "/instrumentation.txt", seconds=8, end=end,
                     alias=("instrumentation.pre-stop.txt", "stdout"),
                     validate=lambda result: transport.validate_raw(result.stdout, SEED))

        def stop(self):
            _, remote = self.active_guest
            end = self.marker_clock + AFTER_MARKER_STOP_SECONDS
            self.shell("stop-user", "cmd", "activity", "get-current-user", seconds=5, end=end,
                       validate=lambda result: require(result.stdout == b"0\n", "R5 stop user is not 0"))
            require(not self.terminal_ready(remote, end), "R5 seed terminal appeared before stop admission")
            marker = f"files/{SEED_FILE}"
            quoted = shlex.quote(marker)
            self.app_shell("r5-last-stop-guards", "\n".join(("set -eu", absent_script(self.raw_guards()),
                           f"[ -f {quoted} ] && [ ! -L {quoted} ] || exit 67", f"sha256sum {quoted}")),
                           seconds=4, end=end, validate=lambda result: require(
                               result.stdout == f"{sha(self.seed_bytes)}  {marker}\n".encode("ascii"),
                               "R5 seed changed at the stop boundary"))
            pid = self.seed["seedPid"]
            rows = self.processes(end=end)
            exact = transport.Process(self.app_uid(), pid, self.app)
            require([row for row in self.related(rows) if row.name == self.app] == [exact],
                    "The exact unsuffixed R5 seed PID is not live")
            self.shell("force-stop", "am", "force-stop", "--user", USER, self.app, seconds=10, end=end,
                       alias=("force-stop.status.txt", "status"),
                       validate=lambda result: require(result.stdout == b"", "Unexpected R5 force-stop output"))
            for _ in range(6):
                rows = self.processes()
                if not self.related(rows) and all(row.pid != pid for row in rows):
                    self.stopped = True
                    break
                self.pause(min(1, self.remaining()))
            require(self.stopped, "The R5 app/test process family or exact seed PID survived the stop")
            transport.write_json(self.directory / "stop.json", {"user": int(USER), "uid": self.app_uid(),
                                 "seedPid": pid, "before": "live", "after": "absent"})

        def launch(self, phase):
            if phase == REOPEN:
                # Inherited receiver verifies the unchanged pair and process absence before this gate.
                self.raw_state("before-receiver")
            return super().launch(phase)


        def receiver_custody(self, observed):
            seed, state, media = self.seed, state_root(self.seed), media_root(self.seed)
            seed_path, proof_path = f"files/{SEED_FILE}", f"files/{REOPEN_FILE}"
            source, frozen, native = (f"{media}/{leaf}" for leaf in (SOURCE, FROZEN_OUTPUT, NATIVE_OUTPUT))
            named, identity = f"{state}/{NAMED_PATH}", f"{state}/{IDENTITY_PATH}"
            root = f"{state}/{ROOT_PATH}"
            paths = [seed_path, proof_path, source, named, identity, root, frozen, native]
            payloads = [seed_path, proof_path]
            absent = [*self.raw_guards(reopening=True), f"{state}/{JOURNAL_PATH}",
                      f"{state}/{stage_relative(seed)}"]

            def validate(raw_stdout):
                rows, raw = parse_raw_snapshot(raw_stdout, paths, payloads)
                require(raw[seed_path] == self.seed_bytes, "R5 seed marker changed through receiver completion")
                require(all(rows[path] == self.prior_raw_rows[path] for path in (source, named, identity)),
                        "R5 original or named authority changed during receiver")
                proof = read_reopen(raw[proof_path], self.seed_bytes, seed, self.app_uid(), observed)
                # The selected method decodes both outputs. This binds its digests to the actual retained provider bytes.
                require(rows[frozen]["sha256"] == proof["frozenSha256"] and
                        rows[native]["sha256"] == proof["nativeSha256"] and
                        rows[frozen]["size"] != len(SENTINEL) and rows[native]["size"] != len(SENTINEL),
                        "R5 receiver delivery hashes differ from the retained output files")
                return proof, raw[proof_path], rows

            proof, marker, rows = self.snapshot_shell("r5-final-raw-deliveries",
                                                     raw_snapshot_script(paths, payloads, absent),
                                                     seconds=14, validate=validate)
            transport.write(self.directory / "reopen-proof.json", marker)
            transport.write_json(self.directory / "delivered-raw.json", rows)
            self.reopened = proof

    return R5Coordinator(args, run_command=dispatch, clock=clock, pause=pause)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ("app", "test-apk", "apk-manifest", "junit-converter", "live-stop-driver", "receipts"):
        parser.add_argument("--" + flag, required=True, type=Path)
    parser.add_argument("--api", required=True, type=int, choices=(29, 35))
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    args = parser.parse_args(argv)
    if not args.serial or not re.fullmatch(r"emulator-[0-9]+", args.serial):
        parser.error("The exact admitted emulator serial is required.")
    return args


def main(argv=None):
    args = parse_args(argv)
    args.receipts.mkdir(parents=True, exist_ok=True)
    if any(args.receipts.iterdir()):
        print("A new or empty receipt directory is required.", file=sys.stderr)
        return 1
    try:
        coordinator = make_coordinator(args)
    except Exception as failure:
        payload = {"stage": "transport-admission", "type": type(failure).__name__, "message": str(failure)}
        for name, data in (("first-failure.json", json.dumps(payload, indent=2) + "\n"),
                           ("driver-exit.txt", "1\n")):
            try:
                (args.receipts / name).write_text(data, encoding="utf-8")
            except OSError as receipt_failure:
                failure.add_note(f"Could not write {name}: {receipt_failure}")
        print(failure, file=sys.stderr)
        for note in getattr(failure, "__notes__", ()):
            print(note, file=sys.stderr)
        return 1
    try:
        coordinator.run()
    except Exception as failure:
        return coordinator.finish(failure)
    return coordinator.finish(None)


if __name__ == "__main__":
    sys.exit(main())
