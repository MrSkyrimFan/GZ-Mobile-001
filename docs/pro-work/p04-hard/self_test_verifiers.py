#!/usr/bin/env python3
"""Synthetic evidence-tool checks only; never application/runtime qualification."""
from datetime import datetime, timezone
import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import zipfile

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.x509.oid import NameOID

import verify_apks
import verify_receipts


def lp(data):
    return struct.pack("<I", len(data)) + data


def binary_manifest(package, utf8=True):
    strings = ["manifest", "package", package]
    pool, offsets = b"", []
    for text in strings:
        offsets.append(len(pool))
        if utf8:
            encoded = text.encode()
            assert len(encoded) < 128 and len(text) < 128
            pool += bytes((len(text), len(encoded))) + encoded + b"\0"
        else:
            pool += struct.pack("<H", len(text)) + text.encode("utf-16-le") + b"\0\0"
    pool += b"\0" * (-len(pool) % 4)
    string_start = 28 + 4 * len(strings)
    pool_chunk = (struct.pack("<HHIIIIII", 1, 28, string_start + len(pool), len(strings), 0,
                              0x100 if utf8 else 0, string_start, 0)
                  + b"".join(struct.pack("<I", value) for value in offsets) + pool)
    node = struct.pack("<HHIII", 0x102, 16, 56, 1, 0xFFFFFFFF)
    ext = struct.pack("<IIHHHHHH", 0xFFFFFFFF, 0, 20, 20, 1, 0, 0, 0)
    attribute = struct.pack("<IIIHBBI", 0xFFFFFFFF, 1, 2, 8, 0, 3, 2)
    end = struct.pack("<HHIIIII", 0x103, 16, 24, 1, 0xFFFFFFFF, 0xFFFFFFFF, 0)
    rest = pool_chunk + node + ext + attribute + end
    return struct.pack("<HHI", 3, 8, 8 + len(rest)) + rest


def signed_synthetic_apk(key, certificate, utf8=True, duplicate=False, mismatched_ids=False, signed_tail=b""):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_STORED) as archive:
        archive.writestr("AndroidManifest.xml", binary_manifest("example.synthetic.test", utf8))
        archive.writestr("classes.dex", b"synthetic-only; not Android dex\n" + b"A" * 1100000)
    unsigned = buf.getvalue()
    end = unsigned.rfind(b"PK\x05\x06")
    central = struct.unpack_from("<I", unsigned, end + 16)[0]
    parts = [unsigned[:central], unsigned[central:end], unsigned[end:]]
    leaves = []
    for section in parts:
        for start in range(0, len(section), 1048576):
            piece = section[start:start + 1048576]
            leaves.append(hashlib.sha256(b"\xa5" + struct.pack("<I", len(piece)) + piece).digest())
    digest = hashlib.sha256(b"\x5a" + struct.pack("<I", len(leaves)) + b"".join(leaves)).digest()
    public = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    cert_der = certificate.public_bytes(serialization.Encoding.DER)
    signed_data = lp(lp(struct.pack("<I", 0x0103) + lp(digest))) + lp(lp(cert_der)) + lp(b"") + signed_tail
    algorithm = 0x0104 if mismatched_ids else 0x0103
    signature = key.sign(signed_data, padding.PKCS1v15(), hashes.SHA512() if mismatched_ids else hashes.SHA256())
    signatures = lp(struct.pack("<I", algorithm) + lp(signature))
    signer = lp(signed_data) + lp(signatures) + lp(public)
    value = lp(lp(signer))
    pair = struct.pack("<Q", len(value) + 4) + struct.pack("<I", 0x7109871A) + value
    pairs = pair + pair if duplicate else pair
    size = len(pairs) + 24
    block = struct.pack("<Q", size) + pairs + struct.pack("<Q", size) + b"APK Sig Block 42"
    rewritten_end = bytearray(unsigned[end:])
    struct.pack_into("<I", rewritten_end, 16, central + len(block))
    apk = unsigned[:central] + block + unsigned[central:end] + bytes(rewritten_end)
    receipt = ("Verifies\nVerified using v2 scheme (APK Signature Scheme v2): true\nNumber of signers: 1\n"
               + "Signer #1 certificate SHA-256 digest: " + hashlib.sha256(cert_der).hexdigest() + "\n"
               + "Signer #1 public key SHA-256 digest: " + hashlib.sha256(public).hexdigest() + "\n")
    return apk, receipt


def expect_reject(label, operation, results):
    try:
        operation()
    except Exception as exc:
        results.append({"case": label, "rejected": True, "type": type(exc).__name__})
    else:
        raise AssertionError("Accepted adversarial synthetic case: " + label)


def zip_write(path, mapping):
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, text in mapping.items():
            archive.writestr(name, text)


def receipt_fixture(api="29", failed=False):
    selectors = ["example.Tests#first", "example.Tests#second"]
    csv = ",".join(selectors) + "\n"
    pins = {"pilot-checkout.txt": "c" * 40 + "\n", "application-tree.txt": "d" * 40 + "\n",
            "precheck-methods.csv": csv, "apks.sha256": "a" * 64 + "  app.apk\n" + "b" * 64 + "  test.apk\n",
            "app-signature.txt": "synthetic signature receipt\n", "test-signature.txt": "synthetic signature receipt\n"}
    raw = "GZ_SHARD_INSTRUMENTATION_START\n" if api == "35" else ""
    for index, selector in enumerate(selectors):
        class_name, method = selector.split("#")
        fields = f"INSTRUMENTATION_STATUS: class={class_name}\nINSTRUMENTATION_STATUS: test={method}\n"
        raw += fields + "INSTRUMENTATION_STATUS_CODE: 1\n" + fields
        if failed and index == 1:
            raw += "INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: expected 1 match but found 0\n    at example.Tests.second(Tests.kt:2)\nINSTRUMENTATION_STATUS_CODE: -2\n"
        else:
            raw += "INSTRUMENTATION_STATUS_CODE: 0\n"
    raw += "INSTRUMENTATION_RESULT: stream=\n\nTime: 1.234\n\n"
    raw += "FAILURES!!!\nTests run: 2, Failures: 1\n" if failed else "OK (2 tests)\n"
    raw += "\nINSTRUMENTATION_CODE: -1\n"
    if api == "35":
        raw += "GZ_SHARD_INSTRUMENTATION_EXIT=0\n"
    failure_tag = '<failure message="expected 1 match but found 0" />' if failed else ""
    xml = ('<testsuite tests="2" failures="' + ("1" if failed else "0") + '" errors="0" skipped="0">'
           '<testcase classname="example.Tests" name="first" />'
           '<testcase classname="example.Tests" name="second">' + failure_tag + '</testcase></testsuite>')
    package = "example.synthetic.test"
    receipts = {"checkout.txt": pins["pilot-checkout.txt"], "application-tree.txt": pins["application-tree.txt"],
                "methods.csv": csv, "api-level.txt": api + "\n", "heap.txt": ("256m" if api == "29" else "192m") + "\n",
                "apks.sha256": pins["apks.sha256"], "app-signature.txt": pins["app-signature.txt"],
                "test-signature.txt": pins["test-signature.txt"], "app-install.txt": "Performing Streamed Install\nSuccess\n",
                "test-install.txt": "Performing Streamed Install\nSuccess\n", "ordinary.exit-code.txt": "0\n",
                "ordinary.capture-exit-code.txt": "0\n", "ordinary.guest-exit-proof.txt": "0\n",
                "runner-status.txt": "ordinary=0\nrecovery=not-requested\n", "ordinary.instrumentation.txt": raw,
                "ordinary/TEST.xml": xml, "packages.txt": package + "\n" + package + ".test\n" + package + ".test/androidx.test.runner.AndroidJUnitRunner\n",
                "preinstall-package-absence.txt": package + ": absent\n" + package + ".test: absent\n"}
    if api == "35":
        receipts["guest-terminal.txt"] = "0\n"
    return selectors, pins, receipts


def main():
    results = []
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Synthetic verifier self-test")])
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(1234).not_valid_before(datetime(2025, 1, 1, tzinfo=timezone.utc))
            .not_valid_after(datetime(2030, 1, 1, tzinfo=timezone.utc)).sign(key, hashes.SHA256()))
    with tempfile.TemporaryDirectory(prefix="gz-verifier-synthetic-") as folder:
        base = Path(folder)
        apk_path, receipt_path = base / "synthetic.apk", base / "signature.txt"
        apk, receipt = signed_synthetic_apk(key, cert)
        apk_path.write_bytes(apk)
        receipt_path.write_text(receipt)
        proof = verify_apks.inspect(apk_path, receipt_path, "example.synthetic.test")
        assert proof["v2_signers"][0]["algorithms"][0]["signature_verified"]
        assert proof["v2_signers"][0]["algorithms"][0]["chunked_digest_verified"]
        assert proof["v2_signers"][0]["signed_data_tail_hex"] == ""
        results.append({"case": "valid RSA256 multichunk ZIP and UTF8 manifest with own receipt", "passed": True})
        padded, _ = signed_synthetic_apk(key, cert, signed_tail=lp(b""))
        apk_path.write_bytes(padded)
        proof = verify_apks.inspect(apk_path, receipt_path, "example.synthetic.test")
        assert proof["v2_signers"][0]["signed_data_tail_hex"] == "00000000"
        assert proof["v2_signers"][0]["signed_data_tail_form"] == "apksig-empty-fourth-field"
        results.append({"case": "AOSP apksig signed empty fourth field", "passed": True})
        changed_tail = bytearray(padded)
        cert_der = cert.public_bytes(serialization.Encoding.DER)
        tail_start = padded.find(cert_der) + len(cert_der) + 4
        assert changed_tail[tail_start:tail_start + 4] == b"\0" * 4
        changed_tail[tail_start] = 1
        apk_path.write_bytes(changed_tail)
        expect_reject("changed signed fourth field without resigning", lambda: verify_apks.inspect(apk_path), results)
        for label, tail in (("truncated fourth field", b"\0" * 3),
                            ("nonempty signed fourth field", lp(b"X")),
                            ("additional empty fifth field", lp(b"") + lp(b"")),
                            ("bytes after empty fourth field", lp(b"") + b"X")):
            malformed, _ = signed_synthetic_apk(key, cert, signed_tail=tail)
            apk_path.write_bytes(malformed)
            expect_reject(label, lambda: verify_apks.inspect(apk_path), results)
        apk_path.write_bytes(apk)
        expect_reject("wrong expected binary package", lambda: verify_apks.inspect(apk_path, expected_package="wrong.package"), results)
        receipt_path.write_text(receipt.replace(hashlib.sha256(cert.public_bytes(serialization.Encoding.DER)).hexdigest(), "0" * 64))
        expect_reject("wrong own archived certificate", lambda: verify_apks.inspect(apk_path, receipt_path), results)
        receipt_path.write_text(receipt)
        changed = bytearray(apk)
        changed[1000] ^= 1
        apk_path.write_bytes(changed)
        expect_reject("protected content tamper", lambda: verify_apks.inspect(apk_path), results)
        changed = bytearray(apk)
        cert_at = apk.find(cert.public_bytes(serialization.Encoding.DER))
        changed[cert_at + 10] ^= 1
        apk_path.write_bytes(changed)
        expect_reject("signed certificate bytes tamper", lambda: verify_apks.inspect(apk_path), results)
        apk_path.write_bytes(apk + b"trailing")
        expect_reject("trailing bytes beyond EOCD", lambda: verify_apks.inspect(apk_path), results)
        duplicated, _ = signed_synthetic_apk(key, cert, duplicate=True)
        apk_path.write_bytes(duplicated)
        expect_reject("duplicate v2 ID", lambda: verify_apks.inspect(apk_path), results)
        mismatch, _ = signed_synthetic_apk(key, cert, mismatched_ids=True)
        apk_path.write_bytes(mismatch)
        expect_reject("signed digest versus signature algorithm ID mismatch", lambda: verify_apks.inspect(apk_path), results)
        utf16, _ = signed_synthetic_apk(key, cert, utf8=False)
        apk_path.write_bytes(utf16)
        assert verify_apks.inspect(apk_path)["package"] == "example.synthetic.test"
        results.append({"case": "UTF16 binary manifest", "passed": True})
        input_zip, output_zip = base / "inputs.zip", base / "receipts.zip"
        for api in ("29", "35"):
            selectors, pins, records = receipt_fixture(api)
            zip_write(input_zip, pins)
            zip_write(output_zip, records)
            proof = verify_receipts.inspect(output_zip, input_zip, api, "c" * 40, "d" * 40, selectors, "example.synthetic.test")
            assert proof["passed"], proof["issues"]
            results.append({"case": "exact synthetic API" + api + " raw/JUnit/pins/exits", "passed": True})
        selectors, pins, records = receipt_fixture("29", failed=True)
        zip_write(input_zip, pins)
        zip_write(output_zip, records)
        proof = verify_receipts.inspect(output_zip, input_zip, "29")
        assert not proof["passed"] and proof["raw_success_completions"] == {"example.Tests#first": 1}
        assert len(proof["raw_non_success_events"]) == 1 and proof["junit"]["failures"] == 1
        assert "found 0" in proof["raw_non_success_events"][0]["stack"]
        results.append({"case": "failure preserves passing method and actual failure stack", "passed": True})
        selectors, pins, records = receipt_fixture("35")
        del records["guest-terminal.txt"]
        zip_write(input_zip, pins)
        zip_write(output_zip, records)
        proof = verify_receipts.inspect(output_zip, input_zip, "35")
        assert not proof["passed"] and any("terminal" in issue for issue in proof["issues"])
        results.append({"case": "missing API35 terminal refuses success", "passed": True})
        selectors, pins, records = receipt_fixture("29")
        records["ordinary.instrumentation.txt"] = records["ordinary.instrumentation.txt"].replace(
            "INSTRUMENTATION_STATUS_CODE: 1", "INSTRUMENTATION_STATUS_CODE: 0", 1)
        zip_write(input_zip, pins)
        zip_write(output_zip, records)
        proof = verify_receipts.inspect(output_zip, input_zip, "29")
        assert not proof["passed"] and any("Raw starts" in issue for issue in proof["issues"])
        results.append({"case": "missing start/duplicate completion refuses success", "passed": True})
    print(json.dumps({"synthetic_tool_checks_only": True, "cases": results, "all_passed": True}, indent=2))


if __name__ == "__main__":
    main()
