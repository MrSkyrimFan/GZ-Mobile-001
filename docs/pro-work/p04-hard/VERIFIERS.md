# Private P04 evidence inspectors

These tools replace missing transient inspectors. They are newly written tools,
not byte-identical restorations of the earlier inspector hashes. They do not
read CI, download files, or contain repository/application source.

## Environment

Python 3 and `cryptography` are installed. Java is present. `apksigner` is not on
PATH and ANDROID_HOME/ANDROID_SDK_ROOT are unset. No SDK was installed.

## APK v2 inspector

```sh
python3 verify_apks.py app.apk --signature-receipt app-signature.txt --expected-package com.greenezone.gzphotoeditor.phonetest.v29
python3 verify_apks.py test.apk --signature-receipt test-signature.txt --expected-package com.greenezone.gzphotoeditor.phonetest.v29.test
```

Python API: `inspect(apk_path, signature_receipt_path=None, expected_package=None)`.
Returns JSON-compatible data and raises on failed verification. The CLI prints
failure JSON and exits 1 on a failed check.

The tool implements the official APK Signature Scheme v2 format and protected
content digest described at:
https://source.android.com/docs/security/features/apksigning/v2

It verifies terminal EOCD and central-directory boundaries, matching signing
block sizes, unambiguous v2 block, all supported signer signatures, the signed
signature/digest algorithm ordering, section-relative 1 MiB chunk digests and
the EOCD offset substitution. It checks the first certificate's public key
against the signing public key. The binary AndroidManifest package is read
from UTF8 or UTF16 string pools and the root package typed value.

When an own archived signature receipt is supplied, signer count, certificate
SHA256 and public-key SHA256 must match that APK's receipt. Root must separately
require the application and instrumentation signers to match each other and
bind all APK/ZIP hashes to published artifact metadata and exact source pins.

The tool supports RSA PKCS1/PSS SHA256/SHA512, ECDSA SHA256/SHA512 and DSA SHA256.
Every supported signature is verified; unknown signature algorithm records may
be ignored only when a known algorithm is verified, and all signed algorithm
lists still must match. Additional signed attributes are preserved by identity;
their optional higher-scheme semantics are not implemented.

Limits: APK <=1 GiB, signing block <=8 MiB, manifest <=16 MiB, at most16 signers,
no ZIP64 or multi-disk ZIP. It does not establish certificate trust, v1/v3/v4
verification, Android installability, DEX correctness or application behavior.
Synthetic tests exercised the actual expected RSA PKCS1 SHA256 algorithm; other
implemented algorithms have not received synthetic coverage in this task.

## Android receipt inspector

```sh
python3 verify_receipts.py api29.zip inputs.zip 29 --expected-check CHECK_SHA --expected-tree APP_TREE --selectors-file expected-methods.csv --expected-package com.greenezone.gzphotoeditor.phonetest.v29
python3 verify_receipts.py api35.zip inputs.zip 35 --expected-check CHECK_SHA --expected-tree APP_TREE --selectors-file expected-methods.csv --expected-package com.greenezone.gzphotoeditor.phonetest.v29
```

Python API:
`inspect(receipt_path, input_path, api, expected_check=None, expected_tree=None, expected_selectors=None, expected_package=None)`.

`expected_selectors` is a list in CSV order. The optional selector file is one
comma-separated line. The returned object includes `passed`, all `issues`, raw
starts/successful completions, non-success events with failure stacks, result
fields, exact JUnit counts and cases, exits, critical file contents and hashes.
An application/fixture failure does not erase its passing method evidence.
The CLI prints the full result and exits 1 when `passed` is false.

It checks receipt ZIP CRC/unique names, exact own-input source/selector and
signature-receipt binding, signed APK byte-hash identities, selected API/heap,
package/runner identities and preinstall absence when a package is supplied,
explicit install success, exact raw starts/completions, JUnit outcomes and
host/capture/guest exits. API35 also requires the durable guest terminal and
raw durable start/exit markers. This contract intentionally rejects skipped,
duplicated, missing, unrequested or failing methods.

Root still owns verification of the published input/receipt artifact hashes,
input ZIP CRC/size/entries and APK cryptography. Receipt inspection itself does
not repeat APK cryptography or assume previous input certificates.

## Validation performed

`python3 self_test_verifiers.py` passed14 synthetic tool cases. Its temporary
RSA key, self-signed certificate, ZIP, binary manifests and receipt archives are
generated locally and deleted. They are not installable app evidence.

Cases: valid RSA256 multi-chunk signature/digest with own receipt; wrong package;
wrong own archived certificate; protected content tamper; signed certificate
tamper; trailing bytes; duplicate v2 ID; signature/digest algorithm-list mismatch;
UTF16 manifest; exact API29 receipt; exact API35 receipt; failed method retaining
its earlier pass and stack; missing API35 terminal; missing start/duplicate end.
All three Python files also passed `py_compile`.

SHA256:

- verify_apks.py: `f84a0161c38fc881d4a7b8dcd9486c870ac54c5b031df1fafad3b695d797a596`
- verify_receipts.py: `29e27f9ce8c87ed083a55964ec8c945ef37cbc6c4f03f3e7699de25833e5ec1f`
- self_test_verifiers.py: `bf4154f2ccafead81c221b73b2c2929519778f160f2ef6be5fc840f312302d86`

No CI/status/artifact reads, application-source writes, dispatches or GitHub
mutations occurred in this helper task. Root owns persistence into private notes
and all actual signed-input and run evidence.


## Observed real-input parser failure and bounded correction

On run49147862595 input16690657411, original verify_apks SHAf84a0161c38fc881d4a7b8dcd9486c870ac54c5b031df1fafad3b695d797a596 stopped with signed data: trailing bytes. Root preserved failure in #251/7678097747 before correction. Published ZIP digest/size matched. Root alone inspected both APKs: signedData808bytes, fields44/748/0, remaining exactly00000000. Both full-signed-data RSA0x103 signatures and independently computed protected-content digests verified before parsing the tail. No source/APK or CI input changed.

Primary AOSP signer https://android.googlesource.com/platform/tools/apksig/+/6be64b9/src/main/java/com/android/apksig/internal/apk/v2/V2SchemeSigner.java (blob06da96cf2060bd7ca34ff0095cb6d3daf7b23ef4) encodes a fourth empty LP byte array. Matching V2SchemeVerifier.java authenticates all signedData bytes before reading the semantic fields without requiring exhaustion. Root fetched both primary sources. The corrected private parser accepts only no tail or exact00000000, records it, and preserves the full signature, digest, certificate/publickey, own-receipt and package checks. It rejects arbitrary other tail data.

Current verify_apks.py SHA25660eb0b9fb7356bf9f36850ab9a86f1c4e1e487c483ad59c43b9d9860ce69aac6; self_test_verifiers.py89e591943d0756882fac2a2324b72c16ea8105bcb9ebeba0cea6886bee20b3de; verify_receipts.py unchanged29e27f9ce8c87ed083a55964ec8c945ef37cbc6c4f03f3e7699de25833e5ec1f.20synthetic cases passed, retaining original14 plus actual fourth-empty-field shape, signature-covered tail tamper, truncated/nonempty/fifthfield/extra byte refusal. This establishes tooling only; root owns actual input results. Original code and failure remain in history; no Android retry.

Root verify_inputs.py SHA2560b654100753259ed13c16b3105fac1d603380c1b703a8631ac93f486c885381a independently reviewed by p04_verifiers: exact published ZIP hash/size/8entries/CRC, pins/CSV, extracted APK hashes, own receipts/packages and current signer equality. Root externally binds artifact metadata to run/attempt and check/application Git ancestry.
