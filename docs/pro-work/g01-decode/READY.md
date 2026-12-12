# G01 decoded first-frame admission — READY

## Exact revisions

| Role | Commit | Tree |
|---|---|---|
| Signed application | 94ac7b5f4fa2c997694ace635bfcf3f59dc0a62c | 61bd9aac9e7c1f33091e4b05c4dc1a12a9f700b5 |
| Check (sole parent signed app) | a05cecb64d1cfb07fc0d448347b65bb3a40f9082 | eab1d4bcd23fb62e549c0dc38ea4d4d50b7f2bd2 |
| Actual current main (#371) | 34c3c10a7af780b7f19be72acb4f0b93bd9a120b | a39d77b039a4145dd95689ba4346e4a63a2d8e97 |
| Integration candidate | 755a6e3bb30d83499170b4cd67ba17b8ddf6c9aa | e79f4b1debe89c4b2cc913d356b4f48e20c66e05 |

Branch: gpt/gif-g01-decode. Candidate sole parent is actual #371. Root and independent full-tree reviews confirm exactly two changed owned files, 1,056 leaves, unchanged modes. Its difference from the signed app is exactly the seventeen distinct leaves covered by the #370 and #371 reviews. This evidence is credited to its immutable signed input, with the separate current-base applicability receipt.

Owned blobs:
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifVideoInput.kt: c98d79b38fcd5bf7e88962f79202732c59824c04
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifDepartureContractTest.kt: 4b283f37096555b557ef9645324bf82e202d2d52

## Qualified behavior

A fully inspected animated GIF now goes through the existing first-frame reader and cancellation path before replacing either dirty photo-sequence or video work. The production delta is the removal of the early GIF return and its KDoc update; other executable bytes are unchanged. GIF cannot enter the video-codec fallback.

Six new mounted methods cover both owners through held success, open/frame failure and late-cancelled actual decode. The valid independent 2×2 GIF has opposing red/blue diagonals, 300/900-ms holds and finite loop 2 (three plays). Assertions bind actual reader pixels, mounted first-frame pixels, literal document/timeline/loop fields and finite mounted playback completion. Successful replacement saves the named project "GIF first frame", recreates the activity from an empty workspace, reopens it and checks document/history/pixels/timing. Failed or late-cancelled admission keeps dirty owner, undo/redo, named work and original bytes, closes readers and recycles returned frames; subsequent picker operation remains usable.

Original bytes, full compressed-data inspection and existing reader limits remain. The output probe uses edge 480; logical canvas 16,777,216 pixels, 150,000 frames and duration 86,400,000 ms limits are unchanged. No batch/prefetch expansion, shared dependency or aggregate-process/physical-device memory claim.

## Signed qualification

Run https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49030227756, attempt 1, exact check branch gpt/check-gif-g01-decode, succeeded. Source/tree/selector gates, JVM tests, both assemblies and signing succeeded.

| API | Results | Raw runner duration | Heap | Artifact |
|---|---|---|---|---|
|29|18/18; zero failures/errors/skips|210.960 seconds|256m|16641470843|
|35|18/18; zero failures/errors/skips|257.661 seconds|192m|16640599232|

Six new methods plus twelve affected controls are enumerated in SCOPE.txt and CONFIG.json. Raw starts and completed identities exactly match all eighteen unique methods, as do JUnit identities. Each archive has verified metadata digest/size, unique members and CRC. Both guests install the exact common signed input pair after verified package absence. These receipts do not independently hash pulled installed /data/app files.

Signed input artifact 16640892137:
- app.apk: 69,837,248 bytes; SHA256 6b690e0df02f1b7282ef5dae07a00be881d93e5e7b1ba0169ee4f9c123d369f8
- test.apk: 190,176,135 bytes; SHA256 d1eca5470969ff6ffee7455a80c702ceb1e090cc0207278f4f36b802f610ed37
- common certificate: ae2a0ff727f51bab9389ad6b2544a08c81e74ea7afa22c33b69d67dd43bd9436

INPUTS.json verifies actual APK hashes and report linkage. SIGNERS.json independently verifies actual APK v2 signed-data signatures. Full chunked content digest verification remains the CI apksigner evidence, expressly distinguished.

EXTRA_PROOF.json verifies exact 1,921 selector bytes and digest edbf7dede351cfcd4d17518bd5ca444587b058121d570ebb25508273b3b527b1. API35 also has matched guest transfer, one raw start/zero-exit marker, exact frozen guest script, four zero capture fields and terminal 0, with package/user/runner/shell/Home readiness. Dispatch transport 0; all six preserved diagnostic streams empty. API29 is the original short direct-ADB route; its initialized guest-proof value is not represented as an independent terminal witness. Direct ADB/capture/raw completion and DEX witnesses pass.

## Prior evidence and failures

CARRY.json retains #320 ordinary-video and #346 indexing/B-frame/VFR evidence on matching inputs, and #309/#313 compressed-GIF evidence with their historical failures. These remain separate historical runs. No new Android failure or runtime retry occurred in this batch.

PREPARE_EVENT retains the generic rejected first current-base ref update, unchanged-branch readback and corrected force-with-lease on the Pro-owned branch. It did not change main/shared refs, the signed input or qualification run.

P09 #368 is closed at 50186487ff7a4bdc1620b80061841ed04b28c736 without rerunning it. Its original 42 plus corrected 8 per-tier split and all historical failures remain recorded separately in P09_CLOSED.

## Integration and interval

Sol owns Standard and integration. Actual #371 is verified and matches the prepared R09 tree, including its five reviewed source blobs and two receipt documents. Sol acknowledged Pro's next Standard slot in comment 7660795857. The exact two-file current-base candidate above is independently verified for PR opening; Standard and actual G01 integration remain pending. Incoming R10 source applicability is reviewed, but its parked candidate and future merge are not assumed.

Actual interval start 2026-12-12T21:28:17Z, verified delivery7660288391; no-new-intake cutoff 23:15 UTC, approximate boundary 23:28:17 UTC. Handset APK remains HELD. This qualifies the bounded first-frame admission assignment, not the complete GIF family or release.
