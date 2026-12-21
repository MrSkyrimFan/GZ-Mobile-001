#!/usr/bin/env python3
"""Observe and configure the disposable S08 Develop Looks guest before instrumentation."""

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

SERIAL = "emulator-5554"
ARGUMENT = "developLooksStockIme"
APP_PACKAGES = ("com.greenezone.gzphotoeditor.phonetest.v29", "com.greenezone.gzphotoeditor.phonetest.v29.test")
BOOT_UUID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
SYSTEM_APK = re.compile(r"/(?:system|product|system_ext|vendor|odm|oem)(?:/[-A-Za-z0-9_.+]+)+\.apk")
COMPONENT = re.compile(r"([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+)/(\.?[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)", re.ASCII)


class Rejected(Exception):
    pass


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def save(path, value):
    with path.open("xb") as stream:
        stream.write(value)


def json_bytes(value):
    return (json.dumps(value, sort_keys=True, indent=2) + "\n").encode("utf-8")


def component(text):
    found = COMPONENT.fullmatch(text)
    require(found is not None, "Missing or malformed flattened IME component")
    package, name = found.groups()
    return package, package + name if name.startswith(".") else name


def apk_path(path):
    require(SYSTEM_APK.fullmatch(path) and not {".", ".."}.intersection(path.split("/")),
            "IME APK does not have an admitted stock partition path")
    return path


def match_display(text, label, number, expected):
    matches = re.fullmatch(
        rf"Physical {label}: ({number})(?:\nOverride {label}: ({number}))?", text)
    require(matches is not None, f"Ambiguous display-0 {label} output")
    effective = matches[2] or matches[1]
    require(effective == expected, f"Display-0 {label} is {effective}, expected {expected}")
    return effective


def bind_image(args, *, retain=True):
    root = args.sdk_root.resolve(strict=True)
    identity = f"system-images;android-{args.api};google_apis;x86_64"
    image = root.joinpath(*identity.split(";")).resolve(strict=True)
    config = args.avd_config.read_bytes()
    paths = re.findall(rb"(?m)^image\.sysdir\.1[ \t]*=[ \t]*([^\r\n]+)", config)
    require(len(paths) == 1, "Expected one AVD image.sysdir.1")
    selected = Path(paths[0].decode("utf-8").strip())
    require((root / selected).resolve(strict=True) == image, "AVD uses a different SDK image")

    props = (image / "source.properties").read_bytes()
    package_xml = (image / "package.xml").read_bytes()
    matches = re.findall(rb"(?m)^Pkg\.Revision[ \t]*=[ \t]*([1-9]\d*(?:\.\d+){0,2})[ \t]*\r?$", props)
    require(len(matches) == 1, "Expected one stable SDK image revision")
    packages = [item for item in ET.fromstring(package_xml) if item.tag.rsplit("}", 1)[-1] == "localPackage"]
    require(len(packages) == 1 and packages[0].get("path") == identity, "Wrong installed SDK image package")
    revisions = [item for item in packages[0] if item.tag.rsplit("}", 1)[-1] == "revision"]
    require(len(revisions) == 1, "Expected one SDK package XML revision")
    rev = {}
    for item in revisions[0]:
        key = item.tag.rsplit("}", 1)[-1]
        require(key in {"major", "minor", "micro"} and key not in rev
                and re.fullmatch(r"\d+", item.text or ""), "Invalid stable SDK package XML revision")
        rev[key] = int(item.text)
    parsed = [int(part) for part in matches[0].split(b".")]
    require(parsed + [0] * (3 - len(parsed)) == [rev.get(key, 0) for key in ("major", "minor", "micro")],
            "Installed SDK revision metadata disagrees")
    build_props = (image / "build.prop").read_bytes()
    fingerprints = re.findall(rb"(?m)^ro\.system\.build\.fingerprint=([A-Za-z0-9_.:/+-]+)\r?$", build_props)
    require(len(fingerprints) == 1, "Missing unique SDK system build fingerprint")
    if retain:
        for name, value in {"source.properties": props, "package.xml": package_xml, "build.prop": build_props,
                            "avd-config.ini": config}.items():
            save(args.receipts / name, value)
    return root, {
        "package": identity, "revision": matches[0].decode("ascii"),
        "sourcePropertiesSha256": hashlib.sha256(props).hexdigest(),
        "buildPropertiesSha256": hashlib.sha256(build_props).hexdigest(),
        "systemBuildFingerprint": fingerprints[0].decode("ascii"),
        "packageXmlSha256": hashlib.sha256(package_xml).hexdigest(),
        "avdConfigSha256": hashlib.sha256(config).hexdigest(),
    }


def unique_json(pairs):
    data = {}
    for key, value in pairs:
        require(key not in data, f"Duplicate evidence field: {key}")
        data[key] = value
    return data


def run_identity(environment):
    identity = {
        "wrapper": environment.get("GITHUB_SHA"),
        "run": environment.get("GITHUB_RUN_ID"),
        "attempt": environment.get("GITHUB_RUN_ATTEMPT"),
        "job": environment.get("GITHUB_JOB"),
    }
    patterns = {"wrapper": r"[0-9a-f]{40}", "run": r"[1-9]\d*", "attempt": r"[1-9]\d*",
                "job": r"[A-Za-z_][A-Za-z0-9_-]*"}
    require(all(re.fullmatch(pattern, identity[key] or "") for key, pattern in patterns.items()),
            "Missing exact hosted run identity")
    return identity


def launch_cutoff(args, *, run=subprocess.run, environment=os.environ, proc=Path("/proc"),
                  now_ticks=None):
    require(args.serial == SERIAL and args.api in (29, 35), "Only the stock emulator-5554 tiers are admitted")
    identity = run_identity(environment)
    args.receipts.mkdir()
    root, image = bind_image(args)
    boot = (proc / "sys/kernel/random/boot_id").read_text().strip()
    require(BOOT_UUID.fullmatch(boot), "Missing host boot ID")
    check = run(["ss", "-H", "-ltn", "sport = :5554"], capture_output=True, check=False, timeout=6)
    require(check.returncode == 0 and not check.stderr and not check.stdout.strip(),
            "Emulator console port is already occupied before the action launches")
    if now_ticks is None:
        now_ticks = int(time.clock_gettime(time.CLOCK_BOOTTIME) * os.sysconf("SC_CLK_TCK"))
    require(type(now_ticks) is int and now_ticks > 0, "Missing prelaunch host clock")
    save(args.prelaunch, json_bytes({
        "version": 1, "run": identity, "serial": args.serial, "hostBootId": boot,
        "startAfterTicks": now_ticks, "sdkRoot": str(root),
        "avdConfigPath": str(args.avd_config.resolve(strict=True)),
        "image": {key: value for key, value in image.items() if key != "avdConfigSha256"},
    }))


def bind_host_boot(args, root, image, run, environment, proc):
    marker_bytes = args.prelaunch.read_bytes()
    require(len(marker_bytes) <= 4096, "Prelaunch receipt is oversized")
    marker = json.loads(marker_bytes, object_pairs_hook=unique_json)
    identity = run_identity(environment)
    require(isinstance(marker, dict) and set(marker) == {
        "version", "run", "serial", "hostBootId", "startAfterTicks", "sdkRoot", "avdConfigPath", "image"
    } and marker["version"] == 1 and marker["run"] == identity and marker["serial"] == args.serial
            and marker["sdkRoot"] == str(root) and marker["avdConfigPath"] == str(args.avd_config.resolve(strict=True))
            and marker["image"] == {key: value for key, value in image.items() if key != "avdConfigSha256"}
            and marker["hostBootId"] == (proc / "sys/kernel/random/boot_id").read_text().strip()
            and type(marker["startAfterTicks"]) is int and marker["startAfterTicks"] > 0,
            "Prelaunch receipt does not bind this host boot, run, job and emulator serial")
    live = run(["ss", "-H", "-ltnp", "sport = :5554"], capture_output=True, check=False, timeout=6)
    require(live.returncode == 0 and not live.stderr, "Cannot inspect the emulator console socket owner")
    rows = live.stdout.decode("utf-8").splitlines()
    owners = set()
    for row in rows:
        fields = row.split(maxsplit=5)
        require(len(fields) == 6 and fields[0] == "LISTEN"
                and fields[3] in {"127.0.0.1:5554", "[::1]:5554"}, "Unexpected console listener")
        pids = re.findall(r"\bpid=([1-9]\d*)\b", fields[5])
        require(len(pids) == 1, "Ambiguous emulator console socket owner")
        owners.add(pids[0])
    require(len(owners) == 1, "Expected one host PID for emulator-5554")
    pid = owners.pop()
    process = proc / pid
    binary = (process / "exe").resolve(strict=True)
    require(binary.is_relative_to(root / "emulator") and binary.name in {
        "emulator", "qemu-system-x86_64", "qemu-system-x86_64-headless"
    }, "Console owner is outside the provisioned emulator SDK")
    stat = (process / "stat").read_text().rsplit(")", 1)
    columns = stat[1].split() if len(stat) == 2 else []
    require(len(columns) > 19 and re.fullmatch(r"[1-9]\d*", columns[19]), "Missing emulator host start time")
    start = int(columns[19])
    require(start > marker["startAfterTicks"], "Console owner predates the empty-port admission")
    argv = (process / "cmdline").read_bytes().rstrip(b"\0").decode("utf-8").split("\0")

    def operand(flag, value):
        return argv.count(flag) == 1 and argv[argv.index(flag) + 1:argv.index(flag) + 2] == [value]

    require(operand("-avd", "test") and operand("-port", "5554")
            and argv.count("-no-snapshot") == argv.count("-wipe-data") == 1
            and not any(word.split("=", 1)[0] in {
                "-sysdir", "-system", "-vendor", "-kernel", "-ramdisk", "-data", "-initdata",
                "-datadir", "-snapshot", "-snapshot-storage", "-writable-system", "-qemu",
            } for word in argv[1:]), "Actual console owner lacks exact clean, no-snapshot AVD launch")
    return {
        "run": identity, "hostBootId": marker["hostBootId"], "pid": int(pid), "startTicks": start,
        "serial": args.serial, "avd": "test", "noSnapshot": True, "wipeData": True,
        "prelaunchSha256": hashlib.sha256(marker_bytes).hexdigest(),
    }


def stable_image(image):
    return {key: value for key, value in image.items() if key != "avdConfigSha256"}


def read_factory(args, image):
    literal = args.factory_receipt.read_bytes()
    sha = hashlib.sha256(literal).hexdigest()
    require(len(literal) <= 16384 and sha == args.factory_sha256, "Factory IME snapshot differs from its pre-install digest")
    proof = json.loads(literal, object_pairs_hook=unique_json)
    require(isinstance(proof, dict) and set(proof) == {
        "version", "phase", "api", "image", "hostBoot", "kernelBootId", "frameworkPid", "transport",
        "user", "appPackagesAbsent", "ime", "originalDisplay",
    } and proof["version"] == 3 and proof["phase"] == "factory-before-install"
            and type(proof["api"]) is int and proof["api"] == args.api
            and proof["user"] == 0 and proof["image"] == stable_image(image)
            and proof["appPackagesAbsent"] == list(APP_PACKAGES)
            and isinstance(proof["kernelBootId"], str) and BOOT_UUID.fullmatch(proof["kernelBootId"])
            and type(proof["frameworkPid"]) is int and proof["frameworkPid"] > 0
            and isinstance(proof["transport"], str)
            and re.fullmatch(r"transport_id:[1-9]\d*", proof["transport"]),
            "Factory IME snapshot lacks this image, user, app absence or boot provenance")
    save(args.receipts / "factory-before-install.json", literal)
    return proof, sha


def observe(args, run=subprocess.run, *, environment=os.environ, proc=Path("/proc")):
    require(args.serial == SERIAL, "Only the invocation-owned emulator-5554 is admitted")
    require(args.api in (29, 35), "Unsupported stock guest API")
    args.receipts.mkdir()
    root, image = bind_image(args)
    if args.capture_factory:
        factory, factory_hash = None, None
    else:
        factory, factory_hash = read_factory(args, image)
    adb = root / "platform-tools" / "adb"
    require(adb.is_file(), "Provisioned platform-tools adb is unavailable")
    cutoff = time.monotonic() + 45

    def command(name, *words, shell=True):
        left = cutoff - time.monotonic()
        require(left > 0, f"Setup deadline exhausted before {name}")
        argv = ([str(adb), "-s", args.serial, "shell", "-T", *words] if shell else [str(adb), *words])
        try:
            result = run(argv, capture_output=True, check=False, timeout=min(6, left))
            status = result.returncode
            stdout, stderr = result.stdout, result.stderr
        except subprocess.TimeoutExpired as exc:
            status, stdout, stderr = 124, exc.stdout or b"", exc.stderr or b""
        except OSError as exc:
            status, stdout, stderr = 127, b"", str(exc).encode("utf-8")
        primary = Rejected(f"{name}: command exit {status}") if status else None
        for suffix, value in (
            ("stdout", stdout), ("stderr", stderr), ("exit-code", f"{status}\n".encode("ascii")),
        ):
            try:
                save(args.receipts / f"{name}.{suffix}.txt", value)
            except OSError as exc:
                if primary is None:
                    primary = exc
                else:
                    primary.add_note(f"Could not retain {name}.{suffix}: {exc}")
        if primary is not None:
            raise primary
        require(not stderr, f"{name}: guest emitted stderr")
        return stdout.decode("utf-8").replace("\r\n", "\n").removesuffix("\n")

    def transport(stage):
        lines = command(f"{stage}-adb-devices", "devices", "-l", shell=False).splitlines()
        require(len(lines) == 2 and lines[0] == "List of devices attached",
                "Expected one exclusive ADB transport")
        fields = lines[1].split()
        ids = [entry for entry in fields[2:] if re.fullmatch(r"transport_id:[1-9]\d*", entry)]
        require(fields[:2] == [args.serial, "device"] and len(ids) == 1,
                "Wrong, offline or unbound ADB transport")
        return ids[0]

    def current_user(stage):
        require(command(f"{stage}-user", "cmd", "activity", "get-current-user") == "0",
                f"{stage}: current guest user is not 0")

    def ime(stage):
        selected = command(f"{stage}-selected-ime", "settings", "--user", "0", "get",
                           "secure", "default_input_method")
        package, service = component(selected)
        enabled = [component(row) for row in command(f"{stage}-enabled-ime", "ime", "list", "-s").splitlines()]
        require(enabled.count((package, service)) == 1, f"{stage}: selected IME is not uniquely enabled")
        installed = [component(row) for row in command(
            f"{stage}-registered-ime", "ime", "list", "-a", "-s").splitlines()]
        require([entry for entry in installed if entry[0] == package] == [(package, service)],
                f"{stage}: selected package does not uniquely identify its registered IME service")
        return selected, package, service

    def guest_generation(stage):
        boot_id = command(f"{stage}-kernel-boot-id", "cat", "/proc/sys/kernel/random/boot_id")
        require(BOOT_UUID.fullmatch(boot_id), f"{stage}: invalid guest kernel boot identity")
        pid = command(f"{stage}-framework-pid", "pidof", "system_server")
        require(re.fullmatch(r"[1-9]\d*", pid), f"{stage}: missing unique live system_server PID")
        return boot_id, int(pid)

    def verify_app_inventory(stage):
        words = ("pm", "list", "packages", "-u", "--user", "0") if args.capture_factory else (
            "pm", "list", "packages", "--user", "0")
        inventory = command(f"{stage}-app-inventory", *words).splitlines()
        require(inventory.count("package:android") == 1, "Guest package inventory is incomplete")
        for package in APP_PACKAGES:
            present = inventory.count(f"package:{package}")
            require(present == (0 if args.capture_factory else 1),
                    f"{package}: expected {'absent before install' if args.capture_factory else 'installed before dispatch'}")

    host_boot = bind_host_boot(args, root, image, run, environment, proc)
    if factory is not None:
        require(factory["hostBoot"] == host_boot, "Factory snapshot is from another host launch")
    selected_transport = transport("before")
    for prop, expected in (("ro.kernel.qemu", "1"), ("ro.build.version.sdk", str(args.api)),
                           ("ro.product.cpu.abi", "x86_64"), ("sys.boot_completed", "1")):
        require(command(prop, "getprop", prop) == expected, f"Guest property {prop} differs")
    fingerprint = command("build-fingerprint", "getprop", "ro.build.fingerprint")
    require(re.fullmatch(r"[A-Za-z0-9_.:/+-]+", fingerprint), "Missing or malformed guest fingerprint")
    require(command("system-build-fingerprint", "getprop", "ro.system.build.fingerprint") == image["systemBuildFingerprint"],
            "Live system fingerprint differs from the authenticated host SDK image")
    current_user("before")
    kernel_boot, framework_pid = guest_generation("before")
    if factory is not None:
        require(factory["kernelBootId"] == kernel_boot, "Guest kernel rebooted after the factory snapshot")
        if args.api == 29:
            require(factory["frameworkPid"] != framework_pid, "API29 stock heap framework restart is unobserved")
        else:
            require(factory["frameworkPid"] == framework_pid and factory["transport"] == selected_transport,
                    "API35 factory framework or ADB transport was replaced")
    verify_app_inventory("before")
    selected, package, service = ime("before")
    package_rows = command("system-package", "pm", "list", "packages", "-s", "-f",
                           "--user", "0", package).splitlines()
    paths = [row[len("package:"):-len(package)-1] for row in package_rows
             if row.startswith("package:") and row.endswith("=" + package)]
    require(len(paths) == 1, "Expected one exact selected system package")
    base = apk_path(paths[0])
    rows = command("package-path", "pm", "path", "--user", "0", package).splitlines()
    require(rows and all(row.startswith("package:") for row in rows), "Malformed selected package paths")
    apks = [apk_path(row.removeprefix("package:")) for row in rows]
    require(len(set(apks)) == len(apks) and base in apks
            and all(Path(path).parent == Path(base).parent for path in apks),
            "Selected package paths differ from the system base or have ambiguous splits")
    apk_hashes = {}
    for index, path in enumerate(apks):
        answer = command(f"stock-apk-{index}-sha256", "sha256sum", path)
        match = re.fullmatch(r"([0-9a-f]{64})[ \t]+" + re.escape(path), answer)
        require(match is not None, "Unexpected stock APK SHA-256 path or value")
        apk_hashes[path] = match[1]

    observed_ime = {"component": selected, "package": package, "service": service,
                    "baseApk": base, "apksSha256": apk_hashes}
    original_display = {
        "size": command("original-size", "wm", "size", "-d", "0"),
        "density": command("original-density", "wm", "density", "-d", "0"),
        "fontScale": command("original-font-scale", "settings", "--user", "0", "get", "system", "font_scale"),
    }

    def same_live_generation(stage):
        current_user(stage)
        require(guest_generation(stage) == (kernel_boot, framework_pid),
                f"{stage}: guest kernel or framework changed during this observation")
        require(ime(stage) == (selected, package, service), f"{stage}: selected IME changed during observation")
        require(transport(stage) == selected_transport, f"{stage}: ADB transport changed during observation")
        require(bind_host_boot(args, root, image, run, environment, proc) == host_boot,
                f"{stage}: host console owner changed during observation")
        require(time.monotonic() < cutoff, f"{stage}: observation expired before publication")

    if args.capture_factory:
        require(re.fullmatch(r"Physical size: [1-9]\d*x[1-9]\d*", original_display["size"])
                and re.fullmatch(r"Physical density: [1-9]\d*", original_display["density"]),
                "Guest display already has a size or density override")
        same_live_generation("factory-close")
        verify_app_inventory("factory-close")
        require(time.monotonic() < cutoff, "Factory observation expired before publication")
        literal = json_bytes({
            "version": 3, "phase": "factory-before-install", "api": args.api, "user": 0,
            "image": stable_image(image), "hostBoot": host_boot, "kernelBootId": kernel_boot,
            "frameworkPid": framework_pid, "transport": selected_transport,
            "appPackagesAbsent": list(APP_PACKAGES), "ime": observed_ime, "originalDisplay": original_display,
        })
        save(args.factory_receipt, literal)
        require(args.factory_receipt.read_bytes() == literal, "Factory receipt failed exact readback")
        return hashlib.sha256(literal).hexdigest()

    require(factory["ime"] == observed_ime, "Live selected IME or APK bytes differ from the factory snapshot")
    require(factory["originalDisplay"] == original_display, "Display settings changed after the factory snapshot")
    current_user("before-display")
    require(command("set-size", "wm", "size", "640x1120", "-d", "0") == "", "set-size: unexpected setter output")
    require(command("set-density", "wm", "density", "320", "-d", "0") == "", "set-density: unexpected setter output")
    require(command("set-font-scale", "settings", "--user", "0", "put", "system", "font_scale", "2.0") == "", "set-font-scale: unexpected setter output")
    size = match_display(command("display-size", "wm", "size", "-d", "0"), "size", r"[1-9]\d*x[1-9]\d*", "640x1120")
    density = match_display(command("display-density", "wm", "density", "-d", "0"), "density", r"[1-9]\d*", "320")
    scale = command("font-scale", "settings", "--user", "0", "get", "system", "font_scale")
    require(re.fullmatch(r"2(?:\.0+)?", scale), "User-0 font scale is not 2.0")
    same_live_generation("dispatch-close")

    proof = {
        "version": 3, "phase": "pre-dispatch", "serial": args.serial, "transport": selected_transport, "api": args.api,
        "fingerprint": fingerprint, "image": image, "factoryReceiptSha256": factory_hash,
        "factoryTransport": factory["transport"], "factoryFrameworkPid": factory["frameworkPid"],
        "hostBoot": host_boot, "kernelBootId": kernel_boot, "frameworkPid": framework_pid,
        "user": 0, "display": 0,
        "sizePx": [int(value) for value in size.split("x")], "densityDpi": int(density), "fontScale": 2.0,
        "ime": observed_ime,
        "instrumentationArgument": {"key": ARGUMENT, "value": selected},
    }
    literal = json_bytes(proof)
    output = args.receipts / "stock-ime-setup.json"
    save(output, literal)
    require(output.read_bytes() == literal, "Pre-dispatch receipt failed exact readback")
    return selected


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api", type=int, choices=(29, 35), required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--sdk-root", type=Path, required=True)
    parser.add_argument("--avd-config", type=Path, required=True)
    parser.add_argument("--receipts", type=Path, required=True)
    phase = parser.add_mutually_exclusive_group()
    phase.add_argument("--capture-prelaunch", action="store_true")
    phase.add_argument("--capture-factory", action="store_true")
    parser.add_argument("--prelaunch", type=Path, required=True)
    parser.add_argument("--factory-receipt", type=Path)
    parser.add_argument("--factory-sha256")
    args = parser.parse_args()
    if not args.capture_prelaunch and args.factory_receipt is None:
        parser.error("--factory-receipt is required after launch")
    if args.capture_prelaunch or args.capture_factory:
        if args.factory_sha256 is not None:
            parser.error("--factory-sha256 is only accepted at pre-dispatch")
    elif not re.fullmatch(r"[0-9a-f]{64}", args.factory_sha256 or ""):
        parser.error("--factory-sha256 must be the captured pre-install receipt digest")
    try:
        if args.capture_prelaunch:
            launch_cutoff(args)
        else:
            print(observe(args))
    except (Rejected, OSError, ValueError, ET.ParseError, subprocess.TimeoutExpired) as exc:
        print(str(exc), file=sys.stderr)
        for note in getattr(exc, "__notes__", ()):
            print(note, file=sys.stderr)
        return 65
    return 0


if __name__ == "__main__":
    sys.exit(main())
