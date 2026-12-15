"""Shared ZIP and public signer receipt checks for the bounded repair suite."""
import base64
import hashlib
import json
import re
import struct
import zipfile
from pathlib import PurePosixPath

APP = "c81f3d470bcd9c9313d89a15b04422f514692cd1"
TREE = "9fdf49f9be79eab5158c470464d5d6f416f8ea73"
CHECK = "6eed3a8caec5555bb30c67d6e2c5ba3b62b202f4"
CHECK_TREE = "673a09790f93ca76f4bf828b44049432b4b20c3c"
WORKFLOW = "33b5ac62eda3697feeff1f7db8a0838a6fda4cd1"
DRIVER = "d15967071a593016100c3bf5ad075a13ecbf3f0c"
FIXTURE = "ced3281ea948ff76ef0c9384df5d5094a68862ad"
SHA = re.compile(r"[0-9a-f]{64}")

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


