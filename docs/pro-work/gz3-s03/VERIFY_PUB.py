#!/usr/bin/env python3
"""Read-only receipt verifier for the reviewed S03 publication protocol in the joint input.

No CI access, extraction, test execution, or APK signature cryptography occurs.
Exit 0 validates the supplied archives against this frozen source protocol.
The application/parent binding is a reviewed-source constant, not a ZIP claim.
"""

import argparse
import base64
from contextlib import ExitStack
import copy
from datetime import datetime, timezone
import hashlib
import json
from pathlib import PurePosixPath
import re
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile


APP = "3741418d89007a495da358edc1442990a2ffd357"
CHECK = "d3d55ff119d694449880c4d75dd8f4fccaf40896"
TREE = "324f798f00d4c40f21de7bf4785c7614383401dc"
CHECK_TREE = "c4743bc129d7861ed73bc4b6135fea6920858e16"
WORKFLOW = "544c10426cc001ea8279d9ec2f942f75928a9967"
DRIVER = "576698cd6ffae3908154d05db8f7bf950725a8eb"
FIXTURE = "0166b6cd0135b28a27c1356683b4d2d029a40d27"
SELECTOR = "com.greenezone.gzphotoeditor.ProContextRecoveryTest#verifyProContext"
GROUP = "68000000-0000-4000-8000-000000000005"
ROOT = "pro-publication/"
SEED = ROOT + "publish-seed/"
FRESH = ROOT + "publish-reopen/"
IDENTITY = ("seedPid", "rootId", "ownerId", "nativeOwnerId", "workId",
            "sourceRevision", "contentRevisionA", "contentRevisionB",
            "catalogRevisionA", "catalogRevisionB")
FLAGS = ("heldPublicationVerified", "rawBeforeRecoveryVerified", "rollbackExactA",
         "firstEditWithoutReselection", "undoRestored", "pngVerified",
         "namedVerified", "originalsVerified")
EVENTS = ("seed-dispatch", "held-observed", "live-resumed", "force-stop-start",
          "force-stop-return", "pid-absent", "reopen-dispatch", "reopen-completed")
STATUS = "held-publication=0\nexternal-live-stop=0\nexpected-abort=0\nreopen=0\n"
SHA = re.compile(r"[0-9a-f]{64}")
INTERRUPTION = re.compile(
    r"(?:INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|"
    r"shortMsg=.*(?:crash|kill|abort)|Process crashed)", re.IGNORECASE)


class Failure(Exception):
    pass


def need(condition, message):
    if not condition:
        raise Failure(message)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def stream_digest(stream):
    result = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        result.update(block)
    return result.hexdigest()


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False)


def same(left, right):
    return canonical(left) == canonical(right)


def parse(raw, label):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            need(key not in result, label + ": duplicate JSON key " + key)
            result[key] = value
        return result

    def invalid(_value):
        raise Failure(label + ": nonfinite JSON number")

    try:
        value = json.loads(raw, object_pairs_hook=unique, parse_constant=invalid)
    except (UnicodeDecodeError, ValueError, TypeError):
        raise Failure(label + ": invalid UTF-8 JSON") from None
    need(type(value) is dict, label + ": expected a JSON object")
    return value


def integer(value, key, label, minimum=0):
    result = value.get(key)
    need(type(result) is int and result >= minimum, label + ": invalid " + key)
    return result


def unbase64(value, label):
    need(type(value) is str, label + ": expected base64 text")
    try:
        raw = base64.b64decode(value, validate=True)
    except (ValueError, TypeError):
        raise Failure(label + ": invalid base64") from None
    need(base64.b64encode(raw).decode("ascii") == value, label + ": noncanonical base64")
    return raw


class Archive:
    def __init__(self, label, path, pin):
        self.label, self.stream, self.zip = label, None, None
        try:
            self.stream = open(path, "rb")
            self.sha256 = stream_digest(self.stream)
            need(pin is None or self.sha256 == pin, label + ": ZIP SHA256 pin differs")
            self.stream.seek(0)
            self.zip = zipfile.ZipFile(self.stream)
            names = self.zip.namelist()
            need(len(names) == len(set(names)), label + ": duplicate ZIP member")
            need(all(not name.startswith("/") and "\\" not in name and
                     ".." not in PurePosixPath(name).parts for name in names),
                 label + ": ambiguous ZIP path")
            self.names = set(names)
            anchors = [name for name in names if name == "apks.sha256" or
                       name.endswith("/apks.sha256")]
            need(len(anchors) == 1, label + ": expected one root with apks.sha256")
            self.prefix = anchors[0][:-len("apks.sha256")]
        except Exception:
            self.close()
            raise

    def close(self):
        if self.zip is not None:
            self.zip.close()
        if self.stream is not None:
            self.stream.close()

    def read(self, relative):
        name = self.prefix + relative
        need(name in self.names, self.label + ": missing " + relative)
        need(self.zip.getinfo(name).file_size <= 8 * 1024 * 1024,
             self.label + ": metadata exceeds 8 MiB: " + relative)
        return self.zip.read(name)

    def text(self, relative):
        try:
            return self.read(relative).decode("utf-8")
        except UnicodeDecodeError:
            raise Failure(self.label + ": non-UTF-8 " + relative) from None

    def line(self, relative):
        lines = self.text(relative).splitlines()
        need(len(lines) == 1, self.label + ": expected one line in " + relative)
        return lines[0]

    def doc(self, relative):
        return parse(self.read(relative), self.label + "/" + relative)

    def apk_digest(self, name):
        member = self.prefix + name
        need(member in self.names, self.label + ": missing APK " + name)
        with self.zip.open(member) as stream:
            return stream_digest(stream)

    def relative_names(self):
        return {name[len(self.prefix):] for name in self.names
                if name.startswith(self.prefix)}


def zero(archive, path):
    need(archive.text(path) == "0\n", archive.label + ": required zero failed: " + path)


def hashes(archive, expected_names):
    rows = []
    for line in archive.text("apks.sha256").splitlines():
        match = re.fullmatch(r"([0-9a-f]{64}) [ *](.+)", line)
        need(match is not None, archive.label + ": malformed APK digest row")
        rows.append((match[1], match[2]))
    need([name for _, name in rows] == list(expected_names),
         archive.label + ": APK names/order differ")
    return [sha for sha, _ in rows]


def signature_receipt(archive, path):
    text = archive.text(path)
    need(re.findall(r"^Verified using v2 scheme \(APK Signature Scheme v2\): (true|false)$",
                    text, re.MULTILINE) == ["true"],
         archive.label + ": signature receipt lacks v2=true: " + path)
    rows = re.findall(r"^Signer #(\d+) certificate SHA-256 digest: ([0-9a-fA-F:]+)$",
                      text, re.MULTILINE)
    need(rows and len({number for number, _ in rows}) == len(rows),
         archive.label + ": missing/duplicate signer receipt")
    values = [value.replace(":", "").lower() for _, value in rows]
    need(all(SHA.fullmatch(value) for value in values),
         archive.label + ": malformed certificate digest receipt")
    return sorted(values)


def raw_method(text, phase, mode, terminal=None):
    """Validate only the actual raw protocol; stopped seeds never become JUnit."""
    label = phase + "/" + mode
    lines = text.replace("\r", "").splitlines()
    starts = [(i, line) for i, line in enumerate(lines)
              if line.startswith("GZ_PRO_CONTEXT_START=")]
    exits = [(i, line) for i, line in enumerate(lines)
             if line.startswith("GZ_PRO_CONTEXT_EXIT=")]
    need(len(starts) == 1 and starts[0][1] == "GZ_PRO_CONTEXT_START=" + phase,
         label + ": missing/duplicate/wrong invocation start")
    pending, events, positions, codes, summaries = {}, [], [], [], []
    for index, line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, separator, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            if separator and key in ("class", "test", "numtests"):
                need(key not in pending, label + ": duplicate raw method field")
                pending[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            try:
                code = int(line.rsplit(" ", 1)[1])
            except ValueError:
                raise Failure(label + ": invalid method status") from None
            identity = pending.get("class", "") + "#" + pending.get("test", "")
            need(identity == SELECTOR and pending.get("numtests", "1") == "1",
                 label + ": wrong raw method identity/count")
            need(code in (1, 0, 2), label + ": failed/skipped/unknown method status")
            if code != 2:
                events.append((code, identity))
                positions.append(index)
            else:
                need(events == [(1, SELECTOR)], label + ": progress outside one active method")
            pending = {}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            code = line.split(": ", 1)[1]
            need(re.fullmatch(r"-?\d+", code), label + ": invalid run terminal")
            codes.append((index, code))
        elif re.fullmatch(r"OK \(\d+ tests?\)", line):
            summaries.append((index, line))
    need(not pending, label + ": incomplete raw method status")
    need(events == ([(1, SELECTOR), (0, SELECTOR)] if mode == "fresh" else [(1, SELECTOR)]),
         label + ": raw starts/completions differ")
    need(starts[0][0] < positions[0], label + ": method precedes invocation")
    reason_rows = [(index, line) for index, line in enumerate(lines) if INTERRUPTION.search(line)]
    reasons = [line for _, line in reason_rows]
    if mode == "fresh":
        need(not reasons and len(codes) == len(summaries) == len(exits) == 1,
             label + ": missing/duplicate terminal or interruption in passing phase")
        need(codes[0][1] == "-1" and summaries[0][1] == "OK (1 test)" and
             exits[0][1] == "GZ_PRO_CONTEXT_EXIT=" + phase + ":0",
             label + ": normal completion/guest zero differs")
        need(positions[-1] < summaries[0][0] < codes[0][0] < exits[0][0],
             label + ": normal terminal order differs")
    else:
        need(not any(line.startswith("OK (") for line in lines) and
             all(code != "-1" for _, code in codes),
             label + ": intentionally stopped seed has ordinary success")
        if mode == "before-stop":
            need(not exits and not codes and not reasons, label + ": seed already terminated")
        else:
            need(reasons and len(exits) == 1 and
                 exits[0][1] == "GZ_PRO_CONTEXT_EXIT=" + phase + ":" + str(terminal),
                 label + ": no actual interruption or wrong shell terminal")
            need(exits[0][0] > positions[0] and
                 all(positions[0] < index < exits[0][0] for index, _ in reason_rows) and
                 all(index < exits[0][0] for index, _ in codes),
                 label + ": interrupted terminal order differs")
    return reasons


def junit(archive):
    path = FRESH + "junit/TEST-pro-context.xml"
    raw = archive.read(path)
    need(b"<!DOCTYPE" not in raw and b"<!ENTITY" not in raw,
         archive.label + ": unexpected XML declaration")
    root = ET.fromstring(raw)
    need(root.tag in ("testsuite", "testsuites"), archive.label + ": invalid JUnit root")
    cases = list(root.iter("testcase"))
    need(len(cases) == 1 and
         cases[0].get("classname", "") + "#" + cases[0].get("name", "") == SELECTOR,
         archive.label + ": JUnit must contain exactly the selected fresh method")
    for element in root.iter():
        need(element.tag not in ("error", "failure", "skipped"),
             archive.label + ": JUnit has error/failure/skip")
        if element.tag in ("testsuite", "testsuites"):
            if element.get("tests") is not None:
                need(element.get("tests").isdecimal() and
                     int(element.get("tests")) == len(list(element.iter("testcase"))),
                     archive.label + ": JUnit total differs")
            need(all(element.get(key, "0") == "0"
                     for key in ("errors", "failures", "skipped", "disabled")),
                 archive.label + ": JUnit nonzero outcome")
    reports = {name for name in archive.relative_names()
               if PurePosixPath(name).name.startswith("TEST-") and name.endswith(".xml")}
    need(reports == {path}, archive.label + ": unexpected/missing JUnit report, including seed/ordinary")


def held_proof(archive, app_id):
    label = archive.label + "/held"
    log = archive.text(SEED + "held-log.txt")
    need("publish-observer-failed:" not in log, label + ": observer failed")
    rows = [line for line in log.splitlines()
            if line.startswith(("publish-held-chunk=", "publish-held proof="))]
    markers = [line for line in rows if line.startswith("publish-held proof=")]
    need(len(markers) == 1 and rows[-1] == markers[0], label + ": no unique final held marker")
    marker = parse(markers[0][len("publish-held proof="):], label + "/marker")
    count = integer(marker, "chunks", label, 1)
    need(count <= 256, label + ": chunk count exceeds bound")
    chunks = []
    for index, line in enumerate(rows[:-1]):
        match = re.fullmatch(r"publish-held-chunk=(\d+)/(\d+):([A-Za-z0-9+/=]+)", line)
        need(match is not None and int(match[1]) == index and int(match[2]) == count and
             1 <= len(match[3]) <= 1600, label + ": missing/duplicated/reordered/malformed chunk")
        chunks.append(match[3])
    need(len(chunks) == count, label + ": chunk count differs")
    raw = unbase64("".join(chunks), label)
    need(1 <= len(raw) <= 256 * 1024 and digest(raw) == marker.get("proofSha"),
         label + ": complete proof size or SHA differs")
    need(raw == archive.read(SEED + "held-proof.raw.json"),
         label + ": copied raw proof differs from the complete log")
    proof = parse(raw, label)
    need(same(proof, archive.doc(SEED + "held-proof.json")) and
         same(marker, archive.doc(SEED + "held-marker.json")), label + ": copied JSON differs")
    need(proof.get("schema") == marker.get("schema") == 1, label + ": wrong proof schema")
    for key in ("seedPid", "rootId", "hostComponent", "heldElapsedMs", "holdDeadlineElapsedMs"):
        need(same(proof.get(key), marker.get(key)), label + ": marker identity differs: " + key)
    need(proof["hostComponent"] == app_id + "/androidx.activity.ComponentActivity",
         label + ": wrong mounted host")
    integer(proof, "seedPid", label, 1)
    for key in ("rootId", "ownerId", "nativeOwnerId"):
        need(type(proof.get(key)) is str and proof[key], label + ": invalid owner: " + key)
    for key in IDENTITY[4:] + ("seedStartedElapsedMs", "armElapsedMs", "heldElapsedMs",
                              "holdDeadlineElapsedMs"):
        integer(proof, key, label)
    need(proof["seedStartedElapsedMs"] <= proof["armElapsedMs"] <= proof["heldElapsedMs"] and
         proof["holdDeadlineElapsedMs"] - proof["heldElapsedMs"] == 180000,
         label + ": device hold chronology differs")
    need(proof["contentRevisionB"] == proof["contentRevisionA"] + 1 and
         proof["catalogRevisionB"] == proof["catalogRevisionA"] + 1,
         label + ": B is not the first next generation")
    for key in ("heldPublicationVerified", "firstSameRootPublication", "namedVerified", "originalsVerified"):
        need(proof.get(key) is True, label + ": missing observation: " + key)
    raw_values = {}
    for key, sha_key, filename in (
        ("rawCatalogA", "catalogASha", "catalog-a.json"),
        ("rawCandidate", "candidateSha", "candidate.json"),
        ("rawPrevious", "previousSha", "previous.json"),
        ("rawPending", "pendingSha", "pending.json"),
    ):
        value = unbase64(proof[key], label + "/" + key)
        need(digest(value) == proof[sha_key] and value == archive.read(SEED + filename),
             label + ": raw digest/file differs: " + key)
        raw_values[key] = value
    a, b, previous, pending = (raw_values[key] for key in
                              ("rawCatalogA", "rawCandidate", "rawPrevious", "rawPending"))
    need(a == previous and a != b, label + ": previous is not exact A or candidate unchanged")
    need(same(parse(pending, label), {"version": 1, "previous": digest(a), "next": digest(b)}),
         label + ": pending marker does not bind exact A/B bytes")
    manifests = []
    for suffix, catalog_raw in (("A", a), ("B", b)):
        catalog = parse(catalog_raw, label)
        need(set(catalog) == {"version", "revision", "drafts", "retired", "active", "route"} and
             catalog["version"] == 1 and catalog["route"] == "PRO" and
             catalog["drafts"] == catalog["retired"] == [] and
             catalog["revision"] == proof["catalogRevision" + suffix], label + ": catalog shape/revision differs")
        row = catalog["active"]
        need(set(row) == {"id", "revision", "mode", "manifest", "owners", "modes"} and
             row["id"] == proof["rootId"] and row["revision"] == catalog["revision"] and
             row["mode"] == "PRO" and row["modes"] == ["PRO"] and len(row["owners"]) == 2 and
             set(row["owners"]) == {proof["ownerId"], proof["nativeOwnerId"]},
             label + ": catalog ownership differs")
        manifest_raw = unbase64(proof["manifestBytes" + suffix], label)
        need(digest(manifest_raw) == row["manifest"] == proof["manifest" + suffix],
             label + ": manifest hash differs")
        manifests.append(parse(manifest_raw, label))
    ma, mb = manifests
    need(set(ma) == set(mb) == {"version", "id", "mode", "pro", "records", "derivatives"} and
         ma["id"] == mb["id"] == proof["rootId"] and ma["mode"] == mb["mode"] == "PRO" and
         ma["version"] == mb["version"] and ma["derivatives"] == mb["derivatives"] == [],
         label + ": native root fields differ")
    pa, pb = ma["pro"], mb["pro"]
    need(pa["owner"] == pb["owner"] == proof["ownerId"] and
         pa["target"]["owner"] == proof["nativeOwnerId"], label + ": native/work owner differs")
    need(pa["established"] is True and pa["selected"] == 1 and pa["nextWorkId"] == 8 and
         pa["target"]["workId"] == proof["workId"] == 7 and
         pa["sourceRevision"] == proof["sourceRevision"] == 2 and
         pa["contentRevision"] == proof["contentRevisionA"] == 11,
         label + ": A differs from the exact authored fixture state")
    need(len(pa["history"]["undo"]) == len(pa["history"]["redo"]) == 1, label + ": missing old Undo/Redo")
    expected = copy.deepcopy(pa)
    expected["document"] = pb["document"]
    expected["contentRevision"] += 1
    expected["history"] = {"undo": pa["history"]["undo"] + [{
        "document": pa["document"], "selected": pa["selected"],
        "target": pa["target"], "reset": pa["reset"]}], "redo": []}
    expected["settledContext"]["contentRevision"] += 1
    need(same(pb, expected) and pb["contentRevision"] == proof["contentRevisionB"],
         label + ": B changes more than Current/one clock/append-A Undo/clear Redo/context clock")
    view = pa["settledContext"]
    need(set(view) == {"workId", "contentRevision", "sourceRevision", "target", "tool", "viewport"} and
         same(view["target"], {"kind": "group", "id": GROUP}) and view["tool"] == "MASK" and
         view["workId"] == proof["workId"] and view["contentRevision"] == proof["contentRevisionA"] and
         view["sourceRevision"] == proof["sourceRevision"] and proof["targetId"] == GROUP,
         label + ": canonical Group/Mask context differs")
    def f32(value):
        return struct.unpack(">f", struct.pack(">f", value))[0]
    def from_bits(bits):
        need(type(bits) is int, label + ": viewport bits are not integral")
        return struct.unpack(">f", struct.pack(">i", bits))[0]
    need(set(view["viewport"]) == {"zoom", "x", "y", "basis"} and
         [from_bits(view["viewport"][key]) for key in ("zoom", "x", "y")] ==
         [2.0, f32(.4), f32(.6)], label + ": exact nondefault viewport differs")
    records = {}
    for record in proof["records"]:
        blob = unbase64(record["raw"], label)
        need(record["sha"] not in records and digest(blob) == record["sha"],
             label + ": duplicate/corrupt immutable record")
        records[record["sha"]] = blob
    need(set(records) == set(ma["records"]) | set(mb["records"]) and
         len(ma["records"]) == len(set(ma["records"])) and len(mb["records"]) == len(set(mb["records"])),
         label + ": immutable record inventory differs")
    def document(ref):
        need(set(ref) == {"sha", "bytes"} and type(ref["bytes"]) is int and ref["bytes"] > 0,
             label + ": malformed native document ref")
        blob = records[ref["sha"]]
        need(len(blob) == ref["bytes"], label + ": native record length differs")
        return parse(blob, label + "/record")
    def refs(value):
        found = set()
        if type(value) is dict:
            if set(value) == {"sha", "bytes"}:
                document(value)
                found.add(value["sha"])
            else:
                for child in value.values():
                    found.update(refs(child))
        elif type(value) is list:
            for child in value:
                found.update(refs(child))
        return found
    need(refs(pa) == set(ma["records"]) and refs(pb) == set(mb["records"]),
         label + ": manifest record references are incomplete or expanded")
    da, db = document(pa["document"]), document(pb["document"])
    expected_doc = copy.deepcopy(da)
    groups = [node for node in expected_doc["layerTree"] if node["id"] == GROUP]
    need(len(groups) == 1 and groups[0]["kind"] == "group", label + ": Group owner differs")
    mask = groups[0]["mask"]
    need(mask["group"] == GROUP and mask["enabled"] is True and mask["inverted"] is False,
         label + ": A mask is not enabled/normal")
    mask["inverted"] = True
    need(same(db, expected_doc), label + ": B is not exactly the one owned mask inversion")
    undo, redo = pa["history"]["undo"][0], pa["history"]["redo"][0]
    expected_redo = copy.deepcopy(da)
    next(node for node in expected_redo["layerTree"] if node["id"] == GROUP)["mask"]["enabled"] = False
    need(same(document(undo["document"]), db) and same(document(pa["entry"]), db) and
         same(document(redo["document"]), expected_redo), label + ": A's original/old Redo differs")
    for entry in (undo, redo):
        need(same(entry["reset"], pa["reset"]) and same(entry["target"], pa["target"]) and
             entry["selected"] == pa["selected"], label + ": historical reset/target/selection differs")
    baselines = pa["baselines"]
    need(len(baselines) == 1 and baselines[0]["workId"] == proof["workId"] and
         same(document(baselines[0]["entry"]), db) and
         same(document(baselines[0]["saved"]), da), label + ": complete entry/saved baseline differs")
    named = unbase64(proof["namedBytes"], label)
    need(digest(named) == proof["namedSha"] == proof["namedVersion"] and
         pa["target"]["name"] == proof["namedName"] and
         same(pa["target"]["saved"], {"id": proof["namedId"], "name": proof["namedName"],
                                     "version": proof["namedVersion"]}),
         label + ": named byte custody differs")
    sources = proof["sources"]
    need(len(sources) == 4 and len({row["uri"] for row in sources}) == 4 and
         [row["uri"] for row in sources] == [layer["uri"] for layer in da["layers"]],
         label + ": four original sources differ")
    for source in sources:
        blob = unbase64(source["originalBytes"], label)
        need(len(blob) == source["bytes"] and digest(blob) == source["sha"],
             label + ": original bytes/hash differs")
    need(archive.text(SEED + "held-proof-gates.txt") ==
         "chunk-order=0\nfsynced-byte-digest=0\nraw-transaction=0\nexact-first-b=0\nhistory-context=0\nnamed-originals=0\n",
         label + ": driver held-gate receipt differs")
    return proof, digest(raw)


def utc_ns(text):
    match = re.fullmatch(r"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(?:\.(\d{1,9}))?Z", text)
    need(match is not None, "invalid UTC timestamp")
    seconds = int(datetime.strptime(match[1], "%Y-%m-%dT%H:%M:%S").replace(
        tzinfo=timezone.utc).timestamp())
    return seconds * 1_000_000_000 + int((match[2] or "").ljust(9, "0") or "0")


def tier(archive, api, apk_hashes, certificates):
    label = archive.label
    need(archive.line("checkout.txt") == CHECK and archive.line("application-tree.txt") == TREE,
         label + ": check/tree receipt differs")
    need(hashes(archive, ("pilot-input/app.apk", "pilot-input/test.apk")) == apk_hashes,
         label + ": ordered actual-input APK digests differ")
    need(archive.text("methods.csv") == SELECTOR + "\n" and
         archive.text(ROOT + "phase-method.txt") == SELECTOR + "\n" and
         archive.text(ROOT + "phase-arguments.txt") ==
         "proContextPhase=publish-seed\nproContextPhase=publish-reopen\n",
         label + ": selector/phase inventory differs")
    need(archive.line("api-level.txt") == str(api) and
         archive.line("heap.txt") == ("256m" if api == 29 else "192m"), label + ": API/heap differs")
    packages = archive.text("packages.txt").splitlines()
    need(len(packages) == 3, label + ": incomplete package/runner identities")
    app_id, test_id, runner = packages
    need(re.fullmatch(r"com\.greenezone\.gzphotoeditor\.phonetest\.v[A-Za-z0-9_.]+", app_id) and
         test_id == app_id + ".test" and runner == test_id + "/androidx.test.runner.AndroidJUnitRunner",
         label + ": wrong package/runner")
    for path in ("app-signature.txt", "test-signature.txt"):
        need(signature_receipt(archive, path) == certificates, label + ": signer receipts disagree")
    for path in ("context-wrapper.exit-code.txt", SEED + "logcat-clear.exit-code.txt",
                 SEED + "guest-dispatch.exit-code.txt"):
        zero(archive, path)
    for name in ("launcher.exit-code.txt", "capture.exit-code.txt", "guest-exit-proof.txt",
                 "junit-conversion.exit-code.txt", "logcat-clear.exit-code.txt"):
        zero(archive, FRESH + name)
    for phase, prefix in (("publish-seed", SEED), ("publish-reopen", FRESH)):
        need(archive.text(prefix + "invocation.txt") ==
             "selector=" + SELECTOR + "\nargument=proContextPhase\nphase=" + phase + "\n",
             label + ": invocation differs: " + phase)
    if api == 35:
        zero(archive, FRESH + "guest-terminal.txt")
        zero(archive, FRESH + "guest-dispatch.exit-code.txt")
        need(archive.text(FRESH + "guest-capture-status.txt") ==
             "stdout_adb=0\nstdout_tee=0\nstderr_adb=0\nterminal_zero=0\n",
             label + ": incomplete durable API35 capture")
    raw_method(archive.text(FRESH + "instrumentation.txt"), "publish-reopen", "fresh")
    junit(archive)
    held, proof_sha = held_proof(archive, app_id)
    before_raw = archive.text(SEED + "before-stop-instrumentation.txt")
    seed_raw = archive.text(SEED + "instrumentation.txt")
    need(seed_raw.startswith(before_raw), label + ": interrupted raw does not retain its pre-stop prefix")
    raw_method(before_raw, "publish-seed", "before-stop")
    terminal_text = archive.line(SEED + "guest-terminal.txt")
    need(re.fullmatch(r"-?\d+", terminal_text), label + ": missing actual interrupted shell result")
    terminal = int(terminal_text)
    reasons = raw_method(seed_raw, "publish-seed", "aborted", terminal)
    aborted = archive.doc(SEED + "aborted-proof.json")
    need(aborted.get("result") == "expected-external-abort" and aborted.get("method") == SELECTOR and
         aborted.get("argument") == "proContextPhase=publish-seed" and
         type(aborted.get("starts")) is int and aborted["starts"] == 1 and
         type(aborted.get("testCompletions")) is int and aborted["testCompletions"] == 0 and
         aborted.get("normalSuccess") is False and aborted.get("actualLiveStopVerified") is True and
         type(aborted.get("guestShellExit")) is int and aborted["guestShellExit"] == terminal and
         same(aborted.get("interruptionReasons"), reasons), label + ": expected-abort proof differs from raw")
    fresh = archive.doc(FRESH + "pro-context-result.json")
    proof_lines = [line for line in archive.text(FRESH + "success-log.txt").splitlines()
                   if line.startswith(("publish-reopen proof=", "publish-held proof="))]
    need(len(proof_lines) == 1 and proof_lines[0].startswith("publish-reopen proof=") and
         same(fresh, parse(proof_lines[0][len("publish-reopen proof="):], label)),
         label + ": fresh log and copied proof differ")
    result, chronology = archive.doc(ROOT + "result.json"), archive.doc(ROOT + "chronology.json")
    for key in IDENTITY:
        need(all(same(doc.get(key), held[key]) for doc in (aborted, result, chronology)),
             label + ": held identity mismatch: " + key)
    for key in ("seedPid", "rootId", "ownerId", "nativeOwnerId", "workId", "sourceRevision",
                "catalogRevisionA", "catalogRevisionB", "targetId", "hostComponent"):
        need(same(fresh.get(key), held[key]), label + ": fresh candidate identity mismatch: " + key)
    seed_pid, fresh_pid = held["seedPid"], integer(fresh, "reopenPid", label, 1)
    need(seed_pid != fresh_pid and result.get("reopenPid") == chronology.get("reopenPid") == fresh_pid,
         label + ": distinct fresh PID not bound")
    need(fresh.get("schema") == 1 and fresh.get("mode") == "publication" and
         result.get("result") == "passed" and result.get("mode") == "publication" and
         result.get("ordinaryMethods") == 0 and result.get("externalPhaseInvocations") == 2 and
         fresh.get("heldProofSha") == proof_sha, label + ": aggregate scope/proof digest differs")
    for key in FLAGS:
        need(fresh.get(key) is True and result.get(key) is True, label + ": missing observation " + key)
    need(result.get("targetId") == fresh.get("targetId") == GROUP, label + ": wrong restored Group")
    restored_revision = integer(fresh, "restoredRevision", label, held["catalogRevisionA"])
    final_revision = integer(fresh, "finalRevision", label, restored_revision + 1)
    need(result.get("restoredRevision") == restored_revision and result.get("finalRevision") == final_revision,
         label + ": aggregate revisions differ")
    component = app_id + "/androidx.activity.ComponentActivity"
    need(archive.line(SEED + "host-resumed.txt") ==
         f"resumed component={component} pid={seed_pid}", label + ": resumed PID/component differs")
    need(any(re.search(r"[Rr]esumedActivity[:=]", line) and component in line.split()
             for line in archive.text(SEED + "resumed-activity.txt").splitlines()),
         label + ": saved dumpsys does not show the actual resumed ComponentActivity")
    need(archive.line(ROOT + "force-stop.txt") ==
         f"external force-stop package={app_id} before={seed_pid} after=absent",
         label + ": force-stop/absence witness differs")
    archive.read(ROOT + "force-stop-command.txt")
    need(archive.line(SEED + "app-pid.txt") == str(seed_pid) and
         archive.line(FRESH + "app-pid.txt") == str(fresh_pid) and
         archive.line(ROOT + "pid-chain.txt") ==
         f"heldSeed={seed_pid} externallyStopped={seed_pid} reopen={fresh_pid}",
         label + ": PID chain differs")
    need(chronology.get("actualLiveStopVerified") is True and chronology.get("absentBeforeFreshProcess") is True,
         label + ": live stop/absence chronology missing")
    times, utc_times = [], []
    for event in EVENTS:
        text = archive.line(ROOT + event + ".ns.txt")
        need(text.isdecimal(), label + ": invalid nanosecond timestamp")
        times.append(int(text))
        stamp = archive.line(ROOT + event + ".utc.txt")
        need(re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{9}Z", stamp),
             label + ": event UTC stamp lacks the source's nanosecond precision")
        utc_times.append(utc_ns(stamp))
    need(all(right > left for left, right in zip(times, times[1:])) and
         all(right >= left for left, right in zip(utc_times, utc_times[1:])) and
         all(utc <= ns for utc, ns in zip(utc_times, times)) and
         all(right >= left for left, right in zip(times, utc_times[1:])) and
         same(chronology.get("eventsUnixNs"), dict(zip(EVENTS, times))), label + ": ordered timestamps differ")
    uptime_text = archive.line(SEED + "pre-stop-guest-uptime-ms.txt")
    need(uptime_text.isdecimal(), label + ": invalid pre-stop device clock")
    uptime = int(uptime_text)
    need(chronology.get("preStopGuestUptimeMs") == uptime and
         chronology.get("heldElapsedMs") == held["heldElapsedMs"] and
         chronology.get("holdDeadlineElapsedMs") == held["holdDeadlineElapsedMs"] and
         held["heldElapsedMs"] <= uptime and uptime + 30000 < held["holdDeadlineElapsedMs"] and
         integer(fresh, "rawCheckedElapsedMs", label) > uptime, label + ": device hold/recovery chronology differs")
    wrapper_start = utc_ns(archive.line("context-wrapper.started-utc.txt"))
    wrapper_end = utc_ns(archive.line("context-wrapper.completed-utc.txt"))
    fresh_start = utc_ns(archive.line(FRESH + "started-utc.txt"))
    fresh_end = utc_ns(archive.line(FRESH + "completed-utc.txt"))
    need(wrapper_start <= times[0] <= times[-1] < wrapper_end + 1_000_000_000 and
         fresh_start <= fresh_end and times[-2] < fresh_start + 1_000_000_000 and
         fresh_end <= times[-1], label + ": wrapper/fresh timestamps differ")
    need(archive.text(ROOT + "status.txt") == STATUS, label + ": incomplete successful chain")
    need("ordinary.instrumentation.txt" not in archive.relative_names() and
         not any(name.startswith("pro-context/") for name in archive.relative_names()),
         label + ": unexpected ordinary/completed-process replay receipts")
    return {
        "api": api, "ordinary_methods": 0, "external_phase_invocations": 2,
        "fresh_raw_passes": 1, "fresh_junit_passes": 1,
        "seed": {"result": "expected-external-abort", "raw_starts": 1, "raw_completions": 0,
                 "actual_guest_shell_exit": terminal, "interruption_reasons": reasons},
        "pids": {"held_and_stopped": seed_pid, "fresh": fresh_pid},
        "root_id": held["rootId"], "held_proof_sha256": proof_sha,
        "catalog_revisions": {"a": held["catalogRevisionA"], "b": held["catalogRevisionB"]},
        "restored_revision": restored_revision, "final_revision": final_revision,
        "duration_seconds": (times[-1] - times[0]) / 1_000_000_000,
        "api35_durable_terminal_zero": api == 35,
    }, packages


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("inputs", "api29", "api35"):
        parser.add_argument("--" + name, required=True, help="Downloaded ZIP path; read only")
        parser.add_argument("--" + name + "-sha256", help="Optional independently obtained whole-ZIP SHA256")
    args = parser.parse_args()
    for name in ("inputs", "api29", "api35"):
        pin = getattr(args, name + "_sha256")
        need(pin is None or SHA.fullmatch(pin), "invalid whole-ZIP SHA256 pin")
    with ExitStack() as stack:
        archives = {}
        for name in ("inputs", "api29", "api35"):
            archives[name] = Archive(name, getattr(args, name), getattr(args, name + "_sha256"))
            stack.callback(archives[name].close)
        inputs = archives["inputs"]
        need(inputs.line("pilot-checkout.txt") == CHECK and inputs.line("application-tree.txt") == TREE and
             inputs.text("publication-methods.csv") == SELECTOR + "\n", "inputs: source/tree/selector pin differs")
        apk_names = ("app.apk", "test.apk")
        actual = [inputs.apk_digest(name) for name in apk_names]
        need(hashes(inputs, apk_names) == actual, "inputs: manifest differs from actual ordered APK bytes")
        certificates = signature_receipt(inputs, "app-signature.txt")
        need(signature_receipt(inputs, "test-signature.txt") == certificates,
             "inputs: app/test signer receipts differ")
        results, packages = {}, []
        for api in (29, 35):
            results[str(api)], package = tier(archives["api" + str(api)], api, actual, certificates)
            packages.append(package)
        need(packages[0] == packages[1], "tiers: installed package/runner identities differ")
        return {
            "result": "passed",
            "meaning": "The supplied ZIP evidence is internally consistent with the frozen reviewed source protocol.",
            "source": {"application": APP, "check": CHECK, "application_tree": TREE,
                       "check_tree": CHECK_TREE, "workflow_blob": WORKFLOW,
                       "driver_blob": DRIVER, "fixture_blob": FIXTURE},
            "containers_sha256": {name: archive.sha256 for name, archive in archives.items()},
            "actual_input_apks_sha256": dict(zip(apk_names, actual)),
            "signature_receipts_only": {"certificate_sha256": certificates, "v2_receipts": True,
                                       "independent_apk_cryptography": False},
            "tiers": results,
            "limits": [
                "No CI provenance, current Git ref/parent, JVM/build-log, or APK signature cryptography verification.",
                "App/check/tree relation uses the independently reviewed fixed source constants; ZIP stamps bind check/tree only.",
                "Raw candidate/history/context/mask delta and retained original-byte hashes are independently decoded from receipts.",
                "Mounted UI, actual fsync/ADB stop, rollback, fresh edit/Undo and literal export pixels remain cross-bound fixture/driver observations.",
                "Only required ZIP members and actual input APK members are read; unused ZIP members are not exhaustively CRC-checked.",
            ],
        }


if __name__ == "__main__":
    try:
        report, status = main(), 0
    except Failure as error:
        report, status = {"result": "failed", "error": str(error)}, 1
    except Exception as error:
        report, status = {"result": "failed", "error": "Archive analysis could not complete",
                          "exception_type": type(error).__name__}, 1
    print(json.dumps(report, sort_keys=True, separators=(",", ":")))
    sys.exit(status)
