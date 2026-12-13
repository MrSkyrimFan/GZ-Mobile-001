#!/usr/bin/env python3
"""Private APK-v2 evidence inspector; not an Android installability or trust check.

Specification: https://source.android.com/docs/security/features/apksigning/v2
No APK files, CI, downloads, credentials or network access are built into this tool.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import mmap
import re
import struct
import zipfile
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import dsa, ec, padding, rsa


MAX_APK = 1 << 30
MAX_SIGNING_BLOCK = 8 << 20
MAX_MANIFEST = 16 << 20
CHUNK = 1 << 20
V2_ID = 0x7109871A
ALGORITHMS = {
    0x0101: ("sha256", "rsa-pss"),
    0x0102: ("sha512", "rsa-pss"),
    0x0103: ("sha256", "rsa-pkcs1"),
    0x0104: ("sha512", "rsa-pkcs1"),
    0x0201: ("sha256", "ecdsa"),
    0x0202: ("sha512", "ecdsa"),
    0x0301: ("sha256", "dsa"),
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


class Reader:
    def __init__(self, data, label):
        self.data, self.pos, self.label = data, 0, label

    def take(self, count):
        require(count >= 0 and self.pos + count <= len(self.data),
                f"{self.label}: truncated field")
        value = self.data[self.pos:self.pos + count]
        self.pos += count
        return value

    def u32(self):
        return struct.unpack("<I", self.take(4))[0]

    def lp(self):
        return self.take(self.u32())

    def end(self):
        require(self.pos == len(self.data), f"{self.label}: trailing bytes")


def sequence(data, label):
    reader = Reader(data, label)
    result = []
    while reader.pos < len(data):
        require(len(result) < 65536, f"{label}: excessive records")
        result.append(reader.lp())
    reader.end()
    return result


def algorithm_records(data, label):
    result = []
    for record in sequence(data, label):
        reader = Reader(record, label)
        algorithm, value = reader.u32(), reader.lp()
        reader.end()
        result.append((algorithm, value))
    require(len({item[0] for item in result}) == len(result),
            f"{label}: duplicate algorithm")
    return result


def zip_sections(data):
    require(22 <= len(data) <= MAX_APK, "APK size outside inspector bound")
    low = max(0, len(data) - 22 - 65535)
    cursor = len(data)
    eocd = None
    while cursor > low:
        candidate = data.rfind(b"PK\x05\x06", low, cursor)
        if candidate < 0:
            break
        if candidate + 22 <= len(data):
            comment = struct.unpack_from("<H", data, candidate + 20)[0]
            if candidate + 22 + comment == len(data):
                eocd = candidate
                break
        cursor = candidate
    require(eocd is not None, "No terminal ZIP EOCD")
    disk, cd_disk, disk_entries, entries, cd_size, cd_start = struct.unpack_from(
        "<HHHHII", data, eocd + 4)
    require(disk == 0 and cd_disk == 0 and disk_entries == entries,
            "Unsupported multi-disk ZIP")
    require(entries != 0xFFFF and cd_size != 0xFFFFFFFF and cd_start != 0xFFFFFFFF,
            "ZIP64 unsupported by this bounded inspector")
    require(data[max(0, eocd - 20):eocd - 16] != b"PK\x06\x07", "ZIP64 locator")
    require(cd_start + cd_size == eocd, "Central directory is not immediately before EOCD")
    require(cd_start >= 32 and data[cd_start - 16:cd_start] == b"APK Sig Block 42",
            "Missing APK signing block")
    block_size = struct.unpack_from("<Q", data, cd_start - 24)[0]
    require(24 <= block_size <= MAX_SIGNING_BLOCK, "Signing-block size outside bound")
    block_start = cd_start - block_size - 8
    require(block_start >= 0, "Signing block starts before APK")
    require(struct.unpack_from("<Q", data, block_start)[0] == block_size,
            "Signing-block size fields differ")
    pairs = {}
    cursor = block_start + 8
    end = cd_start - 24
    while cursor < end:
        require(cursor + 8 <= end, "Truncated signing pair length")
        length = struct.unpack_from("<Q", data, cursor)[0]
        cursor += 8
        require(length >= 4 and cursor + length <= end, "Invalid signing pair length")
        pair_id = struct.unpack_from("<I", data, cursor)[0]
        require(pair_id not in pairs, "Duplicate signing-block ID")
        pairs[pair_id] = data[cursor + 4:cursor + length]
        cursor += length
    require(cursor == end and V2_ID in pairs, "Missing or malformed v2 signing block")
    rewritten_eocd = bytearray(data[eocd:])
    struct.pack_into("<I", rewritten_eocd, 16, block_start)
    return block_start, cd_start, eocd, bytes(rewritten_eocd), pairs[V2_ID]


def content_digest(data, block_start, cd_start, eocd, rewritten_eocd, algorithm):
    # Chunk boundaries reset for each of the three protected sections.
    chunks = []
    for start, end in ((0, block_start), (cd_start, eocd)):
        for offset in range(start, end, CHUNK):
            length = min(CHUNK, end - offset)
            digest = hashlib.new(algorithm)
            digest.update(b"\xa5" + struct.pack("<I", length))
            digest.update(data[offset:offset + length])
            chunks.append(digest.digest())
    for offset in range(0, len(rewritten_eocd), CHUNK):
        part = rewritten_eocd[offset:offset + CHUNK]
        chunks.append(hashlib.new(algorithm, b"\xa5" + struct.pack("<I", len(part)) + part).digest())
    require(len(chunks) <= 0xFFFFFFFF, "Too many digest chunks")
    digest = hashlib.new(algorithm)
    digest.update(b"\x5a" + struct.pack("<I", len(chunks)))
    for chunk in chunks:
        digest.update(chunk)
    return digest.digest()


def verify_signature(public_key, signature, signed_data, algorithm):
    digest_name, signature_kind = ALGORITHMS[algorithm]
    digest = hashes.SHA256() if digest_name == "sha256" else hashes.SHA512()
    if signature_kind.startswith("rsa"):
        require(isinstance(public_key, rsa.RSAPublicKey), "Signature algorithm/key type mismatch")
        pad = (padding.PSS(mgf=padding.MGF1(digest), salt_length=digest.digest_size)
               if signature_kind == "rsa-pss" else padding.PKCS1v15())
        public_key.verify(signature, signed_data, pad, digest)
    elif signature_kind == "ecdsa":
        require(isinstance(public_key, ec.EllipticCurvePublicKey), "Signature algorithm/key type mismatch")
        public_key.verify(signature, signed_data, ec.ECDSA(digest))
    else:
        require(isinstance(public_key, dsa.DSAPublicKey), "Signature algorithm/key type mismatch")
        public_key.verify(signature, signed_data, digest)


def string_pool(chunk):
    kind, header_size, chunk_size = struct.unpack_from("<HHI", chunk)
    require(kind == 1 and 28 <= header_size <= chunk_size == len(chunk), "Invalid string pool")
    count, styles, flags, strings_start, styles_start = struct.unpack_from("<IIIII", chunk, 8)
    require(count <= 100000 and header_size + 4 * (count + styles) <= strings_start <= chunk_size,
            "Invalid string-pool offsets")
    end = styles_start if styles_start else chunk_size
    require(strings_start <= end <= chunk_size, "Invalid string-pool string region")
    result = []

    def length8(pos):
        require(pos < end, "Truncated UTF8 length")
        value = chunk[pos]
        if value & 0x80:
            require(pos + 1 < end, "Truncated UTF8 long length")
            return ((value & 0x7F) << 8) | chunk[pos + 1], pos + 2
        return value, pos + 1

    def length16(pos):
        require(pos + 2 <= end, "Truncated UTF16 length")
        value = struct.unpack_from("<H", chunk, pos)[0]
        if value & 0x8000:
            require(pos + 4 <= end, "Truncated UTF16 long length")
            return ((value & 0x7FFF) << 16) | struct.unpack_from("<H", chunk, pos + 2)[0], pos + 4
        return value, pos + 2

    for index in range(count):
        pos = strings_start + struct.unpack_from("<I", chunk, header_size + index * 4)[0]
        require(strings_start <= pos < end, "String offset outside pool")
        if flags & 0x100:
            utf16_length, pos = length8(pos)
            byte_length, pos = length8(pos)
            require(pos + byte_length < end and chunk[pos + byte_length] == 0, "Unterminated UTF8 string")
            text = chunk[pos:pos + byte_length].decode("utf-8")
            require(len(text.encode("utf-16-le")) // 2 == utf16_length, "UTF8 character length differs")
        else:
            characters, pos = length16(pos)
            byte_length = characters * 2
            require(pos + byte_length + 2 <= end and chunk[pos + byte_length:pos + byte_length + 2] == b"\0\0",
                    "Unterminated UTF16 string")
            text = chunk[pos:pos + byte_length].decode("utf-16-le")
        result.append(text)
    return result


def manifest_package(data):
    require(8 <= len(data) <= MAX_MANIFEST, "Manifest size outside inspector bound")
    kind, header_size, total_size = struct.unpack_from("<HHI", data)
    require(kind == 3 and header_size == 8 and total_size == len(data), "Expected complete binary XML manifest")
    strings, packages, root_seen = None, [], False
    pos = header_size

    def get(index):
        require(strings is not None and 0 <= index < len(strings), "Manifest string index outside pool")
        return strings[index]

    while pos < len(data):
        require(pos + 8 <= len(data), "Truncated binary XML chunk")
        chunk_type, header, size = struct.unpack_from("<HHI", data, pos)
        require(8 <= header <= size and pos + size <= len(data), "Invalid binary XML chunk")
        chunk = data[pos:pos + size]
        if chunk_type == 1:
            require(strings is None, "Duplicate manifest string pool")
            strings = string_pool(chunk)
        elif chunk_type == 0x0102:
            require(header >= 16 and header + 20 <= size, "Truncated start-element chunk")
            ns, name, attribute_start, attribute_size, attribute_count = struct.unpack_from("<IIHHH", chunk, header)
            element = get(name)
            is_root = not root_seen
            if is_root:
                require(element == "manifest", "First manifest element has wrong name")
                root_seen = True
            require(attribute_size >= 20 and attribute_start >= 20,
                    "Invalid manifest attribute layout")
            start = header + attribute_start
            require(start + attribute_size * attribute_count <= size, "Attributes extend past chunk")
            for index in range(attribute_count):
                offset = start + index * attribute_size
                attr_ns, attr_name, raw, typed_size, reserved, value_type, value = struct.unpack_from("<IIIHBBI", chunk, offset)
                require(typed_size == 8 and reserved == 0, "Invalid manifest typed value")
                if is_root and get(attr_name) == "package":
                    require(attr_ns == 0xFFFFFFFF, "Package attribute unexpectedly namespaced")
                    require(value_type == 3, "Package attribute is not a string")
                    typed_text = get(value)
                    if raw != 0xFFFFFFFF:
                        require(get(raw) == typed_text, "Raw and typed package values differ")
                    packages.append(typed_text)
        pos += size
    require(pos == len(data) and root_seen and len(packages) == 1, "Expected exactly one root package attribute")
    require(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+", packages[0]) is not None,
            "Unexpected package identifier")
    return packages[0]


def bind_receipt(result, text):
    require(re.search(r"^Verifies\s*$", text, re.M), "Archived signature receipt did not verify")
    require("Verified using v2 scheme (APK Signature Scheme v2): true" in text,
            "Archived receipt does not claim APK v2 verification")
    counts = re.findall(r"^Number of signers:\s*(\d+)\s*$", text, re.M)
    require(len(counts) == 1 and int(counts[0]) == len(result["v2_signers"]), "Archived signer count differs")
    for index, signer in enumerate(result["v2_signers"], 1):
        for field, label in (("certificate_sha256", "certificate"), ("public_key_sha256", "public key")):
            values = re.findall(rf"^Signer #{index} {label} SHA-256 digest:\s*([0-9a-fA-F]{{64}})\s*$", text, re.M)
            require(len(values) == 1 and values[0].lower() == signer[field], f"Own archived signer #{index} {label} differs")
    result["own_receipt_binding"] = "PASS: each extracted certificate and public key equals its own archived receipt"


def inspect(path, signature_receipt=None, expected_package=None):
    path = Path(path)
    require(path.is_file() and path.stat().st_size <= MAX_APK, "APK missing or oversized")
    with path.open("rb") as stream, mmap.mmap(stream.fileno(), 0, access=mmap.ACCESS_READ) as data:
        block_start, cd_start, eocd, rewritten_eocd, v2 = zip_sections(data)
        outer = Reader(v2, "v2 block")
        signers = sequence(outer.lp(), "signers")
        outer.end()
        require(0 < len(signers) <= 16, "Unsupported signer count")
        digest_cache, checked = {}, []
        for index, encoded_signer in enumerate(signers, 1):
            signer_reader = Reader(encoded_signer, f"signer{index}")
            signed_data, encoded_signatures, public_bytes = signer_reader.lp(), signer_reader.lp(), signer_reader.lp()
            signer_reader.end()
            signatures = algorithm_records(encoded_signatures, "signatures")
            require(bool(signatures), "No signatures")
            public_key = serialization.load_der_public_key(public_bytes)
            supported = [record for record in signatures if record[0] in ALGORITHMS]
            require(bool(supported), "No supported APK v2 signature algorithm")
            # Verify every supported signature, stricter than selecting only one.
            for algorithm, signature in supported:
                verify_signature(public_key, signature, signed_data, algorithm)
            signed_reader = Reader(signed_data, "signed data")
            digests = algorithm_records(signed_reader.lp(), "digests")
            certificates = sequence(signed_reader.lp(), "certificates")
            attributes = sequence(signed_reader.lp(), "attributes")
            # AOSP apksig V2SchemeSigner emits a fourth, empty LP element.
            # The untouched full signed_data (including this field) has already
            # passed cryptographic signature verification above. Accept only
            # the older three-field form or that exact four-byte empty field.
            # https://android.googlesource.com/platform/tools/apksig/+/6be64b9/src/main/java/com/android/apksig/internal/apk/v2/V2SchemeSigner.java
            signed_data_tail = signed_reader.take(len(signed_reader.data) - signed_reader.pos)
            require(signed_data_tail in (b"", b"\0\0\0\0"),
                    "Unsupported signed-data trailing field")
            signed_reader.end()
            require([x[0] for x in signatures] == [x[0] for x in digests], "Signature and digest algorithm lists differ")
            require(bool(certificates), "Signer has no certificate")
            parsed_certs = [x509.load_der_x509_certificate(cert) for cert in certificates]
            require(parsed_certs[0].public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo) == public_bytes,
                    "First signer certificate public key differs from signature public key")
            attribute_ids = []
            for attribute in attributes:
                require(len(attribute) >= 4, "Truncated signer attribute")
                attribute_ids.append(struct.unpack_from("<I", attribute)[0])
            require(len(set(attribute_ids)) == len(attribute_ids), "Duplicate signer attribute")
            verified_algorithms = []
            digest_map = dict(digests)
            for algorithm, _ in supported:
                hash_name = ALGORITHMS[algorithm][0]
                if hash_name not in digest_cache:
                    digest_cache[hash_name] = content_digest(data, block_start, cd_start, eocd, rewritten_eocd, hash_name)
                require(digest_map[algorithm] == digest_cache[hash_name], "APK whole-content chunked digest differs")
                verified_algorithms.append({"algorithm": hex(algorithm), "signature_verified": True,
                                            "chunked_digest_verified": True, "content_digest": digest_cache[hash_name].hex()})
            checked.append({"certificate_sha256": hashlib.sha256(certificates[0]).hexdigest(),
                            "certificate_chain_sha256": [hashlib.sha256(c).hexdigest() for c in certificates],
                            "public_key_sha256": hashlib.sha256(public_bytes).hexdigest(),
                            "algorithms": verified_algorithms, "attribute_ids": [hex(x) for x in attribute_ids],
                            "signed_data_tail_hex": signed_data_tail.hex(),
                            "signed_data_tail_form": "apksig-empty-fourth-field" if signed_data_tail else "three-field",
                            "ignored_unknown_algorithms": [hex(a) for a, _ in signatures if a not in ALGORITHMS]})
        result = {"file": str(path.resolve()), "size": len(data), "sha256": hashlib.sha256(data).hexdigest(),
                  "signing_block_start": block_start, "central_directory_start": cd_start,
                  "eocd_start": eocd, "v2_signers": checked}
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)), "Duplicate APK ZIP entry")
        require(names.count("AndroidManifest.xml") == 1, "Expected one binary AndroidManifest.xml")
        require(archive.getinfo("AndroidManifest.xml").file_size <= MAX_MANIFEST, "Oversized manifest")
        result["package"] = manifest_package(archive.read("AndroidManifest.xml"))
    if expected_package is not None:
        require(result["package"] == expected_package, "Binary package differs from expected package")
    if signature_receipt is not None:
        bind_receipt(result, Path(signature_receipt).read_text(encoding="utf-8"))
    result["scope"] = "APK v2 cryptographic signatures, protected-content digests and binary package; no certificate trust, v1/v3/v4 or installability claim"
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk")
    parser.add_argument("--signature-receipt")
    parser.add_argument("--expected-package")
    args = parser.parse_args()
    try:
        print(json.dumps(inspect(args.apk, args.signature_receipt, args.expected_package), indent=2))
    except Exception as exc:
        print(json.dumps({"verified": False, "error_type": type(exc).__name__, "error": str(exc)}, indent=2))
        raise SystemExit(1)


if __name__ == "__main__":
    main()
