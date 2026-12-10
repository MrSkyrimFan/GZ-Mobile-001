# P09 inverted Rectangle Feather — corrected signed inputs verified

**Status: CORRECTED_SIGNED_INPUTS_VERIFIED_ANDROID_PENDING. Not READY for integration.**

## Source identity and current base

- Actual scoped application: `79bc20e2993a71987411e9a6b2a923bf7bc7875f`
- Scoped app tree: `9535cf5ed3343bb6598ba5d93abe2b2f3bc7da9c`
- Check: `15ff67a437e72cecd61cf7c591b8f3cb01dd6459`
- [Scoped run48673554936](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48673554936), push attempt1, four invertedFeather methods only
- Prepared current-base head: `0af92137e31f1991fec9f4e6d179a716dfd78f33`
- Prepared tree: `1e015b879f4b6e22952acd04d4b81931bdd90123`
- Actual #340 main: `9cb9fe90412ce617bab15aa7cd8b9aee8c9e9dc2`, tree `8d5cea25e52034db7c5994334dcdca6f4e3a2db3`

Root and independent whole-tree review confirmed the prepared head contains exactly the two Pro blobs beyond actual main. The only changes beyond scoped app79bc are the five reviewed #340 paths. Actual merge tree/ordered parents match the reviewed #340 head. See PREPARED.json and INCOMING_STICKER.json. This does not change the signed runtime identity.

## Current build and inputs

JVM, app/test assembly and signing passed: 72 tasks,6m37s, exact check15ff. Root verified artifact16468449100 (211,069,983 bytes; CRC and GitHub digest exact), actual APK hashes and paired single v2 signer. See CONFIG.json, INPUTS.json and STATE.json. Android result verification remains pending.

## Retained first batch and carried positives

Run48670534872 remains failed: four positive Feather passes and four new inversion failures per API. All failures were the incorrect idle Selected=false assertion at line2113 after physical Invert off and the exact document/history commit. XML errors=1 is retained as a separate success-summary diagnostic.

The correction changes only that assertion plus its comment to require absence of Selected, matching unchanged DockChip. Reversing the patch reconstructs the first test blob exactly. Root and independent review plus exact test-APK API inspection passed. No pixels/tolerances, production code, ownership, storage or memory changed in the correction.

Carry the four positive `feather*` method passes at **appc322 / checkF0b5 / run48670534872**. Original config, signed inputs, raw outcomes, correction and selector analysis are saved as FIRST_* and CORRECTION.json. Unaffected hard-mask and #338/#334/#332/#328 evidence remain separately attributed.

Assignment7603248020 and evidence-reuse instruction7603236919 apply. Sol owns serial Standard/integration. Handset APK held.
