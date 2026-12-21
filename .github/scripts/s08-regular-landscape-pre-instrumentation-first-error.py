"""Prove stock display-0 landscape once, after final guest setup and before instrumentation."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time

SERIAL = "emulator-5554"
COMMANDS = {29: "set-user-rotation", 35: "user-rotation"}
DISPLAY = re.compile(r"(?m)^[ \t]*Display: mDisplayId=([0-9]+)(?: \(organized\))?[ \t]*$")
FRAMES = re.compile(r"(?m)^[ \t]*DisplayFrames w=([0-9]+) h=([0-9]+) r=([0-3])[ \t]*$")
CURRENT = re.compile(r"(?:^|[ \t])cur=([0-9]+)x([0-9]+)(?=[ \t\r\n]|$)", re.M)
FRAMEWORK = "set -e; getprop ro.build.version.sdk; getprop sys.boot_completed; cmd activity get-current-user; pidof system_server"
NATURAL = re.compile(r"[1-9][0-9]{0,8}")
WINDOW_DUMP_TIMEOUT = re.compile(
    r"(?m)^\*\*\* SERVICE 'window' DUMP TIMEOUT \([0-9]+ms\) EXPIRED \*\*\*$"
)


class GuestCommandFailed(RuntimeError):
    def __init__(self, label, status):
        super().__init__(f"{label} exited {status}")
        self.status = status


def require(condition, message):
    if not condition:
        raise ValueError(message)


def transport(raw):
    rows = [line.split() for line in raw.splitlines() if line.strip()]
    require(rows and rows[0] == ["List", "of", "devices", "attached"], "unrecognized ADB transport report")
    guest = rows[1:]
    require(len(guest) == 1 and guest[0][:2] == [SERIAL, "device"], "unexpected ADB serial or device state")
    ids = [field.removeprefix("transport_id:") for field in guest[0][2:] if field.startswith("transport_id:")]
    require(len(ids) == 1 and NATURAL.fullmatch(ids[0]), "missing or ambiguous ADB transport identity")
    return ids[0]


def framework(raw, api):
    rows = raw.splitlines()
    require(len(rows) == 4 and rows[:3] == [str(api), "1", "0"] and NATURAL.fullmatch(rows[3]),
            "unexpected API, boot status, active user or system_server PID")
    return int(rows[3])


def default_display(raw):
    require(not WINDOW_DUMP_TIMEOUT.search(raw), "window dumpsys timed out and returned a partial display report")
    displays = list(DISPLAY.finditer(raw))
    indexes = [i for i, match in enumerate(displays) if match[1] == "0"]
    require(len(indexes) == 1, "missing or ambiguous default-display record")
    index = indexes[0]
    stop = displays[index + 1].start() if index + 1 < len(displays) else len(raw)
    body = raw[displays[index].end():stop]
    frames = FRAMES.findall(body)
    dims = CURRENT.findall(body)
    require(len(frames) == 1 and len(dims) == 1, "missing or ambiguous live rotation/dimensions on display 0")
    width, height, rotation = map(int, frames[0])
    require(width > 0 and height > 0, "invalid live display dimensions")
    return int(rotation), width, height, tuple(map(int, dims[0]))


def admit(adb, directory, api):
    deadline = time.monotonic() + 15.0
    directory.mkdir(exist_ok=False)

    def remaining():
        value = deadline - time.monotonic()
        require(value > 0, "pre-instrumentation display deadline expired")
        return value

    def command(label, *args):
        try:
            result = subprocess.run([str(adb), *args], capture_output=True, timeout=min(4.0, remaining()))
            stdout, stderr, code = result.stdout, result.stderr, result.returncode
        except subprocess.TimeoutExpired as error:
            stdout, stderr, code = error.stdout or b"", error.stderr or b"", 124
        primary = GuestCommandFailed(label, code) if code else None
        if primary is None and stderr:
            primary = ValueError(f"{label} wrote unexpected stderr")
        for suffix, data in (("stdout", stdout), ("stderr", stderr), ("exit", f"{code}\n".encode("ascii"))):
            path = directory / f"{label}.{suffix}.txt"
            try:
                path.write_bytes(data)
            except OSError as write_error:
                note = f"Could not write {path.name}: {write_error}"
                if primary is None:
                    primary = write_error
                primary.add_note(note)
        if primary is not None:
            raise primary
        remaining()
        return stdout.decode("utf-8").replace("\r\n", "\n")

    device = transport(command("01-transport", "devices", "-l"))
    shell = ("-t", device, "shell", "-T")
    pid = framework(command("02-framework", *shell, FRAMEWORK), api)
    command("03-rotation-lock", *shell, "wm", COMMANDS[api], "lock", "1")

    sample = 0
    while True:
        sample += 1
        observation = command(f"04-display-{sample:02}", *shell, "dumpsys", "-t", "2", "window", "displays")
        rotation, width, height, current = default_display(observation)
        if rotation == 1 and width > height and current == (width, height):
            break
        time.sleep(min(0.2, remaining()))

    final_pid = framework(command("05-framework", *shell, FRAMEWORK), api)
    final_device = transport(command("06-transport", "devices", "-l"))
    require(pid == final_pid and device == final_device, "framework or ADB transport changed during rotation")
    remaining()
    positive = {
        "version": 1, "phase": "after-final-stock-setup-before-first-instrumentation",
        "api": api, "serial": SERIAL, "user": 0, "transportId": int(device), "systemServerPid": pid,
        "displayId": 0, "rotation": rotation, "logicalWidthPx": width, "logicalHeightPx": height,
        "displaySample": sample, "mutation": ["wm", COMMANDS[api], "lock", "1"],
    }
    with (directory / "landscape.json").open("x", encoding="utf-8", newline="\n") as destination:
        destination.write(json.dumps(positive, indent=2) + "\n")
    return positive


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api", type=int, choices=COMMANDS, required=True)
    parser.add_argument("--sdk-root", type=Path, required=True)
    parser.add_argument("--receipts", type=Path, required=True)
    args = parser.parse_args()
    adb = (args.sdk_root / "platform-tools" / "adb").resolve(strict=True)
    try:
        admit(adb, args.receipts, args.api)
    except GuestCommandFailed as primary:
        status = primary.status if primary.status > 0 else 128 - primary.status
        details = "\n".join((str(primary), *getattr(primary, "__notes__", ())))
        parser.exit(status, details + "\n")


if __name__ == "__main__":
    main()
