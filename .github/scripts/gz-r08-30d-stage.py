"""Single-record, check-only preparation for the isolated EOS 30D test.

A separately authorized caller imports this module at its verified identity in a
fresh, single-writer checkout. Call prepare_pair(app_path, test_path, build, joined=joined, state=state)
once. build(borrowed, sealed) must synchronously build both packages and join on failure too.
Only an affirmative join witness permits release after entering the build callback. An
unknown join leaves the input intact. No use of outputs until the caller also
closes all receipts and exits successfully.
Bind both returned digests to the reviewed transfer. verify_pair rechecks the
transferred files without any network activity. Signing and app identity remain
the caller's gates. This file has no command-line acquisition entry point.
"""

import hashlib
import http.client
import os
from pathlib import Path
import stat
import sys
import time
import zipfile
from contextlib import contextmanager


# #521 prepare-camera-raw-fixtures.sh f96606bb lines 4 and 39-40, CC0.
_HOST = "raw.pixls.us"
_PATH = "/getfile.php/1791/nice/Canon%20-%20EOS%2030D%20-%20RAW%20%283%3A2%29.CR2"
_NAME = "canon_30d_raw_pixls_1791.cr2"
_SIZE = 9254110
_SHA256 = "fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f"
_ENTRY = "assets/raw_samples/" + _NAME
_ASSET = Path("app/src/androidTest") / _ENTRY
_BLOCK = 256 * 1024
_attempted = False


def _require(condition, reason):
    if not condition:
        raise ValueError(reason)


class Attempt:
    """In-memory observations only. An interrupted or absent record proves nothing."""
    def __init__(self, start=None):
        self.start = time.monotonic() if start is None else start
        self.phase = "INIT"
        self.acquisition = "NONE"
        self.asset = "NONE"
        self.failure_phase = self.failure_elapsed_ms = self.failure_utc_ns = None

    def mark(self, phase, *, acquisition=None, asset=None):
        self.phase = phase
        if acquisition is not None:
            self.acquisition = acquisition
        if asset is not None:
            self.asset = asset

    def failed(self):
        if self.failure_phase is not None:
            return
        # Freeze before invoking any compensating action. Missing clock fields
        # make the receipt indeterminate, never a reason to replace the primary.
        self.failure_phase = self.phase
        try:
            self.failure_elapsed_ms = int((time.monotonic() - self.start) * 1000)
            self.failure_utc_ns = time.time_ns()
        except BaseException:
            pass

    def snapshot(self):
        return {k: getattr(self, k) for k in (
            "phase", "acquisition", "asset", "failure_phase", "failure_elapsed_ms", "failure_utc_ns")}


@contextmanager
def _cleanup(action, label, state):
    """A cleanup fault must block success and must not replace the first fault."""
    try:
        yield
    except BaseException as primary:
        state.failed()
        try:
            action()
        except BaseException as later:
            note = f"{label} also failed ({type(later).__name__})"
            try:
                BaseException.add_note(primary, note)
            except BaseException:
                pass
        raise
    else:
        try:
            action()
        except BaseException:
            state.failed()
            raise


def _retrieve(state):
    # One direct TLS request. HTTPSConnection follows no redirects, performs no
    # content decoding and has no URL/record selection supplied by the caller.
    state.mark("INTENT", acquisition="INTENT")
    deadline = time.monotonic() + 120
    connection = http.client.HTTPSConnection(_HOST, timeout=25)
    with _cleanup(connection.close, "connection close", state):
        # A throw inside request may follow transmission. Never assume no effect.
        state.mark("REQUEST", acquisition="REQUEST")
        connection.request("GET", _PATH, headers={"Accept-Encoding": "identity"})
        state.mark("SENT", acquisition="SENT")
        reply = connection.getresponse()
        state.mark("RESPONSE", acquisition="RESPONSE")
        with _cleanup(reply.close, "response close", state):
            _require(reply.status == 200, "expected a complete HTTP 200 response")
            headers = reply.headers
            _require(not any(name in headers for name in ("Location", "Content-Range", "Content-Encoding")),
                     "unexpected alternate location, range or encoding")
            lengths = headers.get_all("Content-Length", [])
            transfers = [v.lower() for v in headers.get_all("Transfer-Encoding", [])]
            _require(lengths in ([], [str(_SIZE)]) and transfers in ([], ["chunked"])
                     and not (lengths and transfers), "ambiguous or incorrect response length")
            state.mark("READ")
            payload = bytearray()
            while True:
                _require(time.monotonic() < deadline, "response deadline")
                block = reply.read1(min(_BLOCK, _SIZE + 1 - len(payload)))
                if block and not payload:
                    state.mark("READ", acquisition="PARTIAL")
                _require(time.monotonic() < deadline, "response deadline")
                if not block:
                    break
                payload.extend(block)
                _require(len(payload) <= _SIZE, "excess response bytes")
            state.mark("TRANSFER_CHECK")
            _require(len(payload) == _SIZE, "incomplete response")
            state.mark("RESPONSE_CLOSE", acquisition="RECEIVED")
        state.mark("CONNECTION_CLOSE")
    state.mark("DIGEST")
    _require(hashlib.sha256(payload).hexdigest() == _SHA256, "wrong record digest")
    state.mark("TRANSFER_VERIFIED", acquisition="VERIFIED")
    return payload


def _key(info):
    _require(info.st_ino != 0 and not (
        getattr(info, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x400)
    ), "unresolved file identity or redirected path")
    return info.st_dev, info.st_ino


def _stamp(info):
    _require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "expected one private regular file")
    # Windows path and descriptor ctime can denote different events.
    marker = getattr(info, "st_birthtime_ns", None) if os.name == "nt" else info.st_ctime_ns
    return _key(info), info.st_size, info.st_mtime_ns, marker


def _directory(path):
    info = path.lstat()
    _require(stat.S_ISDIR(info.st_mode), "expected a real directory")
    return _key(info)


def _absent(path):
    try:
        path.lstat()
    except FileNotFoundError:
        return
    raise ValueError("existing input or output cannot be reused")


def _inventory():
    # Inspect names and metadata only. Stock non-CR2 assets are never opened.
    entries = {}
    root = Path("app/src")
    entries[Path("app")] = _directory(Path("app"))
    entries[root] = _directory(root)

    def visit(folder):
        entries[folder] = _directory(folder)
        for path in folder.iterdir():
            if path == _ASSET:
                continue
            _require(not path.name.casefold().rstrip(" .").endswith(".cr2"), "extra CR2 asset")
            info = path.lstat()
            if stat.S_ISDIR(info.st_mode):
                visit(path)
            else:
                entries[path] = _stamp(info)
                _require(info.st_size != _SIZE, "possible second record under another name")

    for variant in root.iterdir():
        entries[variant] = _directory(variant)
        for path in variant.iterdir():
            if path.name.casefold() == "assets":
                visit(path)
    _require(_ASSET.parent in entries, "registered androidTest asset folder missing")
    return entries


def _check_open(path, stream, stamp):
    _require(_stamp(path.lstat()) == stamp == _stamp(os.fstat(stream.fileno())),
             "file replaced or changed while checked")


def _hash(stream):
    digest = hashlib.sha256()
    total = 0
    while True:
        block = stream.read(_BLOCK)
        if not block:
            return total, digest.hexdigest()
        total += len(block)
        digest.update(block)


def _check_entries(stream, test):
    # Match by both logical name and content. Also reject copies renamed to
    # unrelated extensions. Do not extract entries or log package contents.
    names = set()
    hits = 0
    with zipfile.ZipFile(stream, "r") as archive:
        for entry in archive.infolist():
            name = entry.filename
            parts = name.removesuffix("/").split("/")
            _require(name == entry.orig_filename and "\\" not in name and
                     all(p and p not in (".", "..") and p == p.rstrip(" .") for p in parts),
                     "ambiguous package entry")
            key = name.removesuffix("/").casefold()
            _require(key not in names, "duplicate package entry")
            names.add(key)
            _require(not stat.S_ISLNK(entry.external_attr >> 16), "package link")
            if key.endswith(".cr2"):
                _require(test and name == _ENTRY and entry.file_size == _SIZE,
                         "unregistered or misplaced CR2 in package")
            if entry.file_size == _SIZE:
                with archive.open(entry) as data:
                    count, digest = _hash(data)
                _require(count == _SIZE, "short package entry")
                if digest == _SHA256:
                    _require(test and name == _ENTRY, "registered bytes in wrong package or path")
                    hits += 1
                elif name == _ENTRY:
                    raise ValueError("test asset digest mismatch")
        _require("AndroidManifest.xml" in archive.namelist() and
                 archive.getinfo("AndroidManifest.xml").file_size > 0, "missing package manifest")
    _require(hits == int(test), "missing or unexpected packaged asset")


def verify_pair(app_path, test_path):
    """Verify actual package bytes and return exact identities for transfer."""
    paths = (Path(app_path), Path(test_path))
    stamps = tuple(_stamp(path.lstat()) for path in paths)
    _require(stamps[0][0] != stamps[1][0], "package identity conflict")
    hashes = []
    for test, (path, stamp) in enumerate(zip(paths, stamps)):
        with path.open("rb") as stream:
            _check_open(path, stream, stamp)
            _check_entries(stream, bool(test))
            stream.seek(0)
            count, digest = _hash(stream)
            _require(count == stamp[1], "package length changed")
            hashes.append(digest)
            _check_open(path, stream, stamp)
    _require(stamps == tuple(_stamp(path.lstat()) for path in paths), "package pair changed")
    return {"app_sha256": hashes[0], "test_sha256": hashes[1],
            "asset_sha256": _SHA256, "asset_bytes": _SIZE}


def _parents():
    return tuple(_directory(p) for p in _ASSET.parents)


def prepare_pair(app_path, test_path, build, *, joined, state):
    """Use the fixed registration exactly once in this isolated caller process."""
    global _attempted
    _require(not _attempted, "preparation already attempted")
    _attempted = True
    state.mark("INVENTORY")
    _require(callable(build) and callable(joined), "build and join callbacks required")
    outputs = tuple(Path(p) for p in (app_path, test_path))
    _require(outputs[0] != outputs[1], "package paths must be distinct")
    for output in outputs:
        _require(output.suffix == ".apk" and ".." not in output.parts, "expected an APK destination")
        _absent(output)
    parents = _parents()
    stock = _inventory()
    _absent(_ASSET)
    payload = _retrieve(state)
    _require(_parents() == parents and _inventory() == stock, "asset tree changed during retrieval")
    for output in outputs:
        _absent(output)

    # Exclusive creation, never replace or borrow an existing file. Hold the
    # descriptor through the build and all package checks, even on failure.
    state.mark("CREATE", asset="CREATING")
    stream = _ASSET.open("x+b", buffering=0)
    sealed = None
    entered = False
    cleared = False

    def confirm_drain():
        nonlocal cleared
        state.mark("JOIN")
        _require(joined() is True, "build drain not proven")
        cleared = True

    def inspect(complete):
        _require(_parents() == parents, "asset parent changed")
        stamp = _stamp(os.fstat(stream.fileno()))
        _check_open(_ASSET, stream, stamp)
        if sealed is not None:
            _require(stamp == sealed, "staged input changed")
        stream.seek(0)
        length = stamp[1]
        _require(length <= _SIZE, "unexpected staged data")
        if complete:
            _require(_hash(stream) == (_SIZE, _SHA256), "staged content mismatch")
        else:
            # Only a failed write to our own fresh descriptor may leave a prefix.
            _require(stream.read(_SIZE + 1) == payload[:length], "unknown partial input")
        _check_open(_ASSET, stream, stamp)
        return stamp

    def retire():
        state.mark("RETIRE_CHECK")
        with _cleanup(stream.close, "asset close", state):
            if entered:
                _require(cleared, "build drain uncertain, retaining asset")
            stamp = inspect(sealed is not None)
        _require(_parents() == parents and _stamp(_ASSET.lstat()) == stamp,
                 "asset changed before retirement")
        state.mark("REMOVING", asset="REMOVING")
        _ASSET.unlink()
        state.mark("REMOVED", asset="REMOVED")
        _absent(_ASSET)
        _require(_inventory() == stock, "unexpected assets remain")
        state.mark("RETIRED", asset="RETIRED")

    with _cleanup(retire, "exclusive asset retirement", state):
        state.mark("WRITE", asset="OWNED")
        _require(stream.write(payload) == _SIZE, "short staging write")
        os.fsync(stream.fileno())
        state.mark("SEAL")
        sealed = inspect(True)
        state.mark("BORROW", asset="SEALED")
        _require(_inventory() == stock, "unexpected selection before build")
        for output in outputs:
            _absent(output)
        entered = True
        with _cleanup(confirm_drain, "build drain assertion", state):
            borrowed = _ASSET.open("rb", buffering=0)
            with _cleanup(borrowed.close, "borrowed asset close", state):
                _check_open(_ASSET, borrowed, sealed)
                result = build(borrowed, sealed)
                _check_open(_ASSET, borrowed, sealed)
        state.mark("CHECK_PAIR")
        _require(result is None, "unexpected build return value")
        inspect(True)
        _require(_inventory() == stock, "unexpected selection after build")
        receipt = verify_pair(*outputs)
    return receipt


if __name__ == "__main__":
    raise SystemExit("Import only from an independently approved single-record caller.")
