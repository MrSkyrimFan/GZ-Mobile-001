"""Single Linux build for the reviewed R08 1222 check. No other uses.

From the clean checkout run python3 -I -B .github/scripts/gz-r08-t1i-build.py
once. Reserve 17 minutes outside this caller (plus the SDK step separately).
Require exit zero, the closed success record and matching verify_pair hashes
before copying either APK. Keep the existing JVM, signer and transfer gates.
Never ingest build outputs or a live log from an uncertain group.
"""

import ctypes
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import stat
import sys
import time
import types

_STAGE = Path(".github/scripts/gz-r08-t1i-stage.py")
_STAGE_SHA = "dfae43263c1bfb3e975b71daf317a355da19a106ef788841f84eda33d9d2fcd2"
_APP = Path("app/build/outputs/apk/debug/app-debug.apk")
_TEST = Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
_PRIVATE = Path(".gz-r08-t1i-once")
_RECEIPTS = Path("pilot-input")
_LOG = _PRIVATE / "gradle.txt"
_EXIT = _RECEIPTS / "gradle.exit-code.txt"
_RESULT = _RECEIPTS / "t1i-build.json"
_COMMAND = ("gradle", "--no-daemon", "--stacktrace", "--no-build-cache",
            "-Pkotlin.compiler.execution.strategy=in-process",
            ":app:testDebugUnitTest", ":app:assembleDebug", ":app:assembleDebugAndroidTest")
_WALL = 0x40000000  # Linux __WALL includes clone children.
_CHILDREN = Path("/proc/thread-self/children")


def _check(condition, reason):
    if not condition:
        raise ValueError(reason)


def _before(end):
    if time.monotonic() >= end:
        raise TimeoutError("R08 build deadline")


def _stage():
    raw = _STAGE.read_bytes()
    _check(hashlib.sha256(raw).hexdigest() == _STAGE_SHA, "stage source identity")
    module = types.ModuleType("gz_r08_t1i_stage")
    exec(compile(raw, str(_STAGE), "exec"), vars(module))
    return module


def _isolated():
    # This process is the dedicated, single-thread owner of one build only.
    # A surviving grandchild, including a new-session daemon, is adopted here.
    _check(sys.platform == "linux" and sys.flags.isolated and sys.dont_write_bytecode,
           "requires isolated Linux Python with -I -B")
    _check(sys.version_info >= (3, 11) and hasattr(signal, "pidfd_send_signal")
           and hasattr(os, "pidfd_open") and hasattr(os, "posix_spawnp"), "Linux join API")
    _check([p.name for p in Path("/proc/self/task").iterdir()] == [str(os.getpid())],
           "requires a dedicated build caller")
    _check(signal.getsignal(signal.SIGCHLD) == signal.SIG_DFL, "unexpected child handling")
    signal.signal(signal.SIGCHLD, signal.SIG_DFL)
    try:
        os.waitid(os.P_ALL, 0, os.WEXITED | os.WNOHANG | os.WNOWAIT | _WALL)
    except ChildProcessError:
        pass
    else:
        raise RuntimeError("caller already has children")
    _check(not _CHILDREN.read_bytes().strip(), "caller already has direct children")
    prctl = ctypes.CDLL(None, use_errno=True).prctl
    enabled = ctypes.c_int()
    _check(prctl(36, 1, 0, 0, 0) == 0 and prctl(37, ctypes.byref(enabled), 0, 0, 0) == 0
           and enabled.value == 1, "subreaper unavailable")


def _start(log):
    # No shell. The caller retains no pipe that a detached JVM can keep open.
    actions = [(os.POSIX_SPAWN_OPEN, 0, os.devnull, os.O_RDONLY, 0),
               (os.POSIX_SPAWN_DUP2, log.fileno(), 1), (os.POSIX_SPAWN_DUP2, log.fileno(), 2)]
    return os.posix_spawnp(_COMMAND[0], _COMMAND, os.environ, file_actions=actions,
                           setsid=True, setsigdef=(signal.SIGPIPE,))


def _children():
    return {int(p) for p in _CHILDREN.read_bytes().split()}


def _stop_owned(sig, end):
    # Only adopted or original direct children of this isolated process. Never
    # signal a process group or use a stale PID as a signal destination.
    for pid in _children():
        _before(end)
        try:
            fd = os.pidfd_open(pid)
            try:
                if pid in _children():
                    _before(end)
                    signal.pidfd_send_signal(fd, sig)
            finally:
                os.close(fd)
        except ProcessLookupError:
            continue  # No join credit here. A subsequent wait must prove drain.


class _Group:
    def __init__(self):
        self.pid = None
        self.root_exit = None
        self.joined = False
        self.adopted = 0
        self.failed_children = 0
        self.timed_out = False
        self.launched = False

    def _observe(self, end, stopping=False):
        _before(end)
        try:
            child, status = os.waitpid(-1, _WALL | os.WNOHANG)
        except ChildProcessError:
            _before(end)
            _check(self.pid is not None and self.root_exit is not None, "missing Gradle child status")
            self.joined = True
            return
        if not child:
            return
        code = os.waitstatus_to_exitcode(status)
        if child == self.pid and self.root_exit is None:
            self.root_exit = code
        else:
            self.adopted += 1
            self.failed_children += int(code != 0)
        if code and not stopping:
            raise RuntimeError(f"Gradle or adopted child exited {code}")
        _before(end)

    def _drain(self, end):
        # Give TERM ten seconds. Reap and act on newly adopted descendants too.
        while not self.joined:
            self._observe(end, stopping=True)
            if not self.joined:
                remaining = end - time.monotonic()
                _stop_owned(signal.SIGTERM if remaining > 5 else signal.SIGKILL, end)
                time.sleep(min(.05, max(0, end - time.monotonic())))

    def build(self, log, limit):
        _check(not self.launched, "second Gradle call")
        self.launched = True
        end = min(limit - 45, time.monotonic() + 720)
        _before(end)
        try:
            self.pid = _start(log)
            while not self.joined:
                self._observe(end)
                if not self.joined:
                    time.sleep(min(.05, max(0, end - time.monotonic())))
            _before(end)
        except BaseException as primary:
            self.timed_out = isinstance(primary, TimeoutError)
            if self.pid is not None and not self.joined:
                try:
                    self._drain(min(end + 15, time.monotonic() + 15))
                except BaseException as secondary:
                    primary.add_note(f"Gradle drain also failed ({type(secondary).__name__})")
            raise


def _outputs(stage, limit):
    # A completely absent app/build was required before the only launch.
    # Reject aliased directories, extra APKs, or loose case variants.
    found = {}
    stage._directory(Path("app"))

    def walk(folder):
        _before(limit)
        stage._directory(folder)
        for item in folder.iterdir():
            _before(limit)
            info = item.lstat()
            _check(not stat.S_ISLNK(info.st_mode), "redirected build output")
            if item.name.casefold().rstrip(" .").endswith(".apk"):
                _check(item in (_APP, _TEST) and info.st_size > 0, "unexpected APK output")
                found[item] = stage._stamp(info)
            elif stat.S_ISDIR(info.st_mode):
                walk(item)

    walk(Path("app/build"))
    _check(found.keys() == {_APP, _TEST} and found[_APP][0] != found[_TEST][0],
           "missing or aliased build output")
    return found


def _receipt(path, payload):
    with path.open("xb") as stream:
        _check(stream.write(payload) == len(payload), "short receipt write")
        stream.flush()
        os.fsync(stream.fileno())
    _check(path.read_bytes() == payload, "build receipt readback")


def _status(group):
    if group.timed_out:
        return 124
    if group.failed_children or not group.joined or group.root_exit is None:
        return 125
    return group.root_exit if group.root_exit >= 0 else 128 - group.root_exit


def _closed_log(group, stage):
    if not group.joined:
        return
    # Do not publish a log to pilot-input while a writer may still hold it.
    destination = _RECEIPTS / "gradle.txt"
    with _LOG.open("rb") as src, destination.open("xb") as dest:
        stamp = stage._stamp(_LOG.lstat())
        stage._check_open(_LOG, src, stamp)
        shutil.copyfileobj(src, dest, length=256 * 1024)
        dest.flush()
        os.fsync(dest.fileno())
        _check(dest.tell() == stamp[1], "incomplete Gradle log")
        stage._check_open(_LOG, src, stamp)
    _receipt(_EXIT, f"{_status(group)}\n".encode("ascii"))


def _record(group, pair=None, failure=None):
    data = dict(ok=failure is None, joined=group.joined, root_exit=group.root_exit,
                adopted=group.adopted, failed_children=group.failed_children,
                timed_out=group.timed_out, status=_status(group),
                failure=None if failure is None else type(failure).__name__, pair=pair)
    _receipt(_RESULT, (json.dumps(data, sort_keys=True) + "\n").encode("ascii"))


def main():
    limit = time.monotonic() + 960
    _check(len(sys.argv) == 1 and os.environ.get("ORG_GRADLE_PROJECT_gzPhoneTestInstall") == "true",
           "fixed isolated phone-test invocation required")
    _isolated()
    stage = _stage()
    stage._directory(_RECEIPTS)
    stage._directory(Path("app"))
    for path in (_EXIT, _RESULT, _RECEIPTS / "gradle.txt", _RECEIPTS / "app.apk",
                 _RECEIPTS / "test.apk", Path("app/build")):
        stage._absent(path)
    _PRIVATE.mkdir(mode=0o700)  # Durable one-call marker even after a failed request.
    group = _Group()
    expected = None

    def build():
        nonlocal expected
        stage._absent(Path("app/build"))
        with _LOG.open("xb", buffering=0) as log:
            group.build(log, limit)
            os.fsync(log.fileno())
        expected = _outputs(stage, limit)

    try:
        with stage._cleanup(lambda: _closed_log(group, stage), "Gradle log and exit receipts"):
            pair = stage.prepare_pair(_APP, _TEST, build, joined=lambda: group.joined)
        _check(group.joined and _status(group) == 0 and group.root_exit == 0,
               "missing clean build termination")
        _check(expected == _outputs(stage, limit), "outputs changed during verification")
        _check(pair == stage.verify_pair(_APP, _TEST), "APK bytes changed")
        _check(expected == _outputs(stage, limit), "outputs changed before receipt")
        _before(limit)
    except BaseException as primary:
        try:
            _record(group, failure=primary)
        except BaseException as secondary:
            primary.add_note(f"Build failure receipt also failed ({type(secondary).__name__})")
        raise
    _record(group, pair=pair)
    _before(limit)


if __name__ == "__main__":
    main()
