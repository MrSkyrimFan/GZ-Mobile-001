# G01 first-frame admission review

This is a scoped engineering evidence record. Issue #251 and the canonical ledger retain coordination authority.

## Pinned candidate

- Base: #317 `0d542b78b8655abbb25c3b75ea77829345fe8f73`, tree `644a1c67af3ef12fd160f9fecd13bdba8db1ef06`.
- Reviewed production and fixture: `d683377228c682d001fcb0efe118088e2db684fb`.
- Final application: `e70c2d1ffae25c8ab5c543af5e8fee6fb6517966`, tree `8d0e3b83a4299d930d68ca510a5114236d79d05b`.
- The sole final delta is the reviewed fixture improvement: an acquired reader counts as closed only after its delegate's `close()` returns. Root verified the final full tree and read back the exact fixture.
- All 25 existing departure-test bodies compare byte-for-byte unchanged. Six methods are added. No original media asset is changed.

## Independent source verdict

`/root/g01_source_review`: CLEAR with the completed-close witness; no additional production or fixture blockers. This was a source review, not a compilation or Android verdict.

The review traced the new UI-only admission helper, both picker controllers, paused preview, default reader options, source guards, departure custody tokens, paused-reader cancellation, public history checkpoints, and screenshot geometry. It confirmed:

1. Ordinary-video metadata and the first scheduled picture are read before `departure.complete` can retire the dirty owner. The probe bitmap is recycled, the reader closes, and cancellation is checked before return.
2. Cancellation after a native frame read returns recycles that late bitmap and closes its reader; it does not enter the alternate route. The existing decoder mutex prevents the prior preview and admission from holding readers simultaneously.
3. Admission and the initial paused preview use the same immutable composition-local reader policy and eligibility condition. Retriever failure may use the existing codec reader. Existing codec-to-retriever fallback and its failure latch remain.
4. Shared decoder, HDR/wide-gamut guards, qualified animated-GIF metadata/compressed-data admission, and existing playback options remain unchanged.
5. Fixtures use real public picker, Save, Back/Cancel and Undo/Redo controls. Both prior-route variants hold named baselines, dirty branches and existing redo. The six-revision history traversal preserves complete checkpoints, identities, saved associations, names and exact source bytes.
6. Successful import checks probe cleanup at adoption, the actual first scheduled timestamp, an actual image node, and nine displayed pixels against the decoded 32×24 picture using the same fit geometry.
7. Failed acquisition and failed frame reads are exercised separately for both readers, followed by real codec-only admission and display. Cancellation releases a real held picture only after UI cancellation and proves no fallback/adoption.
8. Teardown releases held reads, detaches the composition and waits for every tracked acquired reader's completed close.

## Finite run

[Run 48446956633](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48446956633) binds the exact application to check `4d489acef6063ac44bcaa1098578f6e6c32f4273` and wrapper `b6821d9e75b1ac615e1ac122983b45a95e496fa8`. The wrapper changes only its five binding lines from the established reference, with six frozen runners, JVM/build/signing, RAW provisioning, and API29/API35 heap and raw-receipt gates.

Ten selected methods per tier comprise six new mounted methods and four existing controls: stale picker ownership, valid animated-GIF admission/reopen, ordinary play/pause/seek, and edited reverse/Look/speed preview. Exact selectors and every blob pin are in STATE.json. The first attempt passed: API29 10/10 in 97.007 seconds and API35 10/10 in 114.153 seconds, with zero failures, errors or skips. Root verified the downloaded ZIP digests/CRC, actual APK bytes against manifests, matching single v2 signer, installed pair identity, exact source/selector/heap stamps, ten raw starts and completions per tier, and every launcher/capture/guest exit plus API35 terminal proof. The JVM task executed successfully; the build completed in 6m30 with all 72 tasks executed. Detailed receipts are in RECEIPTS.json.

Sol retains integration and merge. The handset APK remains held, with physical HDR and the broader owner/device/integrated gates separate.

## Current-base review

Sol merged #318 and #319 while the scoped run was active. Verified main is `5048f00a0aca33c1aaff3194a8a6b7349cc375b6`, tree `80cfd1f05ef2d1313fdad5b3c703ae9bc86b8cef`. Feature `f5f51335e550dce17d36c42a0fb221164c553d71`, tree `f828e78a35ae570ef8031bad805e101340551edb`, has the qualified application and this main as its ordered parents.

Independent follow-up review is CLEAR. Complete nontruncated tree/mode/type comparison confirms the feature is current main plus exactly the same five G01 blobs; all other 1,051 leaves retain main unchanged. The final completed-close fixture delta, five wrapper binding lines, ten selectors and six frozen runner blobs/modes were independently verified.

The ten later main changes concern Regular Catalog PNG16 EXIF, Focus Stack and their tests/canonical docs. The potentially shared PrecisionPng16 change adds EXIF packet admission/read while retaining pixel decoding and ordinary SDR admission. Selected GIF PNG8 photos use the unchanged GifPhotoSource → ImagePipeline → ImageDecoder route; video controls use the unchanged ordinary H.264 asset and reader paths. No selected G01 input is invalidated. Source review supports reusing the passing scoped receipts rather than repeating them solely for these two merges.

The Android APKs remain attributed to `e70c2d1ffae25c8ab5c543af5e8fee6fb6517966`; this review does not claim an instrumented APK built from the current-base head. Standard is still required before Sol's merge.

## Standard and merge receipt

Standard `48449337087` passed checkout `ced576b5d0d550ce1bb3f38fc6af4468b9fee2fe`, with executed JVM tests, app/test compilation and v2 signature verification (4m29; 72 tasks executed). Sol merged #320 at `ccafc6513b63b2f0c24bea91301aaf7ac4b6edf6`. Root independently verified the expected parents, exact tree `f828e78a35ae570ef8031bad805e101340551edb`, and matching live main. The scoped Android APK identities remain attributed to their original immutable source. No unchanged Android rerun was needed.
