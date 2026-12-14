#!/usr/bin/env python3
"""Observe two stopped GIF preparation processes; bind their completed resume receipt.

Preparation phases deliberately have no completed test result. The ordinary Android
runner owns the final selector's raw/JUnit pass; verify binds its durable receipt.
"""
import argparse
import hashlib
import json
import os
import re
import selectors
import subprocess
import time
from pathlib import Path

SELECTOR = (
    "com.greenezone.gzphotoeditor.GifPendingRootTest"
    "#pendingExportRestoresNewerNativeWorkAcrossRestarts"
)
READY = "files/gz2-pending-phase.json"
RESULT = "files/gz2-pending-result.json"
STATE = "files/gz2-pending-state"
LIMIT = 8 * 1024 * 1024
FROZEN = (
    "nativeOwnerId", "requestId", "requestSha", "stageKey", "stageSha", "stageBytes",
    "rootRelPath", "requestRelPath", "stageRelPath",
)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def save_json(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n")


class Host:
    """Bound remote reads, preserve their real remote exit, and record each command."""

    def __init__(self, args):
        self.package = args.package
        self.folder = Path(args.receipts)
        self.folder.mkdir(parents=True, exist_ok=True)

    def record(self, event):
        with (self.folder / "commands.jsonl").open("a") as stream:
            stream.write(json.dumps(event, sort_keys=True) + "\n")

    def call(self, command, timeout=12):
        started = time.monotonic()
        event = {"command": command, "startUnix": time.time()}
        process = None
        stdout, stderr = bytearray(), bytearray()
        try:
            process = subprocess.Popen(
                command, stdout=subprocess.PIPE, stderr=subprocess.PIPE
            )
            with selectors.DefaultSelector() as streams:
                streams.register(process.stdout, selectors.EVENT_READ, stdout)
                streams.register(process.stderr, selectors.EVENT_READ, stderr)
                while streams.get_map():
                    remaining = timeout - (time.monotonic() - started)
                    if remaining <= 0:
                        raise TimeoutError("Remote command exceeded " + str(timeout) + " seconds")
                    for key, _ in streams.select(min(remaining, 0.25)):
                        block = os.read(key.fileobj.fileno(), 65536)
                        if not block:
                            streams.unregister(key.fileobj)
                            continue
                        key.data.extend(block)
                        bound = LIMIT if key.data is stdout else 65536
                        if len(key.data) > bound:
                            raise RuntimeError("Remote command exceeded bounded output")
                remaining = max(0.01, timeout - (time.monotonic() - started))
                code = process.wait(timeout=remaining)
            event["exit"] = code
            return code, bytes(stdout), bytes(stderr)
        except BaseException as failure:
            event["failure"] = type(failure).__name__ + ": " + str(failure)
            if process is not None and process.poll() is None:
                process.kill()
                process.wait(timeout=5)
            raise
        finally:
            if process is not None:
                event["exit"] = process.poll()
                for pipe in (process.stdout, process.stderr):
                    if pipe is not None:
                        pipe.close()
            event.update({
                "elapsedSeconds": time.monotonic() - started,
                "stdoutBytes": len(stdout), "stdoutSha256": sha(stdout),
                "stderrBytes": len(stderr),
                "stderrTail": stderr.decode("utf-8", "replace")[-1200:],
            })
            self.record(event)

    def cat(self, path, missing=False):
        # shell -T uses shell-v2 remote exit status. exec-out's transport exit is
        # not a file-existence oracle and previously misclassified missing files.
        code, data, error = self.call(
            ["adb", "shell", "-T", "run-as", self.package, "cat", path]
        )
        if code == 0:
            return data
        diagnostic = (data + error).decode("utf-8", "replace")
        if missing and path in diagnostic and "No such file or directory" in diagnostic:
            return None
        raise RuntimeError("Remote read failed for " + path + ": " + diagnostic[-1200:])

    def pids(self):
        code, data, error = self.call(["adb", "shell", "-T", "pidof", self.package])
        require(code in (0, 1), "Cannot obtain application PID: " + error.decode("utf-8", "replace"))
        value = data.decode("ascii").strip()
        require(not value or re.fullmatch(r"[0-9]+(?:\s+[0-9]+)*", value), "Unexpected PID output")
        require((code == 0 and bool(value)) or (code == 1 and not value), "Ambiguous pidof exit/output")
        return value.split()

    def stop(self):
        code, data, error = self.call(
            ["adb", "shell", "-T", "am", "force-stop", self.package]
        )
        require(code == 0, "External force-stop failed: " + error.decode("utf-8", "replace"))
        return data.decode("utf-8", "replace")


def statuses(text):
    pending, seen = {}, []
    for line in text.replace("\r", "").splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            value = line[len("INSTRUMENTATION_STATUS: "):]
            if "=" in value:
                key, value = value.split("=", 1)
                pending[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(": ", 1)[1])
            seen.append({
                "selector": pending.get("class", "") + "#" + pending.get("test", ""),
                "code": code,
            })
            pending = {}
    return seen


def interrupted_statuses(text):
    seen = statuses(text)
    methods = [entry for entry in seen if entry["selector"] != "#"]
    require(methods == [{"selector": SELECTOR, "code": 1}],
            "Preparation must contain one exact method start and no completion: " + repr(seen))
    require(not re.search(r"(?m)^OK \(", text), "Stopped preparation unexpectedly passed")
    return seen


def valid_ready(ready, phase, previous=None):
    require(ready.get("schema") == 1 and ready.get("phase") == phase + "_ready",
            "Receipt does not identify the requested held phase")
    for key in ("rootVersion", "rootDocumentSha", "rootHistorySha", "requestSha", "stageSha"):
        require(isinstance(ready.get(key), str) and
                re.fullmatch(r"[0-9a-f]{64}", ready[key]), "Invalid SHA256: " + key)
    for key in ("pid", "rootRevision", "stageBytes"):
        require(type(ready.get(key)) is int and ready[key] > 0, "Invalid positive integer: " + key)
    for key in ("nativeOwnerId", "requestId", "stageKey"):
        require(isinstance(ready.get(key), str) and
                re.fullmatch(r"[A-Za-z0-9_-]{1,128}", ready[key]), "Unsafe identity: " + key)
    require(ready["rootRelPath"] == STATE + "/gz_gif_last_root", "Unexpected native root path")
    require(ready["requestRelPath"] == STATE + "/pending-exports/GIF.json", "Unexpected journal path")
    require(ready["stageRelPath"] ==
            STATE + "/cache/gz-gif-export/" + ready["stageKey"] + ".gif", "Unexpected stage path")
    require(ready["stageBytes"] <= LIMIT, "Stage exceeds this fixture's read bound")
    if previous is not None:
        require(ready.get("seedPid") == previous["pid"] and ready["pid"] != previous["pid"],
                "Edit preparation did not use a distinct process bound to seed")
        for key in FROZEN:
            require(ready[key] == previous[key], "Frozen export identity changed: " + key)
        require(ready["rootRevision"] > previous["rootRevision"], "Edit root revision did not advance")
        for key in ("rootVersion", "rootDocumentSha", "rootHistorySha"):
            require(ready[key] != previous[key], "Edit preparation lacks fresh native work: " + key)


def capture(host, phase, when, ready):
    data = {}
    for name, key in (("root", "rootRelPath"), ("request", "requestRelPath"), ("stage", "stageRelPath")):
        value = host.cat(ready[key])
        require(bool(value), "Empty held " + name)
        (host.folder / (phase + "-" + when + "-" + name + ".bin")).write_bytes(value)
        data[name] = value
    hashes = {key: sha(value) for key, value in data.items()}
    require(hashes["root"] == ready["rootVersion"], "Actual native root hash disagrees")
    require(hashes["request"] == ready["requestSha"], "Actual request hash disagrees")
    require(hashes["stage"] == ready["stageSha"], "Actual staged bytes disagree")
    require(len(data["stage"]) == ready["stageBytes"], "Actual staged size disagrees")
    require(data["stage"][:6] in (b"GIF87a", b"GIF89a") and data["stage"][-1:] == b";",
            "Held stage is not a complete GIF container")

    root = json.loads(data["root"])
    require(root["revision"] == ready["rootRevision"], "Actual root revision disagrees")
    require(root["identity"][root["owner"]]["id"] == ready["nativeOwnerId"], "Actual native owner disagrees")
    document = root["recipes"][root["active"]]
    require(isinstance(document, str) and sha(document.encode("utf-8")) == ready["rootDocumentSha"],
            "Actual native active document disagrees")
    compact = lambda value: json.dumps(value, ensure_ascii=False, separators=(",", ":"))
    history = compact(root["undo"]) + "\n" + compact(root["redo"])
    require(sha(history.encode("utf-8")) == ready["rootHistorySha"], "Actual root history disagrees")

    request = json.loads(data["request"])
    require(request["version"] == 1 and request["workspace"] == "GIF" and
            request["mime"] == "image/gif", "Unexpected pending request format")
    require(request["id"] == ready["requestId"], "Actual request ID disagrees")
    require(request.get("stageId", request["id"]) == ready["stageKey"], "Actual stage ownership disagrees")
    require(request["nativeOwnerId"] == ready["nativeOwnerId"], "Pending export lost native ownership")
    frozen_document = json.loads(request["recipe"])["document"]
    frozen_sha = sha(frozen_document.encode("utf-8"))
    require(frozen_sha != ready["rootDocumentSha"], "Native root is not newer work than frozen export")
    return {"hashes": hashes, "bytes": {key: len(value) for key, value in data.items()},
            "frozenDocumentSha": frozen_sha}


def run_phase(args, host, phase, previous=None):
    proof = {"schema": 1, "selector": SELECTOR, "package": args.package,
             "phase": phase, "ok": False}
    process = None
    command = ["adb", "shell", "-T", "am", "instrument", "-w", "-r",
               "-e", "class", SELECTOR, "-e", "gz2PendingPhase", phase, args.runner]
    try:
        require(not host.pids(), "Preparation must start with no application process")
        proof["command"] = command
        proof["startUnix"] = time.time()
        with (host.folder / (phase + ".instrumentation.txt")).open("wb") as stdout, \
                (host.folder / (phase + ".stderr.txt")).open("wb") as stderr:
            process = subprocess.Popen(command, stdout=stdout, stderr=stderr)
            host.record({"command": command, "event": "instrumentation-start", "startUnix": proof["startUnix"]})
            deadline = time.monotonic() + 180
            ready = None
            while time.monotonic() < deadline:
                require(process.poll() is None, phase + " instrumentation ended before readiness")
                raw = host.cat(READY, missing=True)
                if raw is not None:
                    require(0 < len(raw) <= 65536, "Invalid readiness receipt size")
                    candidate = json.loads(raw)
                    if candidate.get("phase") == phase + "_ready":
                        ready = candidate
                        (host.folder / (phase + "-ready.json")).write_bytes(raw)
                        break
                    require(previous is not None and candidate == previous,
                            "Unexpected stale or foreign readiness receipt")
                time.sleep(0.4)
            require(ready is not None, "No " + phase + " readiness within 180 seconds")
            valid_ready(ready, phase, previous)
            proof["pid"] = ready["pid"]
            proof["beforePids"] = host.pids()
            require(proof["beforePids"] == [str(ready["pid"])] and process.poll() is None,
                    "The readiness process is not uniquely live")
            proof["before"] = capture(host, phase, "before", ready)
            require(host.pids() == [str(ready["pid"])] and process.poll() is None,
                    "Preparation ended while actual held files were read")
            proof["forceStopOutput"] = host.stop()
            proof["stopUnix"] = time.time()
            deadline = time.monotonic() + 15
            after = host.pids()
            while after and time.monotonic() < deadline:
                time.sleep(0.2)
                after = host.pids()
            proof["afterPids"] = after
            require(not after, phase + " process remained alive after external force-stop")
            proof["adbExit"] = process.wait(timeout=20)
            proof["after"] = capture(host, phase, "after", ready)
            require(proof["after"] == proof["before"], "Held files changed across force-stop")
            after_ready = host.cat(READY)
            (host.folder / (phase + "-after-ready.json")).write_bytes(after_ready)
            require(after_ready == raw, "Held readiness changed across force-stop")
        raw_text = (host.folder / (phase + ".instrumentation.txt")).read_text(errors="replace")
        proof["rawStatuses"] = interrupted_statuses(raw_text)
        proof["expectedInterruption"] = True
        proof["completedTestPass"] = False
        proof["ok"] = True
        return ready
    except BaseException as failure:
        proof["failure"] = type(failure).__name__ + ": " + str(failure)
        raise
    finally:
        if process is not None and process.poll() is None:
            try:
                host.stop()
                process.wait(timeout=15)
            except Exception as cleanup:
                proof["cleanupFailure"] = type(cleanup).__name__ + ": " + str(cleanup)
                process.kill()
                process.wait(timeout=5)
        if process is not None:
            proof["adbExit"] = process.poll()
            host.record({"command": command, "event": "instrumentation-exit",
                         "exit": process.poll(), "endUnix": time.time()})
        save_json(host.folder / (phase + "-proof.json"), proof)


def prepare(args, host):
    proof = {"schema": 1, "selector": SELECTOR, "package": args.package, "ok": False}
    try:
        for path in (READY, RESULT):
            require(host.cat(path, missing=True) is None, "Fresh preparation already has " + path)
        seed = run_phase(args, host, "seed")
        edit = run_phase(args, host, "edit", seed)
        proof.update({"seedPid": seed["pid"], "editPid": edit["pid"],
                      "seedRootVersion": seed["rootVersion"], "editRootVersion": edit["rootVersion"],
                      "requestSha": seed["requestSha"], "stageSha": seed["stageSha"],
                      "expectedInterruptions": 2, "completedTestPasses": 0, "ok": True})
    except BaseException as failure:
        proof["failure"] = type(failure).__name__ + ": " + str(failure)
        raise
    finally:
        save_json(host.folder / "prepare-proof.json", proof)
    print(json.dumps({"prepare": "verified two live interruptions; no completed tests",
                      "seedPid": proof["seedPid"], "editPid": proof["editPid"]}))


def verify(args, host):
    proof = {"schema": 1, "selector": SELECTOR, "phase": "resume", "ok": False}
    try:
        prepared = json.loads((host.folder / "prepare-proof.json").read_text())
        require(prepared.get("ok") is True and prepared.get("package") == args.package and
                prepared.get("selector") == SELECTOR and prepared.get("expectedInterruptions") == 2,
                "Resume lacks its two verified stopped phases")
        ready = {}
        for phase in ("seed", "edit"):
            phase_proof = json.loads((host.folder / (phase + "-proof.json")).read_text())
            require(phase_proof.get("ok") is True and phase_proof.get("expectedInterruption") is True and
                    phase_proof.get("completedTestPass") is False, "Missing stopped phase: " + phase)
            raw_text = (host.folder / (phase + ".instrumentation.txt")).read_text(errors="replace")
            interrupted_statuses(raw_text)
            ready[phase] = json.loads((host.folder / (phase + "-ready.json")).read_text())
        valid_ready(ready["seed"], "seed")
        valid_ready(ready["edit"], "edit", ready["seed"])
        raw = host.cat(RESULT)
        (host.folder / "result.json").write_bytes(raw)
        result = json.loads(raw)
        require(result.get("schema") == 1 and result.get("phase") == "resumed",
                "Completed resume result is absent")
        require(result.get("seedPid") == ready["seed"]["pid"] and
                result.get("editPid") == ready["edit"]["pid"] and
                type(result.get("pid")) is int and result["pid"] > 0 and
                result["pid"] not in (result["seedPid"], result["editPid"]),
                "Completed recovery did not use a third distinct process")
        require(result.get("recoveredRootVersion") == ready["edit"]["rootVersion"],
                "Resume did not restore the acknowledged post-edit native generation")
        for key in ("nativeOwnerId", "requestId", "requestSha", "stageKey", "stageSha"):
            require(result.get(key) == ready["seed"][key], "Resume changed frozen identity: " + key)
        require(result.get("outputSha256") == ready["seed"]["stageSha"],
                "Actual output differs from the retained complete stage")
        for key in ("sourcesVerified", "historyVerified", "namedVerified", "pendingCleared"):
            require(result.get(key) is True, "Completed fixture lacks custody outcome: " + key)
        proof["result"] = result
        proof["ok"] = True
        proof["completedMethodEvidence"] = "Require the ordinary runner's raw and JUnit result separately"
    except BaseException as failure:
        proof["failure"] = type(failure).__name__ + ": " + str(failure)
        raise
    finally:
        save_json(host.folder / "resume-proof.json", proof)
    print(json.dumps({"resume": "bound final receipt to both live interruptions",
                      "pid": result["pid"], "outputSha256": result["outputSha256"]}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("prepare", "verify"))
    parser.add_argument("--package", required=True)
    parser.add_argument("--runner", required=True)
    parser.add_argument("--receipts", required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"com\.greenezone\.gzphotoeditor\.phonetest\.v[0-9]+", args.package):
        parser.error("Unexpected isolated test package")
    if args.runner != args.package + ".test/androidx.test.runner.AndroidJUnitRunner":
        parser.error("Unexpected exact instrumentation runner")
    host = Host(args)
    (prepare if args.mode == "prepare" else verify)(args, host)


if __name__ == "__main__":
    main()
