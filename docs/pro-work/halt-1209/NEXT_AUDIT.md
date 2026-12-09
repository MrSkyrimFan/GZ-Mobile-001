# Read-only next-work audit

Status at owner safe halt: **no new implementation, feature ref, PR or CI dispatch for either item below**. These notes preserve work already done; they are not authority to resume.

## G01 ordinary-video first-frame admission

Audited main #314, `054db56de4faca5194ede3ba088f880453779c85`. Independent reviewer `/root/gif_lzw` finished the bounded audit; root separately traced `VideoGifSource.inspect/document`, `VideoGifScreen.openSource`, and preview reader acquisition. No particular device/media failure was reproduced.

The remaining GIF engineering row is “G01 remaining required decoder and source policies.” Existing source and focused receipts already cover varied frame timing, rotation/non-square pixels, neutral initial settings, dual-route HDR metadata and SDR bitmap validation. Header and LZW admission repairs from #309/#313 are qualified. The separate physical Main10/HDR conversion row remains open.

### Confirmed source boundary

- `VideoGifSource.kt` blob `65024c741e42bbd3936c0f118a3cb3e4cb43d307`: inspect calls requireHdrDecode, which returns before frame acquisition when neither metadata route identifies PQ/HLG. Ordinary intake then checks geometry, duration and timestamps and returns the clip. Timestamps alone do not establish a usable decoded picture.
- Both GIF source-picker controllers call departure.complete/discardWorking and install a fresh owner after document() returns. Later preview failure reports an unavailable preview; it does not restore the prior owner.
- This leaves “readable ordinary-video metadata but no usable first picture” outside the source-refusal guarantee.

### Preserve decoder behavior

The initial neutral paused preview chooses BITMAP_RETRIEVER. Eligible edited playback/reverse still and streaming export have a direct codec route with retriever fallback. A blanket retriever-only gate could narrow valid direct-codec intake.

The next finite design should make first-frame readiness precede fresh adoption, retain the applicable existing reader choices, release temporary resources and propagate cancellation. If direct-only success is admitted, the first paused preview must be capable of using the same successful fallback. Retain HDR metadata/SDR checks and the qualified animated-GIF path. No design is approved or implemented by this note.

Nearest tests:
- AndroidGifDepartureContractTest: dirty owner, real picker, history/redo, named work, original bytes and existing mounted readiness.
- AndroidVideoGifDecodeTest: actual H.264 source, HDR metadata/SDR pixel guards, real decode/export.
- AndroidGifVariableRateProfileTest.variableSourceRatePreservesItsFiveDistinctHolds.
- AndroidGifAspectTest: square/anamorphic/90/270-degree direct and retriever geometry and GIF aspect.
- AndroidGifDirectAvcRecoveryTest: compatible direct recovery.

A narrow reader-acquisition failure seam was suggested by review, but none currently exists and none was added. Decide the smallest maintainable, deterministic fixture after explicit resume. Test both available-reader failures, successful fallback, cancellation and unchanged valid intake; do not weaken thresholds or introduce exploit fixtures. No broad sweep is warranted by this audit.

Relevant immutable sources:
- [Video source](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/054db56de4faca5194ede3ba088f880453779c85/app/src/main/java/com/greenezone/gzphotoeditor/editor/VideoGifSource.kt)
- [Preview route](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/054db56de4faca5194ede3ba088f880453779c85/app/src/main/java/com/greenezone/gzphotoeditor/editor/GifPreviewClock.kt)
- [Mounted preview](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/054db56de4faca5194ede3ba088f880453779c85/app/src/main/java/com/greenezone/gzphotoeditor/ui/GifFramePreview.kt)
- [Child ledger](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/054db56de4faca5194ede3ba088f880453779c85/docs/PRE_VIDEO_CHILD_EVIDENCE.md)

## P09 future intake only

Root read ProCloneStackSample, ProCloneDonorResample, ProCloneRetouch and the existing Clone/Heal mounted fixtures at main #314. No ACTIVE claim or source change was made.

ProCloneStackSample.sampledGroupTree explicitly refuses a composition mask on a target ancestor while admitting eligible independent masked donor Groups. Existing ownsGraph compares the original tree, and donor reads require fully opaque composed pixels. The older nested Clone helper explicitly treats a target ancestor mask as unsupported (around line 1461). Any extension must deliberately replace that specific old refusal while retaining the other unsupported graph, source and budget guards, plus real mask edits, frozen donor pixels, explicit recapture/resampling, independent output, history and named/source custody.

Paths and starting blobs:
- ProCloneStackSample.kt: `63da88bba66087ca2f64be81a9e20affeb946eb9`.
- AndroidProContinuousCloneGestureTest.kt: `3fd01bc46c9da1a374871a60d600f2c036ef8b6b`.
- AndroidProSampledHealGestureTest.kt: `60ea66d203c2527a51633ea16ebbbc0b44330721`.

This is only a future candidate for the existing P09 row, not a selected batch or a native-format decision.
