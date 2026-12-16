#!/usr/bin/env python3
"""Check the held Collage parent publication receipts without opening app storage."""

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path


SECOND = 1_000_000_000
EPOCH = re.compile(r"([1-9][0-9]*)(?:\.([0-9]{1,9}))?")
SELECTOR = re.compile(r"[A-Za-z_][\w.]*#[A-Za-z_]\w*", re.ASCII)
APP_ID = re.compile(r"[A-Za-z_][A-Za-z_0-9]*(?:\.[A-Za-z_][A-Za-z_0-9]*)+")
LOG_LINE = re.compile(
    r"\s*([1-9][0-9]*\.[0-9]{3})\s+([0-9]+)\s+[0-9]+\s+[VDIWEFAS]"
    r"\s+([^:]+?)\s*:\s(.*)"
)
STATUS = "INSTRUMENTATION_STATUS: "
STATUS_CODE = "INSTRUMENTATION_STATUS_CODE: "
RUN_CODE = "INSTRUMENTATION_CODE: "


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique_object(items):
    result = {}
    for key, value in items:
        require(key not in result, f"Repeated JSON field: {key}")
        result[key] = value
    return result


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_object)


def epoch_ns(value, precision=None):
    match = EPOCH.fullmatch(value) if isinstance(value, str) else None
    require(match is not None, "Invalid guest epoch")
    seconds, fraction = match.groups()
    fraction = fraction or ""
    require(precision is None or len(fraction) == precision, "Wrong guest epoch precision")
    return int(seconds) * SECOND + int(fraction.ljust(9, "0"))


def host_ns(value):
    require(type(value) is int and value >= 0, "Invalid host monotonic sample")
    return value


def clock(args):
    manifest = read_json(args.manifest)
    require(isinstance(manifest, dict), "Expected a clock manifest object")
    mode = manifest.get("mode")
    require(mode in ("prestop", "confirm"), "Unknown clock mode")
    require(manifest.get("epoch_logging") is True, "Guest epoch logging was not verified")
    ready = epoch_ns(manifest.get("ready_epoch"), 3)
    checked = host_ns(manifest.get("checked_ns"))
    samples = manifest.get("samples")
    minimum = 2 if mode == "prestop" else 3
    require(isinstance(samples, list) and len(samples) >= minimum, "Insufficient clock samples")
    offsets = []
    previous_receive = 0
    for sample in samples:
        require(isinstance(sample, dict), "Expected a clock sample object")
        sent = host_ns(sample.get("sent_ns"))
        received = host_ns(sample.get("received_ns"))
        require(previous_receive <= sent < received <= checked, "Clock samples are out of order")
        wall = epoch_ns(sample.get("toybox_epoch"), 9)
        offsets.append((wall - received, wall - sent))
        previous_receive = received
    low = max(offset[0] for offset in offsets)
    high = min(offset[1] for offset in offsets)
    require(low <= high, "Guest and host clock samples have no common offset")

    # Logcat drops the sub-millisecond portion. Keep the entire ready interval.
    earliest_ready = ready - high
    latest_ready = ready + 999_999 - low
    require(checked >= latest_ready, "Cannot prove readiness before the check")
    age = checked - earliest_ready
    age_limit = (20 if mode == "prestop" else 30) * SECOND
    require(age <= age_limit, f"{mode} age upper bound exceeds {age_limit // SECOND}s")
    print(min(8 * SECOND, 30 * SECOND - age) if mode == "prestop" else age)


def seed(args):
    require(SELECTOR.fullmatch(args.selector), "Invalid selected instrumentation method")
    selected_class, selected_method = args.selector.split("#")
    identity = {"class": selected_class, "test": selected_method, "numtests": "1"}
    fields = {}
    started = canceled = False
    for line in args.transcript.read_text(encoding="utf-8").splitlines():
        if re.search(r"\bOK \([0-9]+ tests?\)", line):
            raise ValueError("Held seed reported successful instrumentation")
        if re.match(r"^(?:INSTRUMENTATION_(?:FAILED|ABORTED):|Error:|adb:|"
                    r"Exception occurred while executing|Security exception:)", line, re.I):
            raise ValueError("Held seed reported a dispatch failure")
        if line.startswith(STATUS):
            require(not started, "Unexpected status after the selected seed start")
            key, separator, value = line[len(STATUS):].partition("=")
            require(separator and key, "Malformed instrumentation status field")
            if key in identity:
                require(key not in fields, f"Repeated seed status field: {key}")
                fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            require(line == STATUS_CODE + "1" and not started and fields == identity,
                    "Expected one start for the exact selected seed")
            started = True
        elif line.startswith("INSTRUMENTATION_CODE:"):
            require(line == RUN_CODE + "0" and started and not canceled,
                    "Expected one cancellation after the seed start")
            canceled = True
        elif line.startswith("INSTRUMENTATION_RESULT:"):
            require(started and not canceled, "Instrumentation result is out of order")
        elif line.startswith("INSTRUMENTATION_STATUS:"):
            raise ValueError("Malformed instrumentation status")
    require(started and canceled, "Missing selected seed start or cancellation")


def stop(args):
    require(APP_ID.fullmatch(args.app) and args.user >= 0 and args.pid > 0, "Invalid stop identity")
    require(re.fullmatch(r"[A-Za-z0-9_-]{1,64}", args.attempt), "Invalid stop attempt")
    earliest = epoch_ns(args.earliest_epoch)
    latest = epoch_ns(args.latest_epoch)
    require(earliest < latest, "Invalid stop command window")
    request_pattern = re.compile(r"Force stopping (\S+) appid=([0-9]+) user=([0-9]+): (.+)")
    caller_pattern = r"from pid [1-9][0-9]*" + (r"(?: \([^)]+\))?" if args.api == 35 else "")
    abort_pattern = re.compile(
        rf"\bPARENT_ROOT_ABORT attempt={re.escape(args.attempt)} pid={args.pid}(?=\s|$)"
    )
    kill_pattern = re.compile(r"\[([0-9]+),([0-9]+),([^,]+),(-?[0-9]+),(.+)\]")
    exit_pattern = re.compile(rf"Process {args.pid} exited (.+)")
    requests, kills, exits = [], [], []
    for line in args.log.read_text(encoding="utf-8").splitlines():
        require(not abort_pattern.search(line), "The held attempt reported an abort")
        parsed = LOG_LINE.fullmatch(line)
        if not parsed:
            continue
        stamp, _, tag, message = parsed.groups()
        stamp = epoch_ns(stamp, 3)
        if tag == "ActivityManager":
            request = request_pattern.fullmatch(message)
            if request and request[1] == args.app and int(request[3]) == args.user:
                require(re.fullmatch(caller_pattern, request[4]), "Invalid force-stop caller")
                requests.append((stamp, request[4]))
        elif tag == "am_kill":
            killed = kill_pattern.fullmatch(message)
            require(killed, "Malformed am_kill event")
            user, pid, app, _, reason = killed.groups()
            if int(pid) == args.pid or (int(user) == args.user and app == args.app):
                require((int(user), int(pid), app) == (args.user, args.pid, args.app),
                        "Competing kill for the ready PID or app")
                if args.api == 35:
                    reason, separator, rss = reason.rpartition(",")
                    require(separator and re.fullmatch(r"-?[0-9]+", rss), "Missing API35 am_kill RSS")
                kills.append((stamp, reason))
        elif tag == "Zygote":
            exited = exit_pattern.fullmatch(message)
            if exited:
                require(exited[1] == "due to signal 9 (Killed)", "Ready PID exited without SIGKILL")
                exits.append(stamp)
    require(len(requests) == len(kills) == len(exits) == 1,
            "Expected one matching force-stop request, kill event and Zygote exit")
    requested, caller = requests[0]
    killed, reason = kills[0]
    expected = f"stop {args.app}" + (f" due to {caller}" if args.api == 35 else "")
    require(reason == expected, "Kill reason does not match the force-stop request")
    require(earliest <= requested <= killed <= exits[0] and exits[0] + 999_999 <= latest,
            "Stop evidence is outside the command window or out of order")


def custody(args):
    predecessor, candidate = args.predecessor_sha, args.candidate_sha
    require(all(re.fullmatch(r"[0-9a-f]{64}", sha) for sha in (predecessor, candidate))
            and predecessor != candidate, "Invalid held root identities")
    folder = args.directory
    pending = read_json(folder / "pending.json")
    require(isinstance(pending, dict) and type(pending.get("version")) is int
            and pending["version"] == 1 and pending.get("previous") == predecessor
            and pending.get("next") == candidate, "Pending marker does not bind both roots")
    root = (folder / "root.bin").read_bytes()
    previous = (folder / "previous.bin").read_bytes()
    prior = (folder / "prior-root.bin").read_bytes()
    require(hashlib.sha256(root).hexdigest() == candidate, "Live candidate hash differs")
    require(previous == prior and hashlib.sha256(prior).hexdigest() == predecessor,
            "Previous root differs from the independent predecessor")
    named = (folder / "named.gzc").read_bytes()
    require(named and named == (folder / "prior-named.gzc").read_bytes(),
            "Live named project differs from the independent copy")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True)
    clock_parser = commands.add_parser("clock")
    clock_parser.add_argument("manifest", metavar="MANIFEST", type=Path)
    clock_parser.set_defaults(check=clock)
    seed_parser = commands.add_parser("seed")
    seed_parser.add_argument("transcript", metavar="TRANSCRIPT", type=Path)
    seed_parser.add_argument("selector", metavar="SELECTOR")
    seed_parser.set_defaults(check=seed)
    stop_parser = commands.add_parser("stop")
    stop_parser.add_argument("log", metavar="LOG", type=Path)
    stop_parser.add_argument("api", metavar="API", type=int, choices=(29, 35))
    stop_parser.add_argument("user", metavar="USER", type=int)
    stop_parser.add_argument("app", metavar="APP")
    stop_parser.add_argument("pid", metavar="PID", type=int)
    stop_parser.add_argument("attempt", metavar="ATTEMPT")
    stop_parser.add_argument("earliest_epoch", metavar="EARLIEST_EPOCH")
    stop_parser.add_argument("latest_epoch", metavar="LATEST_EPOCH")
    stop_parser.set_defaults(check=stop)
    custody_parser = commands.add_parser("custody")
    custody_parser.add_argument("directory", metavar="DIR", type=Path)
    custody_parser.add_argument("predecessor_sha", metavar="PREDECESSOR_SHA")
    custody_parser.add_argument("candidate_sha", metavar="CANDIDATE_SHA")
    custody_parser.set_defaults(check=custody)
    args = parser.parse_args()
    try:
        args.check(args)
    except (OSError, UnicodeError, ValueError) as error:
        parser.exit(1, f"{parser.prog}: {error}\n")


if __name__ == "__main__":
    main()
