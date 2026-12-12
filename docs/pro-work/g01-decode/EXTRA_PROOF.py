#!/usr/bin/env python3
"""Verify additional frozen selector, installation and durable-guest witnesses.

Run only after VERIFIER.py inputs and tiers have verified the immutable archives.
This adds checks to those receipts; it does not download, execute or rewrite APKs.
"""
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

def require(value, message):
    if not value:
        raise AssertionError(message)

def digest(data):
    return hashlib.sha256(data).hexdigest()

def text(archive, name):
    return archive.read(name).decode("utf-8").replace("\r\n", "\n")

def run(folder, config_path):
    config = json.loads(config_path.read_text())
    verified = json.loads((folder / "RECEIPTS.json").read_text())
    inputs = json.loads((folder / "INPUTS.json").read_text())
    for record in (verified, inputs):
        for key in ("run", "application", "applicationTree", "check"):
            require(record[key] == config[key], "Receipt/config mismatch: " + key)
    require(inputs["selectors"] == config["selectors"], "Input selectors differ")
    selector_bytes = (",".join(config["selectors"]) + "\n").encode("ascii")
    require(len(config["selectors"]) == len(set(config["selectors"])) == 18,
            "Expected exact unique 18-method scope")
    require(len(selector_bytes) == 1921 and
            digest(selector_bytes) == "edbf7dede351cfcd4d17518bd5ca444587b058121d570ebb25508273b3b527b1",
            "Expected frozen scope byte identity")
    with zipfile.ZipFile(folder / "inputs.zip") as archive:
        require(archive.read("precheck-methods.csv") == selector_bytes, "Build selector bytes differ")
    result = {}
    package_sets = []
    for api in ("29", "35"):
        metadata = config["artifacts"]["api" + api]
        previous = verified["archives"]["api" + api]
        require(previous["id"] == metadata["id"] and
                previous["bytes"] == metadata["size_in_bytes"] ==
                (folder / ("api" + api + ".zip")).stat().st_size,
                "Verified archive association differs")
        with zipfile.ZipFile(folder / ("api" + api + ".zip")) as archive:
            require(archive.read("methods.csv") == selector_bytes, "Tier selector bytes differ")
            require(text(archive, "runner-status.txt") == "ordinary=0\nrecovery=not-requested\n",
                    "Ordinary/recovery result differs")
            packages = text(archive, "packages.txt").strip().splitlines()
            require(len(packages) == 3, "Package receipt length")
            app_id, test_id, runner = packages
            package_sets.append(packages)
            absence = text(archive, "preinstall-package-absence.txt")
            users = re.findall(r"^preinstall package query: pm list packages -u --user ([0-9]+)$",
                               absence, re.M)
            require(len(users) == 1, "Expected unique preinstall user")
            user = users[0]
            for package in (app_id, test_id):
                require(len(re.findall(r"^" + re.escape(package) + r": absent$", absence, re.M)) == 1,
                        "Missing or duplicate absence witness")
                require(not re.search(r"^" + re.escape(package) + r": present$", absence, re.M),
                        "Installed package already present")
            actual_hash_paths = []
            for line in text(archive, "apks.sha256").splitlines():
                match = re.fullmatch(r"([0-9a-f]{64})\s+[*]?(.+)", line)
                require(match is not None, "Malformed exact input path receipt")
                actual_hash_paths.append(match.groups())
            require(actual_hash_paths == [
                (inputs["apks"]["app.apk"]["sha256"], "pilot-input/app.apk"),
                (inputs["apks"]["test.apk"]["sha256"], "pilot-input/test.apk")
            ], "Hash/install input path binding differs")
            raw = text(archive, "ordinary.instrumentation.txt")
            item = {"preinstallUser": int(user), "exactInputPaths": "PASS",
                    "selectorByteDigest": digest(selector_bytes),
                    "ordinaryStatus": 0, "recovery": "not-requested"}
            if api == "29":
                excluded = {"ordinary.selector-transfer.txt", "guest-instrumentation.sh",
                            "guest-capture-status.txt", "guest-terminal.txt",
                            "guest-dispatch.exit-code.txt"}
                require(not excluded.intersection(archive.namelist()),
                        "Unexpected durable or selector-transfer receipt on API29 short route")
                require(not re.search(r"^GZ_SHARD_INSTRUMENTATION_(?:START|EXIT=)", raw, re.M),
                        "Unexpected durable marker on API29 short route")
                item.update(route="short direct ADB arguments",
                            completion="Direct ADB/capture status, exact raw protocol and terminal -1 verified by VERIFIER.py",
                            initializedGuestProofIsNotIndependent=True,
                            setupReceiptSha256=digest(archive.read("guest-setup.txt")))
            else:
                transfer = text(archive, "ordinary.selector-transfer.txt")
                require(re.findall(r"^selector SHA-256: ([0-9a-f]{64})$", transfer, re.M) ==
                        [digest(selector_bytes)], "Guest selector-transfer digest differs")
                require(len(re.findall(r"^GZ_SHARD_INSTRUMENTATION_START$", raw, re.M)) == 1,
                        "Missing/duplicate raw guest start")
                require(re.findall(r"^GZ_SHARD_INSTRUMENTATION_EXIT=.*$", raw, re.M) ==
                        ["GZ_SHARD_INSTRUMENTATION_EXIT=0"], "Raw guest exit differs")
                capture = text(archive, "guest-capture-status.txt").splitlines()
                pairs = []
                for line in capture:
                    match = re.fullmatch(r"([^=]+)=(.*)", line)
                    require(match is not None, "Malformed capture receipt")
                    pairs.append(match.groups())
                require(len(pairs) == len(dict(pairs)) == 4 and dict(pairs) == {
                    "stdout_adb": "0", "stdout_tee": "0", "stderr_adb": "0", "terminal_zero": "0"
                }, "Detailed durable capture proof differs")
                script = archive.read("guest-instrumentation.sh")
                require(len(script) == 593 and digest(script) ==
                        "2d3c8711938631ba38ec6fb0a9ec45662d28c0afa9341d9d603acc63ed067cd6",
                        "Guest script differs from frozen runner")
                require(archive.read("guest-terminal.txt") == b"0\n", "Durable terminal differs")
                dispatch = text(archive, "guest-dispatch.exit-code.txt")
                require(re.fullmatch(r"[0-9]+\n", dispatch) is not None, "Invalid dispatch status receipt")
                readiness = text(archive, "launch-readiness.txt").splitlines()
                paths = [line[len("package:"):] for line in readiness if line.startswith("package:")]
                require(len(paths) == 2, "Expected app/test APK installation paths")
                for path, package in zip(paths, (app_id, test_id)):
                    require(path.startswith("/data/app/") and path.endswith("/base.apk") and
                            any(part.startswith(package + "-") for part in path.split("/")),
                            "Package installation path binding differs")
                require([line for line in readiness if re.fullmatch(r"[0-9]+", line)] == [user],
                        "Launch/preinstall user differs")
                expected_runner = "instrumentation:" + runner + " (target=" + app_id + ")"
                require([line for line in readiness if line.startswith("instrumentation:")] ==
                        [expected_runner], "Instrumentation registration differs")
                shell_samples = re.findall(
                    r"^Non-PTY shell and ActivityManager sample ([0-9]+): user ([0-9]+)$",
                    text(archive, "ordinary-shell-readiness.txt"), re.M)
                require(shell_samples == [("1", user), ("2", user), ("3", user)],
                        "Shell/ActivityManager readiness differs")
                require(text(archive, "ordinary-legacy-shell-readiness.txt") ==
                        "GZ_SHARD_PROBE\n" + user + "\nGZ_SHARD_PROBE_EXIT=0\n",
                        "Legacy no-PTY readiness differs")
                home = re.findall(r"^Stock Home input focus verified\. Launcher restarted: (true|false)$",
                                  text(archive, "home-readiness.txt"), re.M)
                require(len(home) == 1, "Missing/duplicate stock Home readiness")
                commands = text(archive, "guest-launch-readiness.txt").splitlines()
                require(len(commands) == 2 and commands[0].endswith("/setsid") and
                        commands[1].endswith("/am"), "Guest launch commands unavailable")
                diagnostics = ["ordinary.launch.stderr.txt", "guest-stdout-retrieval.stderr.txt",
                               "guest-stderr-retrieval.stderr.txt", "guest-terminal-retrieval.stderr.txt",
                               "guest-launcher.txt", "guest-dispatch.txt"]
                item.update(route="verified selector-file and durable guest", rawMarkers="EXACT",
                            capture=dict(pairs), guestScriptSha256=digest(script), terminal=0,
                            dispatchTransportStatus=int(dispatch), launcherRestarted=home[0] == "true",
                            diagnostics={name: {"bytes": len(archive.read(name)),
                                               "sha256": digest(archive.read(name))}
                                         for name in diagnostics},
                            readiness="PACKAGE_USER_RUNNER_SHELL_HOME_COMMANDS_MATCH")
            result[api] = item
    require(package_sets[0] == package_sets[1], "API package/runner identities differ")
    output = {"verdict": "CLEAR", "run": config["run"], "application": config["application"],
              "applicationTree": config["applicationTree"], "check": config["check"],
              "selectorCount": len(config["selectors"]), "selectorBytes": len(selector_bytes),
              "selectorSha256": digest(selector_bytes), "apis": result,
              "installationEvidence": "Exact signed host input APK hashes and successful installation of that pair on fresh guests; installed /data/app files were not pulled or independently hashed.",
              "archiveIntegrity": "Reuses immediately preceding VERIFIER.py checks of the same immutable downloaded files."}
    (folder / "EXTRA_PROOF.json").write_text(json.dumps(output, indent=2) + "\n")
    print(json.dumps(output, indent=2))

if __name__ == "__main__":
    require(len(sys.argv) == 3, "Use EXTRA_PROOF.py directory CONFIG.json")
    run(Path(sys.argv[1]), Path(sys.argv[2]))
