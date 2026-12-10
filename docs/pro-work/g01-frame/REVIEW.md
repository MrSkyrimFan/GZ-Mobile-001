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

Ten selected methods per tier comprise six new mounted methods and four existing controls: stale picker ownership, valid animated-GIF admission/reopen, ordinary play/pause/seek, and edited reverse/Look/speed preview. Exact selectors and every blob pin are in STATE.json. The run was queued at this record's first checkpoint. No passing claim is made.

Sol retains integration and merge. The handset APK remains held, with physical HDR and the broader owner/device/integrated gates separate.
