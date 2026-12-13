# Independent APK verifier correction

Recorded before correction in #251/7681621225.

First local verification failed at VERIFY_APK.py signed_parts length assertion. All prior archive/source checks passed. Both exact downloaded APKs had signed-data fields with lengths [44, 748, 0, 0]. The original script assumed exactly three fields. No input-signature pass was claimed at that point.

AOSP V2SchemeSigner.generateSignerBlock writes four fields: encoded digests, encoded certificates, additional attributes, and an empty trailing field. Source: https://android.googlesource.com/platform/tools/apksig/+/master/src/main/java/com/android/apksig/internal/apk/v2/V2SchemeSigner.java . The prose format is https://source.android.com/docs/security/features/apksigning/v2 . Only the actual documented trailing-empty shape was added. The entire original signed-data bytes remain covered by signature verification; no section is truncated or rewritten. Signature/digest ID equality, computed protected-content digest, certificate/SPKI, and this input's archived signer checks remain intact.

Corrected local verification of the SAME retained ZIP completed exit0. input-49171464573.json records exact hashes, source stamps, selectors, both cryptographic passes and package identities. No workflow rerun or new APK bytes. VERIFY_APK_ORIGINAL.py preserves the first script; VERIFY_APK.py is the corrected script.
