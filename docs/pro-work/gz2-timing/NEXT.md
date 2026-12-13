# Pro 2 — GIF legacy timing

## Active interval

Lance activated Pro 2 under Astra. Startup delivered 2026-12-13 21:57:42 UTC per #251 comment 7681199580; intake acknowledged at 21:58:48 UTC in 7681181449. New intake closes at 23:45 UTC on December 13, or an earlier hold. Sol alone integrates. No handset, Video, publication or parked P09 work.

Actual intake main: 2a8a6317c589181b6f7c5df439e70291aa5ab0f0 (#415), tree c67771db9dbb9b821b67b110251e02e8b7f6b8d7. Read root AGENTS.md and docs/PARALLEL_HANDOFF.md. Assignment 7681154192 and sweep 7680235721 control. Pro 1 retains its frozen 29 files and sole reader ownership of 49167632756; all five reported failures remain Pro 1's responsibility. No reads/retries of those runs or diagnosis of its three failed GIF methods.

## Existing source recovery coverage

Source review found no confirmed wrong-frame/canceled-relink defect at intake main. GifMediaPicker keys each registration by operation ID. Its selected-photo request captures stable frame ID; post-IO adoption checks owner/revision and the captured document reference. Cold recovery rebinds owner + original locator + source identity, stages all missing originals privately, and checks snapshot version before publication.

Existing source/tests, not newly executed evidence:
- AndroidGifDepartureContractTest#canceledReplacementPreservesEditsAndAnOldPickerCannotSatisfyTheNextRequest checks late canceled replacement picker results, current edits/history, distinct new request and original bytes.
- AndroidGifDepartureContractTest#verifiedPhotoRelinksOnlyExactBytesAndKeepsTheSavedSequence checks distinct 230/470 ms frames, changed bytes, real preview refusal, exact original replacement, history, named reopen and byte-identical actual output.
- AndroidGifProjectRecoveryTest cold multi-original methods preserve Cancel, incorrect second selection, named baseline, identity, holds and histories until all originals verify.
- AndroidGifProjectRecoveryTest#relinkingOnePhotoRestoresTheOrderedSequenceWithoutRedirectingItsIdenticalSibling is already in Pro 1's owned sweep; do not duplicate it.
- AndroidLinkedGifVideoWorkflowTest#linkedPhotosRestoreTypedOrderAndHoldsFromFilesSelectedInAnyOrder checks distinct original matching, reverse ping-pong, named reopen and independently decoded 310/210/110/210 ms output.
Retained canonical G04 signed receipts: 47658560169 (atomic two missing originals), 47707125267 (history-only original). Their limits remain attached to their own exact inputs. Current source review does not imply a new passing run.

## Confirmed separate source timing finding

Reported #251 comment 7681235696. GifStore restores arbitrary integer delayMs in the supported 100..1500 range. A legacy document with no photoTrack or timed captions and delayMs=105 remains admitted. GifMakerScreen's legacy loop at main line 1342 delays raw 105 ms. GifEncoder.write forwards the raw hold and writeSourceFrames converts using GifCaptionSchedule.toTicks, producing 11 centiseconds (110 ms). Three distinct frames therefore have nominal preview315 versus output330 ms per cycle. repeatCount=2 adds two cycles, making nominal totals945 versus990 ms.

The current slider already quantizes to10 ms. Do not call this a newly authored slider defect. Modern photo tracks round cumulative boundaries once and preview/output consume the same plan; no defect found in that route. Loop extra-repeat, long hold splitting and imported-GIF controls remain protected.

Smallest proposed fix: replace the one raw legacy playback delay with GifCaptionSchedule.toTicks(document.delayMs) * 10L. Preserve stored105, supported legacy admission, originals, named identity and history. Do not normalize saved data or change correct encoder policy to avoid an ownership intersection.

## Ownership and next decision

Claims posted in 7681252395:
- New app/src/androidTest/java/com/greenezone/gzphotoeditor/GifLegacyTimingTest.kt, source branch gpt/gz2-legacy-timing.
- This private docs/pro-work/gz2-timing/NEXT.md, notes branch gpt/gz2-notes.
No production path is claimed or edited. GifMakerScreen.kt belongs to frozen Pro 1; wait for exact release and Astra/Sol single-writer routing, then acknowledge released blob and claim before writing. Never edit a frozen branch.

New fixture design is in progress: actual admitted legacy record, distinct frames, controlled preview schedule (no 5 ms wall-clock tolerance), independently decoded output delay and finite repeat, named reopen/history and originals. Review nearest compiled call/import declarations before dispatch. Clock semantics are being checked against primary Compose references.

No app commit, check ref, run, artifact, PR or slot exists yet. Root owns combined writes and any new CI evidence. Helpers have only bounded source/test-design duties and no CI ownership.

## Source identities

- GifMakerScreen.kt (frozen main preimage): 266cf225009cf7794d0e602e8dd592a49467d9d4
- GifStore.kt: 884a9fce7acaa3116a9ae99f4e79ccc85ee023ab
- GifModel.kt: 7e61e3605b47690a2fc6f877bb4588d915ee3f4a
- GifTimedCaptions.kt: 5969a7debd693d780e2828dceb7abf6574c0b77f
- GifEncoder.kt: 58f50ace1a7c7f5bd443628a77061f54868dc5fb

Check-wrapper source template (source read only, no run read): 8f2fc94ed055dbbd761ea8b8b8f9a3565ea934d3. Reuse existing private seven .github leaves, changing only new branch, exact application pins and genuinely affected selectors on a new gpt/gz2-* check ref. No Standard claim. Verify signed app/test pair, each current certificate/public-key receipt, exact source/build, raw method starts/completions, JUnit and required exits. Poll a run only as sole reader at meaningful milestones, default3–5 minutes and record start before lookup.
