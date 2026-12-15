#!/usr/bin/env python3
"""Strict, offline APK-v2 artifact verifier; never executes or extracts APK code.

API: verify_apk(path, expected_package=None) -> JSON-serializable proof.
CLI: python VERIFY_APK.py FILE.apk [--expected-package com.example.app]
Smoke: python VERIFY_APK.py --self-test

This is a bounded v2 verifier, not a replacement for apksigner or Android
installation. It deliberately rejects ZIP64, ambiguous framing, unknown v2
algorithms, and nonempty signed attributes (including requirements to verify
another signing scheme). Other outer signing-block pairs are reported without
being interpreted, as permitted by the v2 format.

Producer compatibility: also accepts AOSP's single empty fourth LP signed-data
element. All its bytes remain signature-covered. Nonempty, repeated, truncated,
or other trailing elements are refused; signed attributes are still refused.

Primary format references:
https://source.android.com/docs/security/features/apksigning/v2
https://android.googlesource.com/platform/tools/apksig/+/5cdcda1cf431389763128aa4c084c2068580a9a6/src/main/java/com/android/apksig/internal/apk/v2/V2SchemeVerifier.java
https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/libs/androidfw/include/androidfw/ResourceTypes.h
https://android.googlesource.com/platform/frameworks/base/+/master/tools/aapt2/dump/DumpManifest.cpp
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import io
import json
import mmap
import os
from pathlib import Path
import re
import stat
import struct
import sys
import tempfile
import zipfile

from cryptography import x509
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import dsa, ec, padding, rsa


SCHEMA = "gz-apk-v2-proof-v1"
V2_ID = 0x7109871A
MAGIC = b"APK Sig Block 42"
CHUNK = 1 << 20
MAX_APK_BYTES = 1 << 30
MAX_SIGNING_BYTES = 16 << 20
MAX_MANIFEST_BYTES = 8 << 20
MAX_EXPANDED_BYTES = 2 << 30
MAX_ENTRY_BYTES = 512 << 20
NO_INDEX = 0xFFFFFFFF
ANDROID_NS = "http://schemas.android.com/apk/res/android"
ATTR_IDS = {
    "versionCode": 0x0101021B,
    "versionName": 0x0101021C,
    "minSdkVersion": 0x0101020C,
    "targetSdkVersion": 0x01010270,
}
# ID -> (key family, padding, digest). Unknown IDs fail closed.
ALGORITHMS = {
    0x0101: ("RSA", "PSS", "sha256"),
    0x0102: ("RSA", "PSS", "sha512"),
    0x0103: ("RSA", "PKCS1v15", "sha256"),
    0x0104: ("RSA", "PKCS1v15", "sha512"),
    0x0201: ("EC", "ECDSA", "sha256"),
    0x0202: ("EC", "ECDSA", "sha512"),
    0x0301: ("DSA", "DSA", "sha256"),
}
EMPTY_FOURTH_ELEMENT_SOURCES = {
    "producer": "https://android.googlesource.com/platform/tools/apksig/+/6be64b9339c1dad28abf75b53d3866fd42f320d6/src/main/java/com/android/apksig/internal/apk/v2/V2SchemeSigner.java",
    "producer_blob": "06da96cf2060bd7ca34ff0095cb6d3daf7b23ef4",
    "encoder": "https://android.googlesource.com/platform/tools/apksig/+/2bbf5d704da8667803af95d8c8625ec98bd7cef4/src/main/java/com/android/apksig/internal/apk/ApkSigningBlockUtils.java",
    "encoder_blob": "44dcc79903b15c8773b5e735531631eb1523eac4",
}


class VerificationError(ValueError):
    pass


class UnsupportedApk(VerificationError):
    pass


def require(condition, message):
    if not condition:
        raise VerificationError(message)


def u16(data, offset):
    require(0 <= offset <= len(data) - 2, "Truncated uint16")
    return struct.unpack_from("<H", data, offset)[0]


def u32(data, offset):
    require(0 <= offset <= len(data) - 4, "Truncated uint32")
    return struct.unpack_from("<I", data, offset)[0]


def u64(data, offset):
    require(0 <= offset <= len(data) - 8, "Truncated uint64")
    return struct.unpack_from("<Q", data, offset)[0]


class Reader:
    def __init__(self, data, label):
        self.data = data
        self.pos = 0
        self.label = label

    def take(self, size):
        require(0 <= size <= len(self.data) - self.pos,
                "Truncated " + self.label)
        value = self.data[self.pos:self.pos + size]
        self.pos += size
        return value

    def integer(self):
        return struct.unpack("<I", self.take(4))[0]

    def lp(self):
        return self.take(self.integer())

    def done(self):
        require(self.pos == len(self.data), "Trailing data in " + self.label)

    def remaining(self):
        return len(self.data) - self.pos


def sequence(data, label, limit=32):
    reader = Reader(data, label)
    result = []
    while reader.remaining():
        require(len(result) < limit, "Excessive " + label)
        item = reader.lp()
        require(bool(item), "Empty item in " + label)
        result.append(item)
    reader.done()
    return result


def _layout(data):
    """Locate a unique, terminal classic EOCD and its exact central directory."""
    candidates = []
    first = max(0, len(data) - 22 - 65535)
    pos = data.find(b"PK\x05\x06", first)
    while pos >= 0:
        if pos + 22 <= len(data) and pos + 22 + u16(data, pos + 20) == len(data):
            candidates.append(pos)
        pos = data.find(b"PK\x05\x06", pos + 1)
    require(len(candidates) == 1, "Missing or ambiguous terminal EOCD")
    eocd = candidates[0]
    fields = struct.unpack_from("<4s4H2IH", data, eocd)
    _, disk, cd_disk, on_disk, count, cd_size, cd_offset, comment_size = fields
    if (on_disk == 0xFFFF or count == 0xFFFF or
            cd_size == 0xFFFFFFFF or cd_offset == 0xFFFFFFFF or
            (eocd >= 20 and data[eocd - 20:eocd - 16] == b"PK\x06\x07")):
        raise UnsupportedApk("ZIP64 is outside this verifier's scope")
    require(disk == cd_disk == 0 and on_disk == count and count > 0,
            "Split, empty, or inconsistent ZIP")
    require(cd_offset + cd_size == eocd,
            "Central directory is not immediately followed by EOCD")
    require(cd_offset >= 32 and data[cd_offset - 16:cd_offset] == MAGIC,
            "APK signing-block footer not found")
    block_size = u64(data, cd_offset - 24)
    require(24 <= block_size <= MAX_SIGNING_BYTES, "Signing-block size out of bounds")
    block_start = cd_offset - block_size - 8
    require(block_start >= 0 and u64(data, block_start) == block_size,
            "APK signing-block sizes disagree")
    pairs = {}
    cursor = block_start + 8
    end = cd_offset - 24
    while cursor < end:
        require(cursor + 8 <= end, "Truncated signing-block pair length")
        length = u64(data, cursor)
        cursor += 8
        require(4 <= length <= end - cursor, "Invalid signing-block pair length")
        block_id = u32(data, cursor)
        require(block_id not in pairs, "Duplicate signing-block ID")
        pairs[block_id] = bytes(data[cursor + 4:cursor + length])
        cursor += length
    require(cursor == end, "Trailing signing-block pair bytes")
    require(V2_ID in pairs, "APK v2 signature is absent; no v1 fallback")
    return {
        "block_start": block_start, "block_size": block_size + 8,
        "cd_offset": cd_offset, "cd_size": cd_size,
        "eocd_offset": eocd, "comment_size": comment_size,
        "entry_count": count, "pairs": pairs,
    }


def _extra(extra):
    """Reject ZIP64; allow uninterpreted well-framed fields and zero alignment."""
    cursor = 0
    while cursor < len(extra):
        if len(extra) - cursor < 4:
            require(not any(extra[cursor:]), "Truncated ZIP extra field")
            return
        ident, size = struct.unpack_from("<HH", extra, cursor)
        cursor += 4
        if ident == 1:
            raise UnsupportedApk("ZIP64 extra field is outside scope")
        require(size <= len(extra) - cursor, "Truncated ZIP extra payload")
        cursor += size


def _zip_records(data, layout):
    """Bind central records to unique, nonoverlapping local file records."""
    cursor = layout["cd_offset"]
    records = []
    names = set()
    local_ranges = []
    expanded = 0
    for _ in range(layout["entry_count"]):
        require(cursor + 46 <= layout["eocd_offset"], "Truncated central record")
        fields = struct.unpack_from("<4s6H3I5H2I", data, cursor)
        (signature, made, needed, flags, method, time, date, crc, compressed,
         size, name_len, extra_len, comment_len, disk, internal, external,
         offset) = fields
        require(signature == b"PK\x01\x02", "Invalid central-directory record")
        if 0xFFFFFFFF in (compressed, size, offset) or disk == 0xFFFF:
            raise UnsupportedApk("ZIP64 central record is outside scope")
        require(disk == 0, "Split ZIP entry")
        if flags & ~0x080E or method not in (0, 8):
            raise UnsupportedApk("Unsupported ZIP flags or compression")
        require(needed <= 20, "Unsupported ZIP extraction version")
        end = cursor + 46 + name_len + extra_len + comment_len
        require(end <= layout["eocd_offset"], "Central record exceeds directory")
        raw_name = bytes(data[cursor + 46:cursor + 46 + name_len])
        try:
            name = raw_name.decode("utf-8" if flags & 0x0800 else "cp437")
        except UnicodeError as exc:
            raise VerificationError("Malformed ZIP filename") from exc
        require(bool(name) and "\x00" not in name and "\\" not in name and
                not name.startswith("/") and
                all(part not in ("", ".", "..") for part in name.rstrip("/").split("/")),
                "Unsafe or ambiguous ZIP filename")
        require(name not in names, "Duplicate ZIP member name")
        names.add(name)
        mode = (external >> 16) & 0o170000
        require(mode in (0, stat.S_IFREG, stat.S_IFDIR), "Nonregular ZIP member")
        _extra(bytes(data[cursor + 46 + name_len:cursor + 46 + name_len + extra_len]))
        require(size <= MAX_ENTRY_BYTES, "ZIP member exceeds verifier byte bound")
        expanded += size
        require(expanded <= MAX_EXPANDED_BYTES, "ZIP expanded total exceeds verifier bound")
        require(offset + 30 <= layout["block_start"], "Local record outside protected data")
        local = struct.unpack_from("<4s5H3I2H", data, offset)
        (local_sig, local_needed, local_flags, local_method, local_time, local_date,
         local_crc, local_compressed, local_size, local_name_len, local_extra_len) = local
        require(local_sig == b"PK\x03\x04" and local_needed == needed and
                local_flags == flags and local_method == method and
                local_time == time and local_date == date,
                "Local and central ZIP headers disagree")
        local_name_start = offset + 30
        payload_start = local_name_start + local_name_len + local_extra_len
        require(payload_start + compressed <= layout["block_start"],
                "ZIP payload overlaps signing block")
        require(bytes(data[local_name_start:local_name_start + local_name_len]) == raw_name,
                "Local and central ZIP filenames disagree")
        _extra(bytes(data[local_name_start + local_name_len:payload_start]))
        payload_end = payload_start + compressed
        end_local = payload_end
        if flags & 8:
            require(local_crc in (0, crc) and local_compressed in (0, compressed) and
                    local_size in (0, size), "Inconsistent data-descriptor placeholders")
            require(payload_end + 12 <= layout["block_start"], "Truncated data descriptor")
            if data[payload_end:payload_end + 4] == b"PK\x07\x08":
                require(crc != 0x08074B50, "Ambiguous data-descriptor marker")
                payload_end += 4
            require(payload_end + 12 <= layout["block_start"], "Truncated data descriptor")
            require(struct.unpack_from("<3I", data, payload_end) == (crc, compressed, size),
                    "Data descriptor disagrees with central record")
            end_local = payload_end + 12
        else:
            require((local_crc, local_compressed, local_size) == (crc, compressed, size),
                    "Local ZIP CRC/size disagrees with central record")
        local_ranges.append((offset, end_local))
        records.append({"name": name, "size": size, "compressed_size": compressed,
                        "crc32": crc, "offset": offset})
        cursor = end
    require(cursor == layout["eocd_offset"], "Unused or trailing central-directory records")
    ordered = sorted(local_ranges)
    require(ordered[0][0] == 0, "Prepended ZIP data is outside verifier scope")
    for previous, current in zip(ordered, ordered[1:]):
        require(previous[1] <= current[0], "Overlapping local ZIP entries")
    require("AndroidManifest.xml" in names and "classes.dex" in names,
            "Required AndroidManifest.xml or classes.dex is missing")
    return records, expanded


def _content_digest(data, layout, algorithm):
    """Android's per-section 1MiB chunks; only the EOCD's CD offset is patched."""
    eocd = bytearray(data[layout["eocd_offset"]:])
    struct.pack_into("<I", eocd, 16, layout["block_start"])
    ranges = [(0, layout["block_start"]),
              (layout["cd_offset"], layout["eocd_offset"])]
    count = sum((end - start + CHUNK - 1) // CHUNK for start, end in ranges)
    count += (len(eocd) + CHUNK - 1) // CHUNK
    top = hashlib.new(algorithm, b"\x5a" + struct.pack("<I", count))
    for start, end in ranges:
        for offset in range(start, end, CHUNK):
            piece = data[offset:min(offset + CHUNK, end)]
            top.update(hashlib.new(algorithm, b"\xa5" + struct.pack("<I", len(piece)) + piece).digest())
    for offset in range(0, len(eocd), CHUNK):
        piece = eocd[offset:offset + CHUNK]
        top.update(hashlib.new(algorithm, b"\xa5" + struct.pack("<I", len(piece)) + piece).digest())
    return top.digest(), count


def _algorithm_records(encoded, label):
    items = []
    used = set()
    for encoded_item in sequence(encoded, label):
        item = Reader(encoded_item, label + " item")
        algorithm = item.integer()
        value = item.lp()
        item.done()
        require(algorithm not in used, "Duplicate " + label + " algorithm")
        used.add(algorithm)
        require(bool(value), "Empty " + label + " value")
        if algorithm not in ALGORITHMS:
            raise UnsupportedApk("Unsupported v2 algorithm 0x%04x" % algorithm)
        items.append((algorithm, value))
    require(bool(items), "No " + label)
    return items


def _key_info(key):
    if isinstance(key, rsa.RSAPublicKey):
        require(key.key_size in (1024, 2048, 4096, 8192, 16384), "Unsupported RSA size")
        return {"family": "RSA", "bits": key.key_size}
    if isinstance(key, ec.EllipticCurvePublicKey):
        require(key.curve.name in ("secp256r1", "secp384r1", "secp521r1"), "Unsupported EC curve")
        return {"family": "EC", "bits": key.key_size, "curve": key.curve.name}
    if isinstance(key, dsa.DSAPublicKey):
        require(key.key_size in (1024, 2048, 3072), "Unsupported DSA size")
        return {"family": "DSA", "bits": key.key_size}
    raise UnsupportedApk("Unsupported signing-key family")


def _verify_signature(key, algorithm, signature, signed_data):
    family, mode, digest_name = ALGORITHMS[algorithm]
    require(_key_info(key)["family"] == family, "Algorithm and public-key family disagree")
    digest = hashes.SHA256() if digest_name == "sha256" else hashes.SHA512()
    try:
        if family == "RSA":
            pad = (padding.PSS(mgf=padding.MGF1(digest), salt_length=digest.digest_size)
                   if mode == "PSS" else padding.PKCS1v15())
            key.verify(signature, signed_data, pad, digest)
        elif family == "EC":
            key.verify(signature, signed_data, ec.ECDSA(digest))
        else:
            key.verify(signature, signed_data, digest)
    except InvalidSignature as exc:
        raise VerificationError("V2 signature did not verify for 0x%04x" % algorithm) from exc


def _signers(data, layout):
    container = Reader(layout["pairs"][V2_ID], "v2 block")
    encoded_signers = container.lp()
    container.done()
    encoded_items = sequence(encoded_signers, "v2 signers", limit=8)
    require(bool(encoded_items), "V2 has no signers")
    computed = {}
    reports = []
    identities = set()
    for index, encoded in enumerate(encoded_items):
        signer = Reader(encoded, "v2 signer")
        signed_data = signer.lp()
        signatures = _algorithm_records(signer.lp(), "signatures")
        spki = signer.lp()
        signer.done()
        try:
            key = serialization.load_der_public_key(spki)
            require(key.public_bytes(serialization.Encoding.DER,
                    serialization.PublicFormat.SubjectPublicKeyInfo) == spki,
                    "Noncanonical or trailing SPKI data")
        except (ValueError, TypeError) as exc:
            raise VerificationError("Invalid signer SPKI: " + str(exc)) from exc
        # Authenticate the exact signed-data bytes before interpreting its records.
        for algorithm, signature in signatures:
            _verify_signature(key, algorithm, signature, signed_data)
        signed = Reader(signed_data, "signed data")
        digests = _algorithm_records(signed.lp(), "digests")
        certificates = sequence(signed.lp(), "certificates", limit=8)
        attributes = sequence(signed.lp(), "signed attributes")
        # The immutable AOSP producer above encodes digests, certificates,
        # attributes, then new byte[0] as FOUR LP elements. Its encoder writes
        # a uint32 LE length even for an empty element: exactly four zero bytes.
        # Authenticate those bytes unchanged; parse only one empty fourth item.
        empty_fourth_element = False
        if signed.remaining():
            fourth = signed.lp()
            if fourth:
                raise UnsupportedApk("Nonempty fourth signed-data element is unsupported")
            empty_fourth_element = True
        signed.done()
        require([a for a, _ in signatures] == [a for a, _ in digests],
                "Ordered signature/digest algorithm IDs disagree")
        require(bool(certificates), "Signer has no certificate")
        cert_reports = []
        first_key = None
        for cert_index, encoded_cert in enumerate(certificates):
            try:
                cert = x509.load_der_x509_certificate(encoded_cert)
            except ValueError as exc:
                raise VerificationError("Malformed X.509 certificate") from exc
            require(cert.public_bytes(serialization.Encoding.DER) == encoded_cert,
                    "Noncanonical or trailing certificate DER")
            cert_spki = cert.public_key().public_bytes(
                serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
            if cert_index == 0:
                first_key = cert_spki
            cert_reports.append({
                "sha256": hashlib.sha256(encoded_cert).hexdigest(),
                "der_bytes": len(encoded_cert),
                "subject": cert.subject.rfc4514_string(),
                "issuer": cert.issuer.rfc4514_string(),
                "serial_number": str(cert.serial_number),
            })
        require(first_key == spki, "Certificate SPKI differs from signer SPKI")
        fingerprint = hashlib.sha256(spki).hexdigest()
        require(fingerprint not in identities, "Duplicate signer identity")
        identities.add(fingerprint)
        for attribute in attributes:
            require(len(attribute) >= 4, "Truncated signed attribute ID")
            ident = u32(attribute, 0)
            if ident == 0xBEEFF00D and len(attribute) == 8:
                raise UnsupportedApk(
                    "Signed v2 stripping-protection attribute requires scheme %d verification; "
                    "this verifier proves v2 only" % u32(attribute, 4))
            raise UnsupportedApk("Unsupported signed v2 attribute 0x%08x" % ident)
        algorithm_reports = []
        for algorithm, expected in digests:
            digest_name = ALGORITHMS[algorithm][2]
            if digest_name not in computed:
                computed[digest_name] = _content_digest(data, layout, digest_name)
            actual, count = computed[digest_name]
            require(hmac.compare_digest(expected, actual),
                    "V2 protected-content digest mismatch for " + digest_name)
            algorithm_reports.append({
                "id": "0x%04x" % algorithm, "family": ALGORITHMS[algorithm][0],
                "signature_mode": ALGORITHMS[algorithm][1],
                "digest_algorithm": digest_name,
                "signature_verified": True, "content_digest_verified": True,
                "content_digest": actual.hex(), "chunk_count": count,
            })
        reports.append({
            "index": index, "certificate_sha256": cert_reports[0]["sha256"],
            "public_key_sha256": fingerprint, "public_key": _key_info(key),
            "certificates": cert_reports,
            "certificate_spki_matches": True,
            "signed_data_sha256": hashlib.sha256(signed_data).hexdigest(),
            "signed_data_empty_fourth_element": empty_fourth_element,
            "algorithms": algorithm_reports, "signed_attributes": [],
        })
    return reports, {name: value[0].hex() for name, value in computed.items()}


def _string_pool(chunk):
    require(u16(chunk, 2) == 28 and len(chunk) >= 28, "Unsupported string-pool header")
    count, styles, flags, strings_start, styles_start = struct.unpack_from("<5I", chunk, 8)
    require(count <= 100000 and styles == 0 and styles_start == 0,
            "Styled or excessive manifest string pool is unsupported")
    require(flags & ~0x101 == 0, "Unsupported string-pool flags")
    require(28 + 4 * count <= strings_start <= len(chunk), "Invalid string-pool offsets")
    utf8 = bool(flags & 0x100)
    result = []
    for index in range(count):
        pos = strings_start + u32(chunk, 28 + 4 * index)
        require(strings_start <= pos < len(chunk), "String outside pool")

        def length8(offset):
            require(offset < len(chunk), "Truncated UTF-8 length")
            first = chunk[offset]
            if first & 0x80:
                require(offset + 1 < len(chunk), "Truncated UTF-8 long length")
                return ((first & 0x7F) << 8) | chunk[offset + 1], offset + 2
            return first, offset + 1

        if utf8:
            units, pos = length8(pos)
            size, pos = length8(pos)
            require(pos + size < len(chunk) and chunk[pos + size] == 0,
                    "Unterminated UTF-8 string")
            text = chunk[pos:pos + size].decode("utf-8", errors="strict")
            require(len(text.encode("utf-16le")) // 2 == units, "UTF-8 string length mismatch")
        else:
            units = u16(chunk, pos)
            pos += 2
            if units & 0x8000:
                units = ((units & 0x7FFF) << 16) | u16(chunk, pos)
                pos += 2
            size = units * 2
            require(pos + size + 2 <= len(chunk) and u16(chunk, pos + size) == 0,
                    "Unterminated UTF-16 string")
            text = chunk[pos:pos + size].decode("utf-16le", errors="strict")
        require("\x00" not in text, "Embedded NUL in manifest string")
        result.append(text)
    return result, "utf-8" if utf8 else "utf-16le"


def parse_manifest(data):
    """Read literal compiled-XML identity; absent optional declarations stay null."""
    require(8 <= len(data) <= MAX_MANIFEST_BYTES and u16(data, 0) == 3 and
            u16(data, 2) == 8 and u32(data, 4) == len(data), "Invalid binary Android XML")
    strings = None
    resource_ids = []
    pool_encoding = None
    resource_map_seen = False
    elements = []
    namespaces = []
    root_seen = False
    root_closed = False
    sdk_seen = False
    identity = {"version_code": None, "version_name": None,
                "min_sdk": None, "target_sdk": None}
    cursor = 8
    nodes = 0

    def string(index, nullable=False):
        if index == NO_INDEX and nullable:
            return None
        require(strings is not None and 0 <= index < len(strings), "Invalid XML string reference")
        return strings[index]

    while cursor < len(data):
        require(cursor + 8 <= len(data), "Truncated XML chunk")
        kind, header, size = struct.unpack_from("<HHI", data, cursor)
        require(8 <= header <= size and size % 4 == 0 and cursor + size <= len(data),
                "Invalid XML chunk size")
        chunk = data[cursor:cursor + size]
        nodes += 1
        require(nodes <= 50000, "Excessive manifest chunks")
        if kind == 1:
            require(strings is None and not root_seen, "Repeated or late string pool")
            strings, pool_encoding = _string_pool(chunk)
        elif kind == 0x0180:
            require(strings is not None and not root_seen and not resource_map_seen and header == 8,
                    "Repeated, late, or malformed resource map")
            require((size - 8) // 4 <= len(strings), "Resource map exceeds string count")
            resource_ids = [u32(chunk, pos) for pos in range(8, size, 4)]
            resource_map_seen = True
        elif kind in (0x0100, 0x0101):
            require(strings is not None and header == 16 and size == 24, "Invalid namespace chunk")
            string(u32(chunk, 12), nullable=True)
            pair = (string(u32(chunk, 16), nullable=True), string(u32(chunk, 20)))
            if kind == 0x0100:
                require(not root_closed, "Namespace begins after root")
                namespaces.append(pair)
            else:
                require(bool(namespaces) and namespaces.pop() == pair, "Unbalanced XML namespace")
        elif kind == 0x0102:
            require(strings is not None and header == 16 and size >= 36, "Invalid start element")
            string(u32(chunk, 12), nullable=True)
            namespace = string(u32(chunk, 16), nullable=True)
            name = string(u32(chunk, 20))
            attr_start, attr_size, count, id_index, class_index, style_index = struct.unpack_from("<6H", chunk, 24)
            require(attr_start == 20 and attr_size == 20 and 36 + count * 20 == size,
                    "Unsupported element attribute layout")
            require(all(value <= count for value in (id_index, class_index, style_index)),
                    "Invalid XML attribute index")
            require(not root_closed, "Multiple XML roots")
            if not elements:
                require(not root_seen and namespace is None and name == "manifest", "Invalid manifest root")
                root_seen = True
            attrs = {}
            used_resources = set()
            for index in range(count):
                offset = 36 + index * 20
                ns_index, name_index, raw_index = struct.unpack_from("<3I", chunk, offset)
                attr_ns = string(ns_index, nullable=True)
                attr_name = string(name_index)
                raw = string(raw_index, nullable=True)
                value_size, res0, value_type, value = struct.unpack_from("<HBBI", chunk, offset + 12)
                require(value_size == 8 and res0 == 0, "Invalid typed XML value")
                resource_id = resource_ids[name_index] if name_index < len(resource_ids) else 0
                attr_key = (attr_ns, attr_name)
                require(attr_key not in attrs, "Duplicate XML attribute")
                if resource_id:
                    require(resource_id not in used_resources, "Repeated attribute resource ID")
                    used_resources.add(resource_id)
                if resource_id in ATTR_IDS.values():
                    require(attr_ns == ANDROID_NS and ATTR_IDS.get(attr_name) == resource_id,
                            "Ambiguous Android attribute name/ID/namespace")
                typed = string(value) if value_type == 3 else value
                if value_type == 3 and raw is not None:
                    require(raw == typed, "Raw and typed XML strings disagree")
                attrs[attr_key] = (value_type, typed, resource_id)
            def get(name, namespace, expected_type):
                item = attrs.get((namespace, name))
                if item is None:
                    return None
                value_type, value, resource_id = item
                if namespace == ANDROID_NS:
                    require(resource_id == ATTR_IDS[name], "Wrong resource ID for " + name)
                else:
                    require(resource_id == 0, "Unexpected resource ID for package")
                if expected_type == "string":
                    require(value_type == 3 and isinstance(value, str), "Nonliteral " + name)
                else:
                    require(value_type in (0x10, 0x11) and 0 <= value <= 0x7FFFFFFF,
                            "Nonliteral or invalid integer " + name)
                return value
            if not elements:
                identity["package"] = get("package", None, "string")
                identity["version_code"] = get("versionCode", ANDROID_NS, "integer")
                identity["version_name"] = get("versionName", ANDROID_NS, "string")
            elif len(elements) == 1 and namespace is None and name == "uses-sdk":
                require(not sdk_seen, "Repeated uses-sdk element")
                sdk_seen = True
                identity["min_sdk"] = get("minSdkVersion", ANDROID_NS, "integer")
                identity["target_sdk"] = get("targetSdkVersion", ANDROID_NS, "integer")
            elements.append((namespace, name))
        elif kind == 0x0103:
            require(strings is not None and header == 16 and size == 24, "Invalid end element")
            string(u32(chunk, 12), nullable=True)
            pair = (string(u32(chunk, 16), nullable=True), string(u32(chunk, 20)))
            require(bool(elements) and elements.pop() == pair, "Unbalanced XML elements")
            if not elements:
                root_closed = True
        else:
            raise UnsupportedApk("Unsupported manifest chunk 0x%04x" % kind)
        cursor += size
    require(root_seen and root_closed and not elements and not namespaces, "Incomplete XML tree")
    require(isinstance(identity.get("package"), str) and
            re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+",
                         identity["package"]) is not None, "Invalid literal package")
    # Instrumentation APKs can omit version declarations. Absence is not an
    # unknown/ambiguous value and must not be replaced by the app's source value.
    # If a field is present, get() above still requires its exact literal type.
    identity["absent_declarations"] = [name for name in
        ("version_code", "version_name", "min_sdk", "target_sdk") if identity[name] is None]
    identity["string_pool_encoding"] = pool_encoding
    identity["sha256"] = hashlib.sha256(data).hexdigest()
    return identity


def verify_apk(path, expected_package=None):
    """Return verified v2/ZIP/manifest facts, or raise without a partial success."""
    path = Path(path)
    with path.open("rb") as handle:
        before = os.fstat(handle.fileno())
        require(stat.S_ISREG(before.st_mode) and 32 <= before.st_size <= MAX_APK_BYTES,
                "APK is not a bounded regular file")
        with mmap.mmap(handle.fileno(), 0, access=mmap.ACCESS_READ) as data:
            layout = _layout(data)
            records, expanded = _zip_records(data, layout)
            signers, digests = _signers(data, layout)
            whole_hash = hashlib.sha256()
            for offset in range(0, len(data), CHUNK):
                whole_hash.update(data[offset:offset + CHUNK])
            with zipfile.ZipFile(handle) as archive:
                infos = archive.infolist()
                require([entry.filename for entry in infos] == [record["name"] for record in records],
                        "ZIP library and independent directory parse disagree")
                manifest_bytes = None
                for info, record in zip(infos, records):
                    require(info.file_size == record["size"] and info.CRC == record["crc32"],
                            "ZIP member metadata mismatch")
                    if info.filename == "AndroidManifest.xml":
                        require(info.file_size <= MAX_MANIFEST_BYTES, "Manifest exceeds verifier bound")
                        manifest_bytes = archive.read(info)
                    else:
                        with archive.open(info) as member:
                            while member.read(CHUNK):
                                pass
                require(manifest_bytes is not None, "Manifest missing")
                manifest = parse_manifest(manifest_bytes)
            if expected_package is not None:
                require(manifest["package"] == expected_package, "APK package does not match expected package")
            after = os.fstat(handle.fileno())
            require((before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns, before.st_ctime_ns) ==
                    (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns),
                    "APK changed during verification")
            report = {
                "schema": SCHEMA, "verified": True,
                "verification_scope": "strict APK v2 signatures, protected bytes, classic ZIP, literal binary-manifest identity",
                "file": str(path.resolve()), "apk_size": len(data), "apk_sha256": whole_hash.hexdigest(),
                "signer_count": len(signers), "signers": signers, "content_digests": digests,
                "empty_fourth_element_sources": EMPTY_FOURTH_ELEMENT_SOURCES,
                "manifest": manifest, "expected_package": expected_package,
                "certificate_sha256": signers[0]["certificate_sha256"] if len(signers) == 1 else None,
                "public_key_sha256": signers[0]["public_key_sha256"] if len(signers) == 1 else None,
                "zip": {"entries": len(records), "expanded_bytes": expanded,
                        "all_member_crcs_verified": True, "has_classes_dex": True,
                        "comment_bytes": layout["comment_size"]},
                "layout": {key: layout[key] for key in
                           ("block_start", "block_size", "cd_offset", "cd_size", "eocd_offset")},
                "outer_signing_block_ids": ["0x%08x" % ident for ident in layout["pairs"]],
                "uninterpreted_outer_block_ids": ["0x%08x" % ident for ident in layout["pairs"] if ident != V2_ID],
                "not_verified": [
                    "APK signature schemes v1/v3/v3.1/v4 and source stamps",
                    "certificate CA trust, validity policy, or a pinned debug-key identity",
                    "Android installation, execution, or test outcomes",
                    "CI checkout/build provenance; bind this APK SHA256 to the authenticated artifact and original job",
                ],
            }
            return report


def _self_test():
    """Synthetic bytes only. Independent encoding includes a 1MiB boundary."""
    from datetime import datetime, timezone
    from cryptography.x509.oid import NameOID

    def lp(value):
        return struct.pack("<I", len(value)) + value

    def chunk(kind, body, header=8):
        return struct.pack("<HHI", kind, header, 8 + len(body)) + body

    def manifest(utf8=True, omit_versions=False):
        strings = ["manifest", "package", "com.example.v2fixture", "versionCode",
                   "versionName", "1.0", "uses-sdk", "minSdkVersion", "targetSdkVersion",
                   "android", ANDROID_NS, "application"]
        blob = bytearray()
        offsets = []
        for item in strings:
            offsets.append(len(blob))
            if utf8:
                raw = item.encode("utf-8")
                require(len(raw) < 128, "Synthetic string too large")
                blob += bytes([len(item), len(raw)]) + raw + b"\x00"
            else:
                raw = item.encode("utf-16le")
                blob += struct.pack("<H", len(item)) + raw + b"\x00\x00"
        while len(blob) % 4:
            blob += b"\x00"
        pool = chunk(1, struct.pack("<5I", len(strings), 0, 0x100 if utf8 else 0,
                                   28 + 4 * len(strings), 0) +
                     b"".join(struct.pack("<I", value) for value in offsets) + blob, 28)
        resource_ids = [0, 0, 0, 0x0101021B, 0x0101021C, 0, 0, 0x0101020C, 0x01010270]
        mapping = chunk(0x0180, b"".join(struct.pack("<I", value) for value in resource_ids))
        def node(kind, extension):
            return chunk(kind, struct.pack("<II", 1, NO_INDEX) + extension, 16)
        def attr(ns, name, value_type, value):
            return struct.pack("<IIIHBBI", ns, name, value if value_type == 3 else NO_INDEX,
                               8, 0, value_type, value)
        def start(name, attrs):
            return node(0x0102, struct.pack("<II6H", NO_INDEX, name, 20, 20, len(attrs), 0, 0, 0) +
                        b"".join(attrs))
        def end(name):
            return node(0x0103, struct.pack("<II", NO_INDEX, name))
        body = pool + mapping + node(0x0100, struct.pack("<II", 9, 10))
        root_attrs = [attr(NO_INDEX, 1, 3, 2)]
        if not omit_versions:
            root_attrs += [attr(10, 3, 0x10, 1), attr(10, 4, 3, 5)]
        body += start(0, root_attrs)
        body += start(6, [attr(10, 7, 0x10, 29), attr(10, 8, 0x10, 36)]) + end(6)
        body += start(11, []) + end(11) + end(0)
        body += node(0x0101, struct.pack("<II", 9, 10))
        return chunk(3, body)

    rsa_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    ec_key = ec.generate_private_key(ec.SECP256R1())
    dsa_key = dsa.generate_private_key(key_size=2048)
    def certificate(key):
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Synthetic verifier fixture")])
        return (x509.CertificateBuilder().subject_name(name).issuer_name(name)
                .public_key(key.public_key()).serial_number(1)
                .not_valid_before(datetime(2020, 1, 1, tzinfo=timezone.utc))
                .not_valid_after(datetime(2040, 1, 1, tzinfo=timezone.utc))
                .sign(key, hashes.SHA256()).public_bytes(serialization.Encoding.DER))

    def build(algorithm=0x0103, utf8=True, wrong_certificate=False, signed_attributes=b"",
              omit_versions=False, signed_trailer=b""):
        key = rsa_key if algorithm < 0x0200 else ec_key if algorithm < 0x0300 else dsa_key
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_STORED) as output:
            output.writestr("AndroidManifest.xml", manifest(utf8, omit_versions))
            output.writestr("classes.dex", b"synthetic-payload-v2:" + bytes(range(251)) * 4200)
        raw = archive.getvalue()
        eocd = len(raw) - 22
        cd = struct.unpack_from("<I", raw, eocd + 16)[0]
        digest_name = "sha512" if algorithm in (0x0102, 0x0104, 0x0202) else "sha256"
        # Encoder-side calculation is separate from _content_digest.
        pieces = [section[i:i + 1048576] for section in (raw[:cd], raw[cd:eocd], raw[eocd:])
                  for i in range(0, len(section), 1048576)]
        leaf_digests = [hashlib.new(digest_name, bytes([165]) +
                        len(piece).to_bytes(4, "little") + piece).digest() for piece in pieces]
        expected = hashlib.new(digest_name, bytes([90]) +
                   len(pieces).to_bytes(4, "little") + b"".join(leaf_digests)).digest()
        cert = certificate(ec_key if wrong_certificate else key)
        signed_data = (lp(lp(struct.pack("<I", algorithm) + lp(expected))) +
                       lp(lp(cert)) + lp(signed_attributes) + signed_trailer)
        digest = hashes.SHA512() if digest_name == "sha512" else hashes.SHA256()
        if algorithm < 0x0200:
            pad = (padding.PSS(mgf=padding.MGF1(digest), salt_length=digest.digest_size)
                   if algorithm in (0x0101, 0x0102) else padding.PKCS1v15())
            signature = key.sign(signed_data, pad, digest)
        elif algorithm < 0x0300:
            signature = key.sign(signed_data, ec.ECDSA(digest))
        else:
            signature = key.sign(signed_data, digest)
        spki = key.public_key().public_bytes(serialization.Encoding.DER,
                                             serialization.PublicFormat.SubjectPublicKeyInfo)
        signer = lp(signed_data) + lp(lp(struct.pack("<I", algorithm) + lp(signature))) + lp(spki)
        value = lp(lp(signer))
        pair = struct.pack("<QI", 4 + len(value), V2_ID) + value
        block_size = len(pair) + 24
        block = struct.pack("<Q", block_size) + pair + struct.pack("<Q", block_size) + MAGIC
        tail = bytearray(raw[eocd:])
        struct.pack_into("<I", tail, 16, cd + len(block))
        result = raw[:cd] + block + raw[cd:eocd] + tail
        return result, signature, expected.hex()

    passed = []
    refused = []
    with tempfile.TemporaryDirectory(prefix="gz3-v2-smoke-", dir=Path(__file__).parent) as directory:
        path = Path(directory) / "synthetic.apk"
        for algorithm in ALGORITHMS:
            raw, _, expected = build(algorithm, utf8=algorithm != 0x0103)
            path.write_bytes(raw)
            proof = verify_apk(path, "com.example.v2fixture")
            require(proof["signers"][0]["algorithms"][0]["content_digest"] == expected,
                    "Synthetic expected digest differs")
            require(proof["manifest"]["min_sdk"] == 29 and proof["manifest"]["version_code"] == 1,
                    "Synthetic manifest differs")
            require(proof["signers"][0]["signed_data_empty_fourth_element"] is False,
                    "Three-field signed data incorrectly reports producer element")
            passed.append("0x%04x" % algorithm)
        raw, _, _ = build(omit_versions=True)
        path.write_bytes(raw)
        optional_proof = verify_apk(path, "com.example.v2fixture")
        require(optional_proof["manifest"]["absent_declarations"] ==
                ["version_code", "version_name"], "Missing version declarations were invented")
        raw, signature, expected = build(signed_trailer=lp(b""))
        path.write_bytes(raw)
        producer_proof = verify_apk(path, "com.example.v2fixture")
        require(producer_proof["signers"][0]["signed_data_empty_fourth_element"] is True and
                producer_proof["signers"][0]["algorithms"][0]["content_digest"] == expected,
                "AOSP empty fourth element did not reach verified content digest")
        payload_bad = bytearray(raw)
        payload_bad[raw.index(b"synthetic-payload-v2:")] ^= 1
        signature_bad = bytearray(raw)
        signature_bad[raw.index(signature)] ^= 1
        footer_bad = bytearray(raw)
        footer_bad[raw.index(MAGIC) - 8] ^= 1
        wrong_cert, _, _ = build(wrong_certificate=True)
        attributes, _, _ = build(signed_attributes=lp(struct.pack("<II", 0xBEEFF00D, 3)))
        nonempty_fourth, _, _ = build(signed_trailer=lp(b"x"))
        repeated_fourth, _, _ = build(signed_trailer=lp(b"") + lp(b""))
        truncated_fourth, _, _ = build(signed_trailer=b"\x00\x00\x00")
        missing_fourth_body, _, _ = build(signed_trailer=struct.pack("<I", 1))
        cases = [
            ("payload mutation", payload_bad, "content digest"),
            ("signature mutation", signature_bad, "signature"),
            ("footer mutation", footer_bad, "signing-block"),
            ("certificate/key mismatch", wrong_cert, "Certificate SPKI"),
            ("newer signed scheme requirement", attributes, "stripping-protection"),
            ("nonempty fourth signed element", nonempty_fourth, "Nonempty fourth"),
            ("repeated empty fourth element", repeated_fourth, "Trailing data in signed data"),
            ("truncated fourth element length", truncated_fourth, "Truncated signed data"),
            ("fourth element missing declared body", missing_fourth_body, "Truncated signed data"),
            ("trailing file data", raw + b"x", "EOCD"),
            ("truncated file", raw[:-3], "EOCD"),
        ]
        for label, encoded, diagnostic in cases:
            path.write_bytes(encoded)
            try:
                verify_apk(path)
            except VerificationError as error:
                require(diagnostic.lower() in str(error).lower(), "Unexpected failure for " + label + ": " + str(error))
                refused.append(label)
            else:
                raise AssertionError("Accepted negative control: " + label)
        path.write_bytes(raw)
        try:
            verify_apk(path, "com.example.wrong")
        except VerificationError as error:
            require("package" in str(error), "Wrong package failure")
            refused.append("expected package mismatch")
        else:
            raise AssertionError("Accepted wrong expected package")
    return {"self_test": "passed", "synthetic_only": True,
            "positive_algorithms": passed, "negative_controls": refused,
            "aosp_empty_fourth_element": True,
            "utf8_and_utf16_manifest": True, "crosses_1mib_boundary": True}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", nargs="?")
    parser.add_argument("--expected-package")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    try:
        if args.self_test:
            require(args.apk is None, "Self-test does not accept an artifact path")
            result = _self_test()
        else:
            require(args.apk is not None, "An APK path is required")
            result = verify_apk(args.apk, args.expected_package)
        print(json.dumps(result, sort_keys=True, indent=2))
        return 0
    except (VerificationError, ValueError, OSError, zipfile.BadZipFile) as error:
        print(json.dumps({"schema": SCHEMA, "verified": False,
                          "error_type": type(error).__name__, "error": str(error)}, sort_keys=True))
        return 1


if __name__ == "__main__":
    sys.exit(main())
