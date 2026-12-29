"""Single Linux build for the reviewed R08 1791 check. No other uses.

From the clean checkout run python3 -I -B .github/scripts/gz-r08-30d-build.py
once. Reserve 17 minutes outside this caller (plus the SDK step separately).
Require exit zero, the closed success record and matching verify_pair hashes
before copying either APK. Keep the existing JVM, signer and transfer gates.
Never ingest build outputs or a live log from an uncertain group.
"""

from contextlib import contextmanager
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

_STAGE = Path(".github/scripts/gz-r08-30d-stage.py")
_STAGE_SHA = "0f0ae6d6eafaf295a3ad64eaa4cfd57d5696e2d3527d96ddbee18109fca9704e"
_APP = Path("app/build/outputs/apk/debug/app-debug.apk")
_TEST = Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
_PRIVATE = Path(".gz-r08-30d-once")
_RECEIPTS = Path("pilot-input")
_LOG = _PRIVATE / "gradle.txt"
_EXIT = _RECEIPTS / "gradle.exit-code.txt"
_RESULT = _RECEIPTS / "30d-build.json"
_COMMAND = ("gradle", "--no-daemon", "--stacktrace", "--no-build-cache",
            "-Pkotlin.compiler.execution.strategy=in-process",
            ":app:testDebugUnitTest", ":app:assembleDebug", ":app:assembleDebugAndroidTest")
_WALL = 0x40000000  # Linux __WALL includes clone children.
_CHILDREN = Path("/proc/thread-self/children")


def _note(primary, note):
    try:
        BaseException.add_note(primary, note)
    except BaseException:
        pass


def _check(condition, reason):
    if not condition:
        raise ValueError(reason)


def _before(end):
    if time.monotonic() >= end:
        raise TimeoutError("R08 build deadline")


def _stage():
    raw = _STAGE.read_bytes()
    _check(hashlib.sha256(raw).hexdigest() == _STAGE_SHA, "stage source identity")
    module = types.ModuleType("gz_r08_30d_stage")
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


def _start(log, command, source, output):
    # No shell. The caller retains no pipe that a detached JVM can keep open.
    stdin = ((os.POSIX_SPAWN_OPEN, 0, os.devnull, os.O_RDONLY, 0) if source is None
             else (os.POSIX_SPAWN_DUP2, source.fileno(), 0))
    actions = [stdin, (os.POSIX_SPAWN_DUP2, (output or log).fileno(), 1),
               (os.POSIX_SPAWN_DUP2, log.fileno(), 2)]
    return os.posix_spawnp(command[0], command, os.environ, file_actions=actions,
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
        self.state = None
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
            _check(self.pid is not None and self.root_exit is not None, "missing child status")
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
            raise RuntimeError(f"process or adopted child exited {code}")
        _before(end)

    def _drain(self, end):
        # Give TERM ten seconds. Reap and act on newly adopted descendants too.
        while not self.joined:
            self._observe(end, stopping=True)
            if not self.joined:
                remaining = end - time.monotonic()
                _stop_owned(signal.SIGTERM if remaining > 5 else signal.SIGKILL, end)
                time.sleep(min(.05, max(0, end - time.monotonic())))

    def build(self, log, limit, command=_COMMAND, budget=720, source=None, output=None):
        _check(not self.launched, "second phase call")
        self.launched = True
        end = min(limit - 45, time.monotonic() + budget)
        _before(end)
        try:
            self.pid = _start(log, command, source, output)
            while not self.joined:
                self._observe(end)
                if not self.joined:
                    time.sleep(min(.05, max(0, end - time.monotonic())))
            _before(end)
        except BaseException as primary:
            if self.state is not None:
                self.state.failed()
            self.timed_out = isinstance(primary, TimeoutError)
            if self.pid is not None and not self.joined:
                try:
                    self._drain(min(end + 15, time.monotonic() + 15))
                except BaseException as secondary:
                    _note(primary, f"child drain also failed ({type(secondary).__name__})")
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


_PRIVATE_SRC = _PRIVATE / "Admission.kt"
_DRIVER = r"""package com.greenezone.gzphotoeditor

import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer

// Borrow stdin, an already sealed, independently hashed, read-only regular descriptor.
fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("link"))) {
        val none = Declared30dStream.Positional { _, _, _ -> error("Unexpected read") }
        try {
            Declared30dExpectation.admit(none, 0L, "0".repeat(64)) {
                check(!Thread.currentThread().isInterrupted)
            }
            error("Unsupported length accepted")
        } catch (e: Declared30dStream.Refusal) {
            check(e.reason == "BOUNDS")
        }
        println("LINKED")
        check(!System.out.checkError())
        return
    }
    check(args.isEmpty())
    val end = System.nanoTime() + 45_000_000_000L
    val file = FileInputStream(FileDescriptor.`in`)
    val channel = file.channel
    val size = 9254110L
    fun guard() {
        check(!Thread.currentThread().isInterrupted && System.nanoTime() - end < 0)
        check(channel.size() == size && channel.position() == 0L)
    }
    var offset = 0L
    var eof = false
    val input = Declared30dStream.Positional { position, target, count ->
        guard()
        check(!eof && position == offset && count in 1..target.size)
        check(if (position == size) count == 1 else count <= size - position)
        val n = channel.read(ByteBuffer.wrap(target, 0, count), position)
        guard()
        if (position == size) {
            check(n == -1)
            eof = true
            0
        } else {
            check(n in 1..count)
            offset += n
            n
        }
    }
    try {
        guard()
        Declared30dExpectation.admit(input, size,
            "fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f", ::guard)
        check(eof && offset == size)
        guard()
    } catch (e: Declared30dStream.Refusal) {
        if (e.reason in setOf("IDENTITY", "BOUNDS", "LAYOUT", "CODING", "GAINS", "CONTRAST")) {
            println("REFUSED " + e.reason)
        }
        throw e
    }
    println("ADMITTED")
    check(!System.out.checkError())
}
"""
_GRAMMAR = _PRIVATE / "admission.txt"
_TEST_DIR = Path("app/src/androidTest/java/com/greenezone/gzphotoeditor")


def _commands():
    # No compiler download, fallback or alternate classpath. Confirm the
    # configured distribution can really compile this exact API before GET.
    launcher = shutil.which("gradle")
    _check(launcher, "missing Gradle")
    home = Path(launcher).resolve(strict=True).parent.parent
    _check(home.name == "gradle-9.6.0", "Gradle distribution layout unsupported")
    lib = home / "lib"
    compiler = list(lib.glob("kotlin-compiler-embeddable-*.jar"))
    runtime = [p for p in lib.glob("kotlin-stdlib-*.jar") if p.name[14:15].isdigit()]
    _check(len(compiler) == len(runtime) == 1 and all(
        p.is_file() and not p.is_symlink() for p in compiler + runtime), "offline Kotlin unavailable")
    java = Path(os.environ["JAVA_HOME"]) / "bin/java"
    _check(java.is_file(), "missing setup Java")
    jar = _PRIVATE / "admission.jar"
    _receipt(_PRIVATE_SRC, _DRIVER.encode("ascii"))
    source = [str(_TEST_DIR / (name + ".kt")) for name in ("Declared30dStream", "Declared30dExpectation")]
    compile_args = (str(java), "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-reflect", "-no-stdlib", "-classpath", str(runtime[0]),
                    *source, str(_PRIVATE_SRC), "-d", str(jar))
    run_args = (str(java), "-cp", os.pathsep.join((str(jar), str(runtime[0]))),
                "com.greenezone.gzphotoeditor.AdmissionKt")
    return compile_args, run_args


def _phase(group):
    return dict(joined=group.joined, root_exit=group.root_exit, status=_status(group),
                adopted=group.adopted, failed_children=group.failed_children, timed_out=group.timed_out)


def _result(qualifier):
    if not qualifier.joined or not _GRAMMAR.is_file() or _GRAMMAR.stat().st_size > 128:
        return None
    raw = _GRAMMAR.read_bytes()
    for reason in ("IDENTITY", "BOUNDS", "LAYOUT", "CODING", "GAINS", "CONTRAST"):
        if raw == ("REFUSED " + reason + "\n").encode("ascii"):
            return reason
    return "ADMITTED" if raw == b"ADMITTED\n" and _status(qualifier) == 0 else None


@contextmanager
def _fresh(path, stage, state):
    stream = path.open("xb", buffering=0)
    with stage._cleanup(stream.close, "phase log close", state):
        yield stream


def _record(group, compiler, link, qualifier, state, pair=None, failure=None):
    data = dict(ok=failure is None, joined=group.joined, root_exit=group.root_exit,
                adopted=group.adopted, failed_children=group.failed_children,
                timed_out=group.timed_out, status=_status(group),
                compiler=_phase(compiler), link=_phase(link), grammar=_phase(qualifier), verdict=_result(qualifier),
                retired=state.asset == "RETIRED", state=state.snapshot(),
                failure=None if failure is None else type(failure).__name__, pair=pair)
    _receipt(_RESULT, (json.dumps(data, sort_keys=True) + "\n").encode("ascii"))


def main():
    start = time.monotonic()
    limit = start + 960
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
    compiler = _Group()
    link = _Group()
    qualifier = _Group()
    state = stage.Attempt(start)
    for phase in (compiler, link, qualifier, group):
        phase.state = state
    command = None
    expected = None

    def build(borrowed, sealed):
        nonlocal expected
        # The borrowed descriptor is O_RDONLY. The stage owner retains
        # the exclusive original through admission, build and pair checks.
        stage._check_open(stage._ASSET, borrowed, sealed)
        _check(stage._hash(borrowed) == (stage._SIZE, stage._SHA256), "grammar source")
        borrowed.seek(0)
        _check(stage._stamp(jar.lstat()) == sealed_jar, "grammar jar changed")
        state.mark("GRAMMAR")
        with (_fresh(_GRAMMAR, stage, state) as output,
              _fresh(_PRIVATE / "grammar.stderr", stage, state) as log):
            qualifier.build(log, limit, command, 60, borrowed, output)
            os.fsync(output.fileno())
        state.mark("GRAMMAR_VALIDATE")
        stage._check_open(stage._ASSET, borrowed, sealed)
        _check(_result(qualifier) == "ADMITTED" and borrowed.tell() == 0 and
               stage._stamp(jar.lstat()) == sealed_jar, "grammar admission")
        _before(limit)
        stage._absent(Path("app/build"))
        state.mark("BUILD")
        with _fresh(_LOG, stage, state) as log:
            group.build(log, limit)
            os.fsync(log.fileno())
        state.mark("OUTPUT")
        expected = _outputs(stage, limit)

    def joined():
        # No release across an ambiguous spawn or an unjoined child.
        return (compiler.joined and link.joined and (not qualifier.launched or qualifier.joined)
                and (not group.launched or group.joined))

    def log_receipts():
        state.mark("GRADLE_RECEIPTS")
        _closed_log(group, stage)

    try:
        state.mark("COMPILER")
        compile_args, command = _commands()
        with _fresh(_PRIVATE / "compile.txt", stage, state) as log:
            compiler.build(log, limit, compile_args, 60)
        state.mark("COMPILER_VALIDATE")
        _check(compiler.joined and _status(compiler) == 0 and
               (_PRIVATE / "admission.jar").is_file(), "offline grammar compiler")
        link_out = _PRIVATE / "link.txt"
        jar = _PRIVATE / "admission.jar"
        sealed_jar = stage._stamp(jar.lstat())
        state.mark("LINK")
        with (_fresh(link_out, stage, state) as out,
              _fresh(_PRIVATE / "link.stderr", stage, state) as log):
            link.build(log, limit, command + ("link",), 15, output=out)
            os.fsync(out.fileno())
        state.mark("LINK_VALIDATE")
        _check(link.joined and _status(link) == 0 and link_out.stat().st_size == 7
               and link_out.read_bytes() == b"LINKED\n" and stage._stamp(jar.lstat()) == sealed_jar,
               "offline grammar API check")
        _before(limit - 840)
        with stage._cleanup(log_receipts, "Gradle log and exit receipts", state):
            pair = stage.prepare_pair(_APP, _TEST, build, joined=joined, state=state)
        state.mark("FINAL")
        stage._absent(stage._ASSET)
        _check(joined() and _result(qualifier) == "ADMITTED", "qualification not closed")
        _check(group.joined and _status(group) == 0 and group.root_exit == 0,
               "missing clean build termination")
        _check(expected == _outputs(stage, limit), "outputs changed during verification")
        _check(pair == stage.verify_pair(_APP, _TEST), "APK bytes changed")
        _check(expected == _outputs(stage, limit), "outputs changed before receipt")
        _before(limit)
    except BaseException as primary:
        state.failed()
        try:
            _record(group, compiler, link, qualifier, state, failure=primary)
        except BaseException as secondary:
            _note(primary, f"Build failure receipt also failed ({type(secondary).__name__})")
        raise
    state.mark("COMPLETE")
    _record(group, compiler, link, qualifier, state, pair=pair)
    _before(limit)


if __name__ == "__main__":
    main()
