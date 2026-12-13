# P04 B — completed interval record

**Terminal status:** P04 B is integrated in #407; its approved engineering disposition is canonical through #408 and current actual #411. This is the detailed P04 historical record. Any active-checkpoint language below is superseded by the [completed and stopped interval handoff](../p06-close/INTERVAL_HANDOFF.md). No P04 run, source edit or integration action remains active.

## Current decision

P04 B is qualified on both signed Android tiers and integrated in [PR407](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/407). Sol completed Standard and the verified integration; root independently bound actual main, merge parents, exact tree and all qualified leaves. The PR head is fixed at `d10867d7b5506ff5312a9cb61ab607b7a5bcff7e`, tree `38ec8d1873ca4999362716fe445326a7c651d11a`, sole parent actual406 `110d31bf3dca4eab080b952bc4489c405cc6ebd1`. Actual merge: `b154494155115c36a86c1b9f9d5b53f516f11109`, tree `38ec8d1873ca4999362716fe445326a7c651d11a`, ordered parents `110d31bf3dca4eab080b952bc4489c405cc6ebd1` / `d10867d7b5506ff5312a9cb61ab607b7a5bcff7e`. Sol receipt7678427360 attributes Standard49150110704; root did not read Sol CI. No Pro integration action remains.

The active interval started with Lance's explicit resume through Astra7677852184, delivered18:31:04.576UTC December13,2026. Intake cutoff20:15UTC or earlier owner stop. P03 is closed. The follow-on P05 assignment7678186090 is complete as a source/requirement/evidence reconciliation and accepted by Astra7678413552. No concrete gap was found; disposition7678392153 recommends qualifying the existing linked/refined-mask engineering row for its declared owners, retaining all limits. No P05 edit, run or reservation was created. Astra7678413552 assigned P06 next in this active interval; Pro acknowledged7678428190. It now has a separately claimed test-only correction, exact2/2 signed per-tier proof and READY7678847486; see ../p06-close/INTERVAL_HANDOFF.md. The map and exact source applicability are in ../p05-close/REVIEW.md and SOURCE.json.

This is an active checkpoint, not a stopped-turn notice. The final stop section will supersede it when the interval ends.

## Source and exact application scope

Signed application `060fb1b39b665fb41152206cccf6bbdd8cb81107`, tree `ce794923b086e6c0a297dbf399e53826f3919daf`, sole parent actual404 `3c77e4c62f037dbe9f2cee6f8f88716407722b77`.

Only these three Pro application/test files are included in407:

|Path|Qualified blob|
|---|---|
|app/src/main/java/com/greenezone/gzphotoeditor/editor/ProImageSize.kt|7ca217fd2ab33fd227758ef4822eb8b52b048005|
|app/src/androidTest/java/com/greenezone/gzphotoeditor/editor/ProCanvasExtentTest.kt|2b4446d416ccf70e55a76c184aaaad180b498855|
|app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProAdvancedTransformTest.kt|ed7aea77b922c52cbc0a98050f68a1cfbd103582|

The original B model and guard are byte-exact. Mounted source differs from original B only by the saved `androidx.compose.ui.semantics.getOrNull` import at1a4f598380ee608612519e7b25740753224be7c5. Removing that import recreates the original mounted blob. No assertions were weakened.

Independent source review and root binding cover incoming405 and406. Actual405's eight leaves affect Regular Batch and canonical evidence; actual406's three leaves affect one Collage method and canonical evidence. Relevant B dependencies and all three preimages remain unchanged. Complete APK/test inventory identity differs; signed proof remains credited to its actual source.

Full prepared/base trees are untruncated1119-entry trees, exactly three feature differences. Prior preparationc63905374e293df7317120ddc159fda4496bda03 remains preserved on `gpt/pro-hard-ready`; final submission uses `gpt/pro-hard-final`.

## Check and signed evidence

Check `07c5ea5f1e4c45bee3e4587c1a466e4c9c6cc14f`, tree `0fb65dee85c00a3de34a4bda8f3d312f8e3edb36`, branch `gpt/check-hard-resume`, sole parent qualified application. Seven check-only leaves are excluded from407. The original five-method CSV and six runner blobs are unchanged; wrapper differences are only branch and application/tree pins.

[Run49147862595](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49147862595), attempt1, success. It was published once at18:36:21UTC. First discovery18:36:22 was unindexed; next18:39:37 bound exactly one run. Root remained its sole CI/input/receipt reader. Last status request18:46:02UTC; watch closed18:46:24UTC. Do not poll this completed run again.

JVM unit task, app assembly, instrumentation assembly and signing passed. Build job151187651683's full2396-line log is preserved in BUILD_RESUME.log. API29 job151189480765 and API35 job151189480788 succeeded.

|Tier|Methods|JUnit|Exits|
|---|---|---|---|
|Android10/API29|5 exact raw starts and successful completions|5passed;0errors/failures/skips|host/capture/guest0|
|Android15/API35|5 exact raw starts and successful completions|5passed;0errors/failures/skips|host/capture/guest0; durable terminal exact0\\n|

The five methods are:

1. AndroidProAdvancedTransformTest#imageSizeMenuDownsamplesHardInvertedMasksFromA4096Canvas
2. ProCanvasExtentTest#hardInvertedRootReductionRequiresNativeExteriorAndARealDecodeReduction
3. ProCanvasExtentTest#featheredRootReductionRequiresNativeCoverageAndARealDecodeReduction
4. ProCanvasExtentTest#invertedFeatheredRootReductionRequiresNativeExteriorAndARealDecodeReduction
5. ProCanvasExtentTest#imageSizeAvailabilityFindsSourceAwareInverseReductionAtTheCap

|Artifact|ID|Size bytes|SHA256|
|---|---|---|---|
|Signed input|16690657411|212115598|b77bb0e3cc4c29a93dd9cf53630882b9fdbc97ccd03d2462ede7be44abc0e251|
|API29|16690548508|389259|b6ff4c7ab2d4f64e4316e82c57835d276e53c63c345f7ea57c958f0c64c1d0ca|
|API35|16690458220|1349112|b87b96a79acfdd08707f0eb7279624f3544b902a0393ba6d2906393afa82b24d|

App APK SHA256 `95b8cc14e7a69bd0df904aef9b58e18d7bfcd3d59f9415bdfde249271343d3d9`.
Test APK SHA256 `c6d925126fb82ce7f51bbaf9bc46d79855dd47975800b7b1c21fd4f6e645e5ec`.

Own archived certificate `d27a9d592aa895f649bb4091d5ea2bbb4e2de2c3be9bddd448638a35c2529093`; public key `e81aac46707f182ae38bbc0edb11831eaa5ccb3be052f07039a797ef3f547636`. Actual binary packages are com.greenezone.gzphotoeditor.phonetest.v29 and its .test package.

Root independently checked published archive size/hash, ZIPCRC/unique entries, source/tree/selector pins, APK hashes/packages, full APKv2RSA signatures and protected-content digests, and each certificate/public key against its own archived signature receipt. Both tiers bind those same hashes and fresh-install/package receipts. Installed /data/app bytes were not independently pulled.

Raw invocation durations35.974s/48.237s are test invocation times, not application performance claims. The complete critical raw/JUnit/exit records and archive file hashes are in API29_RESUME.json/API35_RESUME.json; full input proof is INPUTS_RESUME.json.

## Observed behavior and retained limits

The bounded admission supports one eligible ordinary root photo with a hard inverted Rectangle or Ellipse. It requires strict source-sample reduction, whole-photo-cell exterior witnesses on both actual output grids, native clipping and rounded bitmap opacity, plus all existing source/anchor/axis alignment/Normal blend/precision/graph/resource/ratio bounds.

At most four corner cells per grid and two one-pixel buffers are used; source-aware menu search remains bounded and permits at most one additional full native admission. No positive-hard or Feather helper changed.

Mounted authored4096/source256 routes for both shapes use the actual capped output grid, then selected128² with actual125²decode. Independent direct native clipOutPath/paint opacity128 checks distinguish visible, concealed, shape-specific and outside-photo samples; exact final PNG and original bytes are retained. Cancel and stale Apply refuse mutation. Successful resize makes one history entry, Undo/Redo work, saved names reopen after a blank remount, and Invert remains independently editable/undoable.

The native guard also measures250²→125²decode and low-byte native opacity, rounded-zero refusal, enclosed/invisible coverage despite real reduction, unchanged decode floor and conservative fractional-cell refusal. Inherited three guard methods retain separate unsupported cases.

Opaque-source whole-cell witnesses do not inspect arbitrary encoded source alpha. Conservative fractional coverage refusals remain refusals. Unsupported effects/precision/graphs and budget limits remain. Authored4096 does not mean a physical4096 raster; the output grid follows existing budget limits.

## Original failures preserved

Original49072482184 attempt1: applicationc2ecb02fdc2df565e089ecf84db0d28241806dee/tree3f3b76a607b9506f283a8e59fdb09dcfdb55bac3, checkc4d8fdfb73f8f693f878a92c2835067a7534e664/tree7284805d48bac465833c23bf6709e589017da17b. Missing getOrNull import failed instrumentation compilation after JVM/app assembly. No signed archive, zero Android starts, all five selectors unreached. Runner Reason/match count were ungenerated. FIRST_BUILD.log and FAILURE.json retain exact evidence; original comment7666912729 and previous owner halt remain historical.

New private verifier failure7678097747 occurred before input PASS. Inspectorf84a0161... rejected an authenticated empty fourth signed-data field as trailing bytes. Both exact tails were00000000. Root confirmed full signatures and matching protected digests before correction. The corrected tool accepts only the original three-field or exact empty-fourth-field form; all signature/digest/certificate/package checks remain.20 synthetic cases include tamper, nonempty, truncated and extra-tail refusals. Reinspection of the same immutable archive passed. No source/APK change or CI retry followed this local tool failure.

VERIFY_FAILURE.json, original verifier source in private history, corrected sources and self-tests preserve both states. This is separate from the original app-build failure.

## Wider original P04 disposition

Independent original-outcome review, retained extent/transform/zero-layer/process/reduction/enlargement/capped-menu evidence and the new B scope support qualifying the existing wider P04 engineering row after exact integration. Astra approved this bounded canonical disposition in7678186090. Sol integrated the approved P04/P05 engineering dispositions in actual4089a1f5da250b517de99b0a3caffa5c0e713bd03de. DISPOSITION.md contains the original requirement map; no additional mandatory variant was established.

Physical capacity, true peak memory, sustained cadence, device/provider/OEM evidence, finalQ01 and owner acceptance remain separate. The 12-layer/4096 limits and handset hold remain.

## Prior evidence and role separation

Retain separate397 original49061567148 passes plus fringe failure, corrected49063323763 guard and399 menu49065880021. Those are six distinct methods/API across three inputs, not one six-test run. Preserve earlier389/392 and wrong-prior-signer verification failure. Correct392 actual receipt pointer is7664786490;7664701170 remains the historical opening. Preserve381 split nine-plus-one proof and original failure when using the P05 map.

P03 brush-cache49070476841 and actual403/404 closure remain complete; no replay.

Source, check wrapper and private notes remain separate. Root/helper application access used GitHub only, no local application clone/mirror. Local files contain private artifacts/verifiers only. Sol owns all shared/canonical writes, Standard and merges; Lance owns acceptance.

## Integration handoff and next safe action

READY7678167301 → slot acknowledgment7678191971 → actual406clearance7678270859 → opened407receipt7678302724.

Final pre-open request18:57:28UTC covered the full1171-comment board with overlap18:56:11Z through18:57:17Z, last7678287405, comparing IDs/update times/bodies. OpenPR list was empty; main/head matched. The R12 successor hold in7678287405 was explicitly preserved and does not apply to407.

Sol completed Standard and actual407 merge in7678427360. Root independently verified exact source identity, parents, tree and qualified leaves; ACTUAL_407.json retains the binding. No duplicate Sol CI read occurred. Existing source/check refs remain fixed.

P05 read-only map is complete in7678392153 and accepted in7678413552; Sol integrated both approved canonical dispositions in actual4089a1f5da250b517de99b0a3caffa5c0e713bd03de. The original268 split passes/failures and381 nine-plus-one receipts remain separate. All three helpers are completed and stopped. No new product work is implied without a concrete finding and exact claim. Stop immediately for any project halt; at cutoff finish the current handoff, stop all helpers/monitoring and return the final reply without autonomous restart.

## Current P06 follow-on

Astra7678413552 and ProACK7678428190 authorized the original requirement review. Claim7678527492 corrects two source-confirmed obsolete hierarchy refusal controls only. Exact signed49152203787 attempt1 verifies2/2 per API and READY7678847486 requests the next free slot after409. Existing production and retained Reset proof are reused with scoped applicability. The current full state is in ../p06-close/INTERVAL_HANDOFF.md and STATE.json. P06 has no new production changes and no repeat prior suite. The same20:15UTC cutoff remains.
