# P09 inverted Rectangle Feather donor — READY handoff

Status: **READY for Sol's serial Standard and integration.** Root and independent raw receipt audits passed; Standard and actual merge remain pending.

## Exact integration candidate

- Feature branch: `gpt/pro-inv-feather`
- Prepared head: `0af92137e31f1991fec9f4e6d179a716dfd78f33`
- Prepared tree: `1e015b879f4b6e22952acd04d4b81931bdd90123`
- Actual current main: `9cb9fe90412ce617bab15aa7cd8b9aee8c9e9dc2`
- Main tree: `8d5cea25e52034db7c5994334dcdca6f4e3a2db3`
- Prepared ordered parents: scoped app `79bc20e2993a71987411e9a6b2a923bf7bc7875f`, actual main `9cb9fe90412ce617bab15aa7cd8b9aee8c9e9dc2`.

Exactly two Pro files differ from actual main:

| Path | Qualified blob |
| --- | --- |
| app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt | 31f570db14a2e8a468d37e472d96b8c7861955bf |
| app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt | 9c496ba9d1e0dcc7d50ae764412086e640224db2 |

The prepared candidate preserves the scoped Pro blobs. Its only differences from signed app 79bc are #340's three reviewed Sticker paths and two evidence documents. Root and independent full-tree review checked all 1,056 leaves, actual #340 tree, ordered parents and both differences. PREPARED.json and INCOMING_STICKER.json preserve the review. No CI or private-note files enter the feature PR.

## New inverted cases: actual signed source and results

[Scoped run48673554936](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48673554936), push attempt1:

- Actual signed app: `79bc20e2993a71987411e9a6b2a923bf7bc7875f`
- App tree: `9535cf5ed3343bb6598ba5d93abe2b2f3bc7da9c`
- Check: `15ff67a437e72cecd61cf7c591b8f3cb01dd6459`
- Check tree: `bfb3088be19e2a8ba61b2642f0ccf60206928645`
- Methods: invertedFeatherCloneBelow, invertedFeatherCloneVisible, invertedFeatherHealBelow, invertedFeatherHealVisible.

| Tier | New methods | Raw aggregate time | Heap |
| --- | --- | --- | --- |
| Android 10 / API 29 | 4/4; zero failures/errors/skips |117.575s|256m|
| Android 15 / API 35 |4/4; zero failures/errors/skips |155.254s|192m|

Build: exact source/selector preflight, JVM tests, both APK assemblies and signing passed; 72 tasks in 6m37s. Actual input archive/APK hashes, single matching v2 signer, exact selector inventory, fresh installation, raw starts/completions, JUnit inventory and guest/capture completion proofs are verified. API 35 durable terminal is exactly `0\n`. No per-method timing is inferred from the raw aggregate.

Artifacts:
- Inputs 16468449100: 211,069,983 bytes; SHA-256 `f9bfebac77212808e78dd016e79ffb6ebfbba20a085cee0fc9fb81b0987d9700`
- API 29 artifact 16469482321: 431,684 bytes; SHA-256 `827d4c85fbbcd4d8cef4fe730fe438ff3e0a010fb9daaf124a49824252bfa6df`
- API 35 artifact 16467918718: 1,592,161 bytes; SHA-256 `5275996289c459b761598c9e8aee86b5269f98fa8fd08323c405f87351eb91bc`

App SHA-256: `d89a607b284635c5014caab20b31d28b3acca2fe0e1b33008864addd65f118db`  
Test SHA-256: `bc51f9e23966053285f91e5e0c38bde7095652b4481b32e1cbc42cb691b6157a`  
Signer: `98db83052f505dc4a160b343ad63adea32777700975902aef47f6da485637785`.

See CONFIG.json, INPUTS.json, RECEIPTS.json, INDEPENDENT.json and EVIDENCE.json.

## Carried positive cases and retained failed first batch

The four positive methods featherCloneBelow, featherCloneVisible, featherHealBelow and featherHealVisible each passed on both APIs in [48670534872](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48670534872), at signed app`c32265a19184344d821f5b532138065dc0eb2ade`, tree`0529247739026960431d44af3f8a4651f523214f`, check`f0b5dd37fca8ed4882fe0d006cb435e5b32c92a4`.

That original batch remains FAILED: its four new inverted methods reached an incorrect idle-chip assertion at line2113. The physical Invert action and exact expected document/history commit had passed; the subsequent new-method tail had not run. XML errors=1 is retained separately as the missing-success-summary diagnostic.

DockChip writes Selected=true only while active and omits the key when idle. The correction changes only one assertion and its explanatory comment to require absence of Selected, matching that existing contract. API availability was independently verified in the original signed test APK. Reversing the correction reconstructs the original test blob byte for byte.

Positive helper/shared fixture inputs, production code, build inputs and assets did not change. The four new inverted methods were the only retry selectors. Their later passing tail now covers the full requested workflow. FIRST_CONFIG.json, FIRST_INPUTS.json, FIRST_FAILURE.json, FIRST_INPUTS_INDEPENDENT.json, CORRECTION.json and SEMANTICS.patch retain the original evidence. **Do not call this an 8/8 passing batch at 79bc:** it is four newly qualified cases plus four carried cases per API, from two distinct signed runs.

## Behavior and limits

An inverted positive-Feather Rectangle donor inside a participating isolated Pro Group can now contribute to Clone/Heal Current and below or Visible sampling. Only the inversion admission guard changes. The unrotated donor/anchor, null precision, in-Group placement, unmasked repair target, source-custody checks, opaque capture and existing capacities remain.

The mounted 64×64 fixture uses the actual Invert control, independent known-color and constrained-alpha witnesses for reversed soft-edge direction and sampling-mode distinction, exact complete stored repair/donor arrays, decoded PNG, Undo/Redo and named reopen before a fresh action. Clone preserves same-point refusal and uses a distinct replacement point; Heal rearms and leaves the first repair intact.

**Rendered evidence is 64×64. Scratch-capacity checks are metadata-only admission checks:** 1,024²×3×4=12,582,912bytes admitted;1,700²×3×4=34,680,000bytes refused by the unchanged 33,554,432-byte limit. They are not large-image rendering or peak-memory measurements. Other limits are unchanged. No whole-P09, handset, full-regression or owner-acceptance claim is made.

## Coordination and next gate

Assignment7603248020, evidence-reuse correction7603236919 and interaction-preflight instruction7604344866 are acknowledged. Future new/modified mounted interactions must trace gesture, exact model change and the actual settled UI property within the existing pre-dispatch review. Reuse DockChip idle semantics and the proven same-point refusal/distinct-point Clone contract; no extra run for that instruction.

Keep #338 (scope48662957247/Standard48666069620/merge322f8a8), #334 (scope48645894002/Standard48649383312/mergedbd98f0), #332 (scope48637538041/Standard48641964237/merge19f1ec1), and #328 (scope48460211222/Standard48464272380/mergea23f648) as separate completed receipts. Unaffected hard-mask controls carry their 4/4 per-tier results from48662957247.

Sol owns the serial Standard gate and sole integration. Verify the actual final Standard checkout/tree/parents and actual merge. Any incoming source after 9cb9fe9 needs an applicability/current-base review. R09 source 69b0ff4 has a conditional source review only in INCOMING_R09.json; it is not part of this prepared head. Handset APK hold remains.

## Standard gate progress

[PR #341](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/341) is open on the exact prepared head. Sol acknowledged priority in #251 comment7604482941. [Standard48676293918](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48676293918), pull_request attempt1, is running. Expected synthetic checkout `c859f63c308abfb229ceeba39250e2a10d4c7dcd` has tree `1e015b879f4b6e22952acd04d4b81931bdd90123` and ordered parents [main9cb9fe9, head0af9213]. Raw build checkout verification and actual merge remain pending. The two Standard emulator jobs are skipped; scoped runtime credit remains the two evidence groups above.
