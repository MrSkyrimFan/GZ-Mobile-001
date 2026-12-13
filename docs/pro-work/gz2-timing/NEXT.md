# Pro 2 — GIF legacy timing and source verification

## Active interval and coordination

Lance activated Pro 2 under Astra. Startup delivered 2026-12-13 21:57:42 UTC per #251 comment 7681199580; intake acknowledged at 21:58:48 in 7681181449. New intake closes 23:45 UTC on December 13, or an earlier hold. Sol alone integrates. No handset, Video, publication or parked P09 work. Use #251 for coordination and gpt/gz2-* refs.

Assignment: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7681154192
Rolling sweep: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7680235721

Intake main #415: 2a8a6317c589181b6f7c5df439e70291aa5ab0f0, tree c67771db9dbb9b821b67b110251e02e8b7f6b8d7.
Independently verified actual #416: eeb30c41f39138aa9f05cb0465ba3afbd8519ab5, tree 86f670b797b9bb2d562b3db2304f6d47526f59be. Updated AGENTS.md and docs/PARALLEL_HANDOFF.md read; the six #416 leaves are outside the frozen Pro 1 work.

Pro 1's source engineering closed at 22:14:38 UTC. Its 7681451640 explicitly released GifMakerScreen.kt blob 3915ae4e58b62d0cc6f2fd57b79ee833508fc3b7 to Pro 2. Pro 2 acknowledged/claimed the exact preimage in 7681498296. Pro 1's frozen 29 paths and its five-method evidence are not ours. No reads or retries of runs 49167632756 or 49170225349. Its reported remaining Pro export-selector failure in 7681490818 is NOT diagnosed here.

## Recovery/relink review, existing evidence retained

Source review found no confirmed wrong-frame/canceled-relink defect. GifMediaPicker keys registrations by operation ID. Selected-photo requests capture stable frame ID; post-IO adoption checks owner/revision and exact captured document reference. Cold recovery rebinds owner + locator + fingerprint, stages all missing originals privately and checks snapshot version before publication.

Existing source/tests, not newly executed evidence:
- AndroidGifDepartureContractTest#canceledReplacementPreservesEditsAndAnOldPickerCannotSatisfyTheNextRequest: late canceled picker responses, edits/history, distinct new request and originals.
- AndroidGifDepartureContractTest#verifiedPhotoRelinksOnlyExactBytesAndKeepsTheSavedSequence: distinct 230/470 ms frames, changed bytes, real preview refusal, exact replacement, history, named reopen, byte-identical output.
- AndroidGifProjectRecoveryTest cold multi-original methods: Cancel, incorrect second selection, named baseline, identity, holds and histories until every original verifies.
- AndroidGifProjectRecoveryTest#relinkingOnePhotoRestoresTheOrderedSequenceWithoutRedirectingItsIdenticalSibling remains Pro 1's current evidence, not duplicated.
- AndroidLinkedGifVideoWorkflowTest#linkedPhotosRestoreTypedOrderAndHoldsFromFilesSelectedInAnyOrder: distinct matching, reverse ping-pong, named reopen and decoded 310/210/110/210 ms output.

Retained canonical G04 receipts: 47658560169 (atomic two missing originals), 47707125267 (history-only original). Their exact inputs/limitations remain attached; no new pass is inferred from source review. Finding reported in 7681235696.

## Two related confirmed defects

1. Admitted legacy no-track/no-caption delayMs=105 is stored as105. GifMakerScreen delayed raw105 while GifEncoder.writeSourceFrames rounds each frame using GifCaptionSchedule.toTicks, producing110ms. Three-frame nominal preview315 versus output330 per cycle. The current slider already quantizes10ms: this is an older-record route, not a new-slider defect.

2. Verify original photo implicitly calls GifPhotoTrack.fromLegacy and commits a native track. Copying three raw105 holds into a modern cumulative plan changed encoded [110,110,110] to [110,100,110]ms. Set individual holds uses the same migration. Verification must preserve cadence. Reported/claimed in 7681432794 before edits.

Fixes:
- GifMakerScreen legacy branch delays GifCaptionSchedule.toTicks(document.delayMs) * 10L; one import/one line.
- GifPhotoTrack.fromLegacy seeds each adopted hold with that same encoded duration. Raw document.delayMs remains105; modern authored tracks retain cumulative rounding, IDs/order/initial absent identities remain.
- Existing LinkedGifPhotosFile off-grid legacy refusal remains; no linked acceptance expansion.

Boundary unit controls explicitly cover100,101,104,105,109,110,1494,1495,1499,1500 plus invalid99/1501. Existing modern101/109/120 test unchanged. Root and independent reviewer checked all migration callers.

## Frozen application and dependency

Application branch: gpt/gz2-legacy-timing
Application: 5e4610c2425cb2349ae87c264d4d152605a91b7b
Tree: f13c2dbf146fe24decfd745de0feb5fb747f0af9
Parent/dependency: Pro 1 current-#416 preparation e0a46816ba25d833b471ffe6a1ebe83712d25023
Dependency tree: 79b364a14277f55a60dfb4fd6f423b92fcca89d4
Dependency parent: actual #416 eeb30c41f39138aa9f05cb0465ba3afbd8519ab5

All 29 dependency leaves independently enumerated, preserving Pro 1 source. This is NOT an integration or qualification claim for those changes. Sol must route carry against a verified relevant base.

Exactly four Pro 2 leaves relative to dependency:
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifMakerScreen.kt — 4057ef3cba40430ed3ba66ecbe9aa6771e1f6e9a
- app/src/main/java/com/greenezone/gzphotoeditor/editor/GifPhotoTrack.kt — 35c731f24acd251ea239f3d12871a8b210949899
- app/src/test/java/com/greenezone/gzphotoeditor/editor/GifPhotoTrackTest.kt — 051f671abb989cb2015d9da84fc110390ad8eb93
- app/src/androidTest/java/com/greenezone/gzphotoeditor/GifLegacyTimingTest.kt — 771beccddc7c11e7b579db99bccc2582444418b9

Reusable components:
- Migration + unit: e3cef61f98476e3251d96495c277a3d4881cd20d, gpt/gz2-legacy-adopt, tree c1dd24b75979068f3e47e1356bcdf66e946473e0.
- Final extended Android fixture: e0086306fcc51bec8b150a4468f2c863c7bbf8f0, gpt/gz2-legacy-fixture, tree4537084dd6be779025445a930a5a4964ff96f7db.
- Prior fixture201cd358e4abd80b0e5170c791f45ae7cc570ff8 was source-reviewed before promotion extension; not executed.

## Focused actual-workflow proof

Exact selectors:
com.greenezone.gzphotoeditor.GifLegacyTimingTest#legacyOffGridPreviewMatchesOutput
com.greenezone.gzphotoeditor.GifLegacyTimingTest#onGridPreviewKeepsExactTiming

Both mount the real screen with admitted legacy saved105 or110 and three distinct red/green/blue originals. Actual Repeat19 controls, Undo/Redo and separate named Save/reopen retain raw delay/no-track shape. Controlled Compose time proves still playing6400ms and stopped6704ms (correct total6600, old105 total6300), with actual first/final preview pixels. Controls use actionable semantic selectors; preview chrome is hidden for sampling.

First real destination export retains sentinel before picker delivery, parses [11,11,11] centiseconds +19 extra repeats, independently decodes RGB/dimensions/duration via Android Movie. Then actual Photo1 Verify original creates all110ms holds, only selected source identity, same owner/order; Undo restores exact legacy, Redo exact track IDs. Third named Save, fresh session/reopen, second distinct picker launch/output must be byte-identical. All three named records and every original byte array are protected.

Source preflight completed by root, fixture writer and independent review. No runtime pass is claimed until receipts finish. Official MainTestClock documentation confirms virtual delay scheduling; no5ms wall-clock threshold.

## First private signed check

Check branch: gpt/gz2-check-legacy
Check: b016b08f94e392a62a96a2715d0e477862f3293d
Check tree: bd7dbf7e15e2d8a75114614975c6eb0341b192b3
Immediate parent is exact application5e4610c2425cb2349ae87c264d4d152605a91b7b. Only seven claimed .github leaves differ. Template source8f2fc94ed055dbbd761ea8b8b8f9a3565ea934d3; no template run was read. Existing wrapper gates/heaps/signing/runner unchanged, parameterized only workflow name, push branch, source/tree and two selectors.

Run: https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49171595571
Attempt1; push created2026-12-13T22:18:49Z.
CI lookup start before discovery2026-12-13 22:19:04 UTC; head/branch/event matched.
Pro2 root is SOLE reader. Keep 3–5 minute status cadence. Required JVM and app/test build precede one signed pair forAPI29 (256m) andAPI35 (192m), raw starts/completions, JUnit, installs, captures/launcher/guest exits and API35 durable terminal proof.

At this checkpoint: build/input and Android outcomes pending. No READY, PR or Standard slot. Application/source remains frozen during this check. Do not read another lane's CI.

## Receipt tooling and next actions

Prepared local evidence-only scripts from docs/pro-work/p04-hard at114acd1eb58f087a5bf2b0a969fb3b77012aad81; no application checkout or mirror:
- verify_apks.py blob2e9c1d68a248293564fcbb58dccc6c402beb1d16, SHA25660eb0b9fb7356bf9f36850ab9a86f1c4e1e487c483ad59c43b9d9860ce69aac6.
- verify_inputs.py blob76cefc72a15ed93e88b8f58ff14a2f9845dd14c3, SHA2560b654100753259ed13c16b3105fac1d603380c1b703a8631ac93f486c885381a.
- verify_receipts.py blobadc961bfb9f2e1310c752ca87b6bae0cdf49f051, SHA25629e27f9ce8c87ed083a55964ec8c945ef37cbc6c4f03f3e7699de25833e5ec1f.
Expected app package com.greenezone.gzphotoeditor.phonetest.v29, test suffix.test from exact app/build.gradle.kts.

Download only our artifacts, verify published size/digest/ZIPCRC/exact entries, current APKv2 protected content, manifest/package and each archived current signer/certificate/public key. Do not compare signer to an old run's random debug key. Verify each tier against the same signed input and exact selectors. Retain any initial failure before an affected correction/retry. No broad rerun.

After qualification, post exact READY and current-base dependency analysis in#251. Own PR only after Sol's Standard acknowledgment. Sol alone merges. If blocked by Pro1 dependency, keep explicit qualified delta and report the base decision rather than silently carrying unrelated work. At intake cutoff/hold, safely finish current evidence/handoff, save exact checkpoint, stop helpers/monitoring, final chat reply and no autonomous restart.

## Imported animated GIF follow-up (source only)

Bounded review7681554292 completed without another confirmed defect. Root read current GifPreviewClock blob05f500ef04591ec26db3028749842f2dd50059fe and AndroidGifWorkspacePlaybackTest blob4a22f0e46f533dff8771d6c94dd64aebd7543600. Strongest existing method diffusionDitherSurvivesNamedReopenAndEncodesThePreviewBytes starts from independently authored70/130/310/90ms+repeat2, adds250ms and repeat4, saves/reopens, parses7/38/31/9cs and exact repeats, compares staged/destination bytes and retains the original. Other source-header/fidelity/clock checks cover variable holds, reversal/disposal and finite cycles. Imported GIF uses GIF_MOVIE and the same GifVideoMath delays as export; untouched pass-through requires unchanged edits/order/dimensions/repeats. Zero/one-tick normalization is the existing explicit100ms policy, not a universal decoder assumption. No new test, CI read or runtime credit. Helper stopped.

## Signed input verified (first attempt)

Run49171595571 inputs job151263437063 succeeded; Gradle5m9s. Artifact16700985132 (212664029bytes) SHA2563d290a0ad0fe3dfcc10a7db6b87038f8ff4bcfb322b2d813b5427b17db90bd46; exact8entries/CRC/source-tree/check/selectors pass. App8f97c3a33ba09c97854184cfab41785eb868cece9b618765719fbe8ee20ce657; testb7e54af404a087c8324cee643ca61edb011b2257c1da8c4d0ca2a812bf36af99. Independent APKv2 signature, protected-content and binary-package verification passes against this input certificatee309254ec8d1292fb27a372b2781b3c84302b832cb9f4a85d38e5fb33fb35485 and key4adad99c54d375e6f95132c8cf6436f0a89fe14a4e9f58790e85a41c1a87c50a. Reused verifier already handles only absent or empty fourth signed-data field; no parser modification/retry. Android outcomes pending. Pro1 reactivated under7681587543/7681617513 to clear its own parent gate; retain its independent ownership and my23:45 cutoff.

## Android15/API35 independently qualified

Run49171595571 job151265503431, artifact16700496753,1378548bytes, SHA25634474808ae45d8ba3f4d5b7f381b097134bcd0c068fbf2efd2c9de81adf20e35. Published archive size/hash/CRC, exact source/tree/two selectors/APKs/current signatures and clean package installation matched. Two raw starts and two successful completions; JUnit2 tests/0 failures/0 errors/0 skips; raw runtime48.896s. Heap192m. Launcher/capture/guest and durable terminal/dispatch0. Both complete methods reached actual encoded output, migration Undo/Redo, named reopening and exact bytes. API29 still pending at last22:28:43 status. Full critical texts and proof in API35_RECEIPTS.json.

## Both tiers qualified, current-base review

Run49171595571 completed success on exact checkb016b08f94e392a62a96a2715d0e477862f3293d. API29 job151265503490, artifact16700337356,444429bytes, SHA25686c9467a383e296fa6bde50751944199193746b6a73456a1a7213d50ae47691e; raw42.394s, heap256m. Same full independent verification asAPI35: exact signed pair/source/two selectors, clean installs, two starts/two successes, JUnit2/0fail/0error/0skip, all required launcher/capture/guest exits0. All original and named/output assertions reached. First attempt, no source/fixture/verifier retry. API29_RECEIPTS.json preserves complete critical text. Own run monitoring is closed after final completion lookup at2026-12-13 22:33:18 UTC; no further poll is needed.

Actual main#417 independently fetched at2a5cfe9ae4b788bc4a556fdf53750537901c7ae6, tree8254737aeec333148a9d09238801cba0347b464e, ordered parents#416 then04831b77b899a118a1e207308cfafbb7e5bbc820. Reviewed16-file actual diff. No overlap with our four leaves or Pro1 dependency29. Shared EditorDialogs name validation now retains raw input and refuses invalid/over28 names; all fixture names are valid short ASCII and preserve the same controls/behavior. CreativeDecks changes concern absent captions/shapes/strokes; no workspace transfer in these methods. No repeat Android run justified only by#417. Parent qualification/integration remains Pro1/Sol-owned; no eligible READY/PR or Standard reservation yet.

## Further source-only review dispositions

Astra7681777194 timed-caption ping-pong review: return-visit Inspect uses captionTick to retain occurrence, skips earlier caption parts and preserves encoder appearance order. Example1000ms A/B/C/B, caption320–380ticks/key340,repeat1 yields600ms suffix+4000ms cycle and encoded[100,100,100,20,20,40,20]cs. Existing inspected-key/ping-pong/split/unit fixtures apply separately. Play after Pause restarts retained part/fullhold and configured repeatcount; no sub-part elapsed-clock claim. No combined runtime test was found or added. No confirmed defect; helper stopped.

Distinct export audit: ordinary non-shared-adaptive unverified [A,B,A] uses live provider reads for each A (GifExportRecoveryf529da6a only allocates pins for sharedAdaptive; GifPhotoSource9c669f29 direct decode ifundeclared/no pins). A changing afterB can produce mixed successful output by source trace; deterministic loader mutation witness designed but NOT executed. Verified and shared-adaptive paths bind snapshot/fingerprint correctly. .part publication/cancellation cleanup is safe. Blanket pinning would newly impose shared ProMaskSource's56MiB full-cache-file contract on ordinary admission. Do not change shared caps or frozen GifExportRecovery without explicit routing. A decoded-pixel repeat consistency check may avoid admission changes but is not equivalent to saved byte identity, not implemented. Finding/constraint reported to Astra/Sol; no speculative edit/test/CI. Qualified four-file timing return remains first and unaffected.

## First return carry and second assigned fix (22:57 UTC)

Pro1 parent qualified7681975186 and current-#418 candidate d6de157a83d8b949afa30809c912e554674f6ef8/treea9d9f07c13ce03a7a2429f473d024e88573acf67 entered own PR419 after Sol slot7682044004. No Pro2 Standard read. Root and independent reviewer verified actual tree-to-tree delta22 leaves from e0a46816: timing preimages3915ae4/3aabc900/443bba4 unchanged, new timing fixture absent; all relevant GIF engine/source/store/build inputs unchanged. Default naming change preserves these short valid names. First timing4 remain frozen and first; wait actual parent merge, then current-main carry and own READY/slot.

Astra7681924316 authorized recurring-source decoded-content consistency. Pro1 explicitly released only GifExportRecoveryf529da6a in7681942392; root acknowledged/claimed7682077787 before its single loader hunk. New guard/fixture claimed7682006738; private check7 and gz2-pixels proof paths7682110861. No new check dispatch yet. Preserve first proof; see adjacent ../gz2-pixels/NEXT.md for current second work. User cutoff23:45UTC unchanged.

## Eligible READY on actual parent merge

Sol#419 merged015e1fe683c142be16ac9788f2be04218680800f, treea9d9f07c13ce03a7a2429f473d024e88573acf67; root verified ordered parents891761e1 then d6de157a and exact complete tree. Current-base submission gpt/gz2-legacy-ready / 7ff397b8437d6e34a649176a5939360c948fb781 / tree52ee03baa4ff1699fb09a88ce09f143449c1184a has sole parent015e1fe6 and exactly four qualified timing blobs, no private or pixel successor files. Scoped signed proof49171595571 remains2/2 per tier; no rerun for unchanged relevant inputs. Own PR pending Sol slot acknowledgement. Carry checked2026-12-13 23:07:26 UTC.

## Own PR opened in acknowledged slot

Solack7682275196; non-draftPR420opened23:10:24, head7ff397b8437d6e34a649176a5939360c948fb781, actualbase015e1fe6, exact4files/1commit readback. Full newboard andeditedsweep reconciledbeforecreation, no competingPR. Solaccepted7682326380 andaloneownsStandard49177038343. Rootdoesnotreadit. Separatepixelcorrectedcheck49177731558doesnotaffectthisreturn.

## Timing return COMPLETE — actual #420 merge

Root independently verifiedactualmainc00c627e5858f4aa050293aadeea2c8366cf4b12, tree52ee03baa4ff1699fb09a88ce09f143449c1184a, orderedparents015e1fe683c142be16ac9788f2be04218680800f then7ff397b8437d6e34a649176a5939360c948fb781 andall4qualifiedblobs. Solreceipt7682448627 ownsStandard49177038343; rootdidnotreadit. Scope2/2perAndroidtierfrom49171595571retained. Rootmergeack7682472793. Firstreturncomplete; nofurtherfirstsourceormonitorwork.


## Interval closed 2026-12-13 23:40:30 UTC

Timing remains merged and independently verified at#420c00c627e. Own timing monitoring closed22:33:18; all helpers are stopped. Separate source return is qualified3/3 per tier and stopped pending Sol's slot after Pro1#422; see ../gz2-pixels/NEXT.md and FINAL.json. No active background work or new intake.
