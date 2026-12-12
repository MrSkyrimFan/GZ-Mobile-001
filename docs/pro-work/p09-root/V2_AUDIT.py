#!/usr/bin/env python3
"""Independently audit actual APK v2 signed-data and receipt identity.

Usage: python V2_AUDIT.py <artifact-directory> <CONFIG.json>
Requires inputs.zip and the generic verifier's INPUTS.json in that directory.
Emits JSON on stdout; does not download, execute APKs, or modify any file.

Format reference: https://source.android.com/docs/security/features/apksigning/v2
This is deliberately NOT a complete replacement for apksigner: APK chunked
content-digest validity remains the CI apksigner evidence. This audit verifies
the actual embedded signature(s) over signed-data and exact artifact linkage.
"""
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
import zipfile

from cryptography import x509
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import dsa, ec, padding, rsa


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def file_sha256(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


class Fields:
    def __init__(self, data, label):
        self.data, self.position, self.label = data, 0, label

    def take(self, length):
        require(0 <= length <= len(self.data) - self.position,
                "Truncated " + self.label)
        start = self.position
        self.position += length
        return self.data[start:self.position]

    def u32(self):
        return struct.unpack("<I", self.take(4))[0]

    def lp(self):
        return self.take(self.u32())

    def done(self):
        require(self.position == len(self.data), "Trailing bytes in " + self.label)


def sequence(data, label):
    cursor = Fields(data, label)
    result = []
    while cursor.position < len(data):
        result.append(cursor.lp())
    cursor.done()
    return result


def algorithm_records(data, label):
    records = []
    for raw in sequence(data, label):
        record = Fields(raw, label + " record")
        algorithm, value = record.u32(), record.lp()
        record.done()
        records.append((algorithm, value))
    ids = [algorithm for algorithm, _ in records]
    require(records and len(ids) == len(set(ids)), "Empty or duplicate " + label)
    return records


ALGORITHMS = {
    0x0101: ("RSA-PSS-SHA256", "rsa-pss", hashes.SHA256),
    0x0102: ("RSA-PSS-SHA512", "rsa-pss", hashes.SHA512),
    0x0103: ("RSA-PKCS1-SHA256", "rsa-pkcs1", hashes.SHA256),
    0x0104: ("RSA-PKCS1-SHA512", "rsa-pkcs1", hashes.SHA512),
    0x0201: ("ECDSA-SHA256", "ecdsa", hashes.SHA256),
    0x0202: ("ECDSA-SHA512", "ecdsa", hashes.SHA512),
    0x0301: ("DSA-SHA256", "dsa", hashes.SHA256),
}


def verify_signature(public_key, algorithm, signature, signed_data):
    require(algorithm in ALGORITHMS, "Unsupported audit signature algorithm " + hex(algorithm))
    name, family, hash_type = ALGORITHMS[algorithm]
    digest = hash_type()
    try:
        if family.startswith("rsa"):
            require(isinstance(public_key, rsa.RSAPublicKey), "RSA algorithm with non-RSA key")
            scheme = (padding.PSS(mgf=padding.MGF1(hash_type()), salt_length=digest.digest_size)
                      if family == "rsa-pss" else padding.PKCS1v15())
            public_key.verify(signature, signed_data, scheme, digest)
        elif family == "ecdsa":
            require(isinstance(public_key, ec.EllipticCurvePublicKey), "ECDSA algorithm with wrong key")
            public_key.verify(signature, signed_data, ec.ECDSA(digest))
        else:
            require(isinstance(public_key, dsa.DSAPublicKey), "DSA algorithm with wrong key")
            public_key.verify(signature, signed_data, digest)
    except InvalidSignature as exc:
        raise AssertionError("Invalid actual APK signed-data signature: " + name) from exc
    return name, digest.digest_size


def v2_block(apk):
    # EOCD has a fixed 22-byte part followed by at most 65535 comment bytes.
    lower = max(0, len(apk) - 22 - 65535)
    end = len(apk)
    while True:
        offset = apk.rfind(b"PK\x05\x06", lower, end)
        require(offset >= 0, "No structurally complete ZIP EOCD")
        if offset + 22 <= len(apk):
            comment = struct.unpack_from("<H", apk, offset + 20)[0]
            if offset + 22 + comment == len(apk):
                break
        end = offset
    disk, cd_disk, disk_entries, entries, cd_size, cd_offset = struct.unpack_from("<HHHHII", apk, offset + 4)
    require(disk == cd_disk == 0 and disk_entries == entries, "Spanned ZIP is outside this audit")
    require(entries != 0xffff and cd_size != 0xffffffff and cd_offset != 0xffffffff,
            "ZIP64 is outside this audit")
    require(cd_offset + cd_size == offset, "Central directory does not directly precede EOCD")
    require(cd_offset >= 32 and apk[cd_offset - 16:cd_offset] == b"APK Sig Block 42",
            "Missing APK signing block footer")
    size = struct.unpack_from("<Q", apk, cd_offset - 24)[0]
    require(24 <= size <= cd_offset - 8, "Invalid APK signing block size")
    start = cd_offset - size - 8
    require(struct.unpack_from("<Q", apk, start)[0] == size, "APK signing block sizes differ")
    require(entries > 0 and apk[cd_offset:cd_offset + 4] == b"PK\x01\x02", "Missing APK central directory")
    position, boundary, found, ids = start + 8, cd_offset - 24, [], []
    while position < boundary:
        require(position + 8 <= boundary, "Truncated signing block pair length")
        length = struct.unpack_from("<Q", apk, position)[0]
        position += 8
        require(4 <= length <= boundary - position, "Invalid signing block pair size")
        identity = struct.unpack_from("<I", apk, position)[0]
        ids.append(f"0x{identity:08x}")
        if identity == 0x7109871a:
            found.append(apk[position + 4:position + length])
        position += length
    require(position == boundary and len(found) == 1, "Expected exactly one complete APK v2 block")
    return found[0], {"start": start, "bytes": size + 8, "centralDirectory": cd_offset,
                      "eocd": offset, "blockIds": ids}


def audit_apk(apk):
    block, layout = v2_block(apk)
    outer = Fields(block, "v2 container")
    signer_records = sequence(outer.lp(), "v2 signers")
    outer.done()
    require(len(signer_records) == 1, "Expected the CI pair's single v2 signer")
    signer = Fields(signer_records[0], "v2 signer")
    signed_data, signatures_blob, public_key_der = signer.lp(), signer.lp(), signer.lp()
    signer.done()
    signatures = algorithm_records(signatures_blob, "v2 signatures")
    public_key = serialization.load_der_public_key(public_key_der)
    verified = []
    digest_sizes = {}
    for algorithm, signature in signatures:
        name, length = verify_signature(public_key, algorithm, signature, signed_data)
        verified.append({"id": f"0x{algorithm:04x}", "name": name, "signedDataSignature": "PASS"})
        digest_sizes[algorithm] = length
    data = Fields(signed_data, "authenticated signed-data")
    digests_blob, certificates_blob, attributes_blob = data.lp(), data.lp(), data.lp()
    # AOSP apksig V2SchemeSigner also emits one final empty length-prefixed
    # element (b22ac09e7818f1d1bbd7cbf33620cdd9828329aa, lines 265-277).
    # Verify signatures over all original bytes above, then accept only that
    # exact four-byte zero field; never discard unspecified trailing data.
    trailing_empty_bytes = len(signed_data) - data.position
    require(trailing_empty_bytes in (0, 4), "Unexpected authenticated signed-data tail size")
    if trailing_empty_bytes:
        require(data.lp() == b"", "Nonempty authenticated signed-data tail")
    data.done()
    digests = algorithm_records(digests_blob, "authenticated content digests")
    require([item[0] for item in digests] == [item[0] for item in signatures],
            "Ordered signature/digest algorithm IDs differ")
    for algorithm, digest in digests:
        require(len(digest) == digest_sizes[algorithm], "Unexpected signed content-digest length")
    certificates = sequence(certificates_blob, "authenticated certificates")
    require(len(certificates) == 1, "Expected the CI pair's single embedded certificate")
    certificate = x509.load_der_x509_certificate(certificates[0])
    certificate_spki = certificate.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    require(certificate_spki == public_key_der, "Certificate SPKI differs from signed-data verifier key")
    attributes = []
    for raw in sequence(attributes_blob, "authenticated additional attributes"):
        attribute = Fields(raw, "authenticated attribute")
        identity = attribute.u32()
        attributes.append({"id": f"0x{identity:08x}", "valueBytes": len(raw) - 4})
    family = ("RSA" if isinstance(public_key, rsa.RSAPublicKey) else
              "EC" if isinstance(public_key, ec.EllipticCurvePublicKey) else "DSA")
    return {"sha256": sha256(apk), "bytes": len(apk), "signingBlock": layout,
            "signerCount": 1, "certificateCount": 1,
            "certificateSha256": sha256(certificates[0]), "spkiSha256": sha256(public_key_der),
            "publicKeyAlgorithm": family, "publicKeyBits": public_key.key_size,
            "signedDataSha256": sha256(signed_data), "signedDataBytes": len(signed_data),
            "authenticatedTrailingEmptyFieldBytes": trailing_empty_bytes, "algorithms": verified,
            "authenticatedDigestBytes": {f"0x{k:04x}": len(v) for k, v in digests},
            "authenticatedAttributes": attributes,
            "contentDigestEvidence": "CI apksigner; chunked APK content digest not independently recomputed"}


def report_binding(text, audit, label):
    require(re.search(r"^Verifies\s*$", text, re.M), label + ": CI did not report Verifies")
    require("Verified using v2 scheme (APK Signature Scheme v2): true" in text,
            label + ": CI did not verify v2")
    require(re.search(r"^Number of signers: 1\s*$", text, re.M), label + ": CI signer count differs")
    certs = re.findall(r"^Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})\s*$", text, re.M)
    require(certs == [audit["certificateSha256"]], label + ": embedded certificate differs from CI")
    optional = {
        "public key SHA-256 digest": audit["spkiSha256"],
        "key algorithm": audit["publicKeyAlgorithm"],
        r"key size \(bits\)": str(audit["publicKeyBits"]),
    }
    checked = ["certificateSha256", "singleSigner", "verifiedV2"]
    for field, expected in optional.items():
        values = re.findall(r"^Signer #1 " + field + r": (.+?)\s*$", text, re.M)
        if values:
            require(values == [expected], label + ": CI " + field + " differs")
            checked.append(field)
    return checked


def run(folder, config_path):
    config = json.loads(config_path.read_text())
    inputs = json.loads((folder / "INPUTS.json").read_text())
    for key in ("run", "application", "applicationTree", "check", "selectors"):
        require(inputs[key] == config[key], "INPUTS/config identity differs: " + key)
    require(config["selectors"] and len(config["selectors"]) == len(set(config["selectors"])),
            "Empty or duplicate configured selectors")
    expected = config["artifacts"]["inputs"]
    require(inputs["archive"]["id"] == expected["id"], "Input artifact ID differs")
    if expected.get("workflow_run"):
        require(expected["workflow_run"]["id"] == config["run"] and
                expected["workflow_run"]["head_sha"] == config["check"], "Artifact workflow association differs")
    path = folder / "inputs.zip"
    size, digest = path.stat().st_size, file_sha256(path)
    require(size == expected["size_in_bytes"] == inputs["archive"]["bytes"], "Archive byte size differs")
    require(digest == inputs["archive"]["sha256"], "Archive differs from verified INPUTS")
    if expected.get("digest"):
        require(digest == expected["digest"].removeprefix("sha256:"), "GitHub archive digest differs")
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)), "Duplicate ZIP members")
        require(archive.testzip() is None, "Input ZIP CRC failure")
        require(archive.read("pilot-checkout.txt").decode().strip() == config["check"], "Actual check stamp differs")
        require(archive.read("application-tree.txt").decode().strip() == config["applicationTree"], "Actual tree stamp differs")
        require(archive.read("precheck-methods.csv").decode().strip().split(",") == config["selectors"], "Actual selectors differ")
        manifest = {}
        for line in archive.read("apks.sha256").decode().splitlines():
            match = re.fullmatch(r"([0-9a-f]{64})\s+[*]?(.+)", line.strip())
            require(match is not None, "Malformed APK manifest")
            name = Path(match.group(2)).name
            require(name not in manifest, "Duplicate APK manifest entry")
            manifest[name] = match.group(1)
        require(set(manifest) == {"app.apk", "test.apk"}, "Unexpected APK manifest set")
        apks = {}
        for name, report in (("app.apk", "app-signature.txt"), ("test.apk", "test-signature.txt")):
            audit = audit_apk(archive.read(name))
            require(audit["sha256"] == manifest[name] == inputs["apks"][name]["sha256"], name + ": APK hash differs")
            require(audit["bytes"] == inputs["apks"][name]["bytes"], name + ": APK size differs")
            require(audit["certificateSha256"] == inputs["singleMatchingV2Signer"], name + ": INPUTS signer differs")
            audit["ciReportChecks"] = report_binding(archive.read(report).decode(), audit, name)
            apks[name] = audit
    for key in ("certificateSha256", "spkiSha256", "publicKeyAlgorithm", "publicKeyBits", "algorithms"):
        require(apks["app.apk"][key] == apks["test.apk"][key], "App/test signing contract differs: " + key)
    return {"verdict": "CLEAR", "run": config["run"], "application": config["application"],
            "applicationTree": config["applicationTree"], "check": config["check"],
            "selectorCount": len(config["selectors"]), "artifact": {"id": expected["id"], "bytes": size,
            "sha256": digest, "entries": len(names), "crc": "PASS", "githubDigestMatched": bool(expected.get("digest"))},
            "apks": apks, "signedDataSignatureEvidence": "Independently verified from each actual APK's v2 block",
            "contentDigestEvidence": "CI apksigner; full chunked APK content digest not independently recomputed",
            "specification": "https://source.android.com/docs/security/features/apksigning/v2"}


if __name__ == "__main__":
    require(len(sys.argv) == 3, "Use V2_AUDIT.py <artifact-directory> <CONFIG.json>")
    print(json.dumps(run(Path(sys.argv[1]), Path(sys.argv[2])), indent=2))
