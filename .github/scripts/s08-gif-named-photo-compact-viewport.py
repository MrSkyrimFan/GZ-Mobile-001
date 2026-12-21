#!/usr/bin/env python3
"""Set the disposable stock PHOTO GIF viewport before the one instrumented Activity starts."""

import argparse
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path


SERIAL = "emulator-5554"
DISPLAY = "0"
USER = "0"
SIZE = "640x720"
DENSITY = "320"
FONT_SCALE = "2.0"


class Rejected(Exception):
    pass


def require(condition, message):
    if not condition:
        raise Rejected(message)


def retain(path, data):
    with path.open("xb") as stream:
        stream.write(data)


def display_value(output, label, value_pattern):
    match = re.fullmatch(rf"Physical {label}: ({value_pattern})(?:\nOverride {label}: ({value_pattern}))?", output)
    require(match is not None, f"Display 0 returned ambiguous or missing {label}: {output!r}")
    return match[2] or match[1]


def configure(args, *, run=subprocess.run, now=time.monotonic, environment=os.environ):
    require(args.serial == SERIAL and args.api in (29, 35), "Expected the stock API 29/35 emulator-5554")
    require(environment.get("GITHUB_ACTIONS") == "true", "The PHOTO viewport requires an isolated hosted guest")
    require(args.sdk_root.is_absolute(), "Expected the action-provisioned absolute SDK root")
    adb = args.sdk_root / "platform-tools" / "adb"
    require(adb.is_file(), "The action-provisioned adb is missing")
    args.receipts.mkdir()
    deadline = now() + 30

    def command(stem, *parts, guest=True):
        remaining = deadline - now()
        require(remaining > 0, f"Viewport deadline expired before {stem}")
        argv = [str(adb), "-s", args.serial, "shell", "-T", *parts] if guest else [str(adb), *parts]
        try:
            result = run(argv, capture_output=True, check=False, timeout=min(remaining, 5))
            code, stdout, stderr = result.returncode, result.stdout, result.stderr
        except subprocess.TimeoutExpired as exc:
            code, stdout, stderr = 124, exc.stdout or b"", exc.stderr or b""
        except OSError as exc:
            code, stdout, stderr = 127, b"", str(exc).encode("utf-8")
        error = Rejected(f"{stem}: adb exit {code}") if code else None
        for leaf, value in (("stdout", stdout), ("stderr", stderr), ("exit-code", f"{code}\n".encode("ascii"))):
            try:
                retain(args.receipts / f"{stem}.{leaf}.txt", value)
            except OSError as exc:
                if error is None:
                    error = exc
                else:
                    error.add_note(f"Could not retain {stem}.{leaf}: {exc}")
        if error is not None:
            raise error
        require(not stderr, f"{stem}: unexpected adb stderr")
        return stdout.decode("utf-8").replace("\r\n", "\n").removesuffix("\n")

    def transport(stem):
        rows = command(stem, "devices", "-l", guest=False).splitlines()
        require(len(rows) == 2 and rows[0] == "List of devices attached", "Expected exactly one ADB transport")
        words = rows[1].split()
        ids = [word for word in words[2:] if re.fullmatch(r"transport_id:[1-9][0-9]*", word)]
        require(words[:2] == [args.serial, "device"] and len(ids) == 1, "Wrong, offline or unbound ADB transport")
        return ids[0]

    def current_user(stem):
        require(command(stem, "cmd", "activity", "get-current-user") == USER, "PHOTO viewport requires current user 0")

    def viewport(stage):
        return {
            "size": display_value(command(f"{stage}-size", "wm", "size", "-d", DISPLAY), "size", r"[1-9][0-9]*x[1-9][0-9]*"),
            "density": display_value(command(f"{stage}-density", "wm", "density", "-d", DISPLAY), "density", r"[1-9][0-9]*"),
            "fontScale": command(f"{stage}-font-scale", "settings", "--user", USER, "get", "system", "font_scale"),
        }

    serial_transport = transport("before-transport")
    for key, expected in (("ro.kernel.qemu", "1"), ("ro.build.version.sdk", str(args.api)), ("sys.boot_completed", "1")):
        require(command(key, "getprop", key) == expected, f"Unexpected stock guest {key}")
    current_user("before-user")
    previous = viewport("original")
    for stem, parts in (
        ("set-size", ("wm", "size", SIZE, "-d", DISPLAY)),
        ("set-density", ("wm", "density", DENSITY, "-d", DISPLAY)),
        ("set-font-scale", ("settings", "--user", USER, "put", "system", "font_scale", FONT_SCALE)),
    ):
        require(command(stem, *parts) == "", f"{stem}: unexpected setter stdout")

    effective = viewport("effective")
    require(effective["size"] == SIZE, f"Display 0 size differs: {effective['size']}")
    require(effective["density"] == DENSITY, f"Display 0 density differs: {effective['density']}")
    require(re.fullmatch(r"2(?:\.0+)?", effective["fontScale"]), f"User 0 font scale differs: {effective['fontScale']!r}")
    current_user("after-user")
    require(transport("after-transport") == serial_transport, "ADB transport changed during PHOTO viewport setup")
    require(now() < deadline, "Viewport deadline expired before publication")

    proof = {
        "version": 1,
        "phase": "pre-instrumentation-photo-gif-viewport",
        "serial": args.serial,
        "transport": serial_transport,
        "api": args.api,
        "user": int(USER),
        "display": int(DISPLAY),
        "sizePx": [640, 720],
        "densityDpi": int(DENSITY),
        "fontScale": 2.0,
        "original": previous,
        "effective": effective,
    }
    literal = (json.dumps(proof, indent=2, sort_keys=True) + "\n").encode("utf-8")
    output = args.receipts / "viewport-config.json"
    retain(output, literal)
    require(output.read_bytes() == literal, "Exact PHOTO viewport receipt readback failed")
    return proof


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api", required=True, type=int, choices=(29, 35))
    parser.add_argument("--serial", required=True)
    parser.add_argument("--sdk-root", required=True, type=Path)
    parser.add_argument("--receipts", required=True, type=Path)
    args = parser.parse_args()
    try:
        configure(args)
    except (Rejected, OSError, ValueError) as exc:
        print(str(exc), file=sys.stderr)
        for note in getattr(exc, "__notes__", ()):
            print(note, file=sys.stderr)
        return 65
    return 0


if __name__ == "__main__":
    sys.exit(main())
