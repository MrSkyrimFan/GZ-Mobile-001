# P09 rotated root donor — MERGED AND VERIFIED

This is the active private checkpoint for [Astra's assignment7574119961](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7574119961). [Lane acknowledgment7598669949](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7598669949). The separate masked-donor child was activated after this merge by Astra comment7599752336 and Pro acknowledgment7599987410.

## Status

| Gate | Exact identity | Status |
| --- | --- | --- |
| Starting main | `a52628e444d8c4d75f9bb5d0d5aaf555e4a40e08`; tree `7465fcde002430bea768160ec3865b429f4ad84d` | Verified #329; root instructions read |
| Scoped application | `518dfaa81738899b26fdc3444d0945454ec102f1`; tree `5dac2c7be76b7476104e6007a5ca43d35c38c64d` | Source review, JVM/build/signing and scoped Android PASS |
| Current-base feature head | `334fa5aabaeea57db98f4327a1033e9a197aef2f`; tree `c661a4cc6319a475c4460abcfe82b71d1af7ebdb` | Prepared on verified #331; both qualified Pro blobs exact |
| Prepared check | `f121b25156c9d67f724d692c54ffab4fb404b3e8`; tree `309e56a1cec17dc9e24ca40164dd9905346a09b4` | [Run48637538041](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48637538041) PASS, attempt1; signed receipts verified |
| Android 10 / API29 | Eight selected methods; 256m heap | 8/8 PASS;168.883s; zero failures/errors/skips |
| Android 15 / API35 | Same signed pair/eight methods; 192m heap | 8/8 PASS;185.250s; zero failures/errors/skips |
| Standard / integration | [PR#332](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/332), [run48641964237](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48641964237) | PASS; merged and verified by Sol at `19f1ec11bc8b05513ccb9a33731c9b85b1616a4b` |
| Handset APK | Integrated qualification and owner gates remain open | Held |

## User workflow

An unrotated photo is a child of an isolated Group. A separate rotated root photo is visible above that Group. The user can choose Clone or sampled Heal with Visible sampling, tap the rendered rotated donor, and store a repair in the child. Changing the donor's rotation later does not rewrite the stored repair. Saving and opening the named project preserves the repair and current donor placement.

The production change only removes the root-rotation refusal for Visible sampling. The ordinary root layer already renders on the full-artboard canvas, so rotation needs no extra bitmap, scratch expansion, schema change or shared-file change. Current and below still excludes an upper root; if a rotated root participates from below, its existing refusal is retained.

## Owned changes

- `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt`
- `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt`

The full1,056-leaf application comparison has exactly those two mode100644 blob changes. All previous fixture bodies are byte-identical. The previously reserved ContinuousClone fixture needs no change.

## Independent witness and coverage

The64×64 target is gray80. The32×32 donor is centered at16,16, with a gray200 horizontal stripe on source rows15–17 over gray100. At90 degrees those rows become artboard columns14–16. Artboard pixel center15.5,8.5 must be gray200; unrotated source sampling would give100 and target-only sampling would give80.

At the vertical stroke48.5,36.5→48.5,48.5, Clone's center is200. Heal's independent five-column residual yields stored columns11–19 of80,60,40,120,120,120,40,60,80 and a repaired center120. The full donor array and exported interior are checked analytically; all changed pixels outside the stroke are guarded independently. The real Transform Rotate slider changes90→0. The whole PNG correctly changes at the donor, while the complete stored operation/array and repair area stay exact. Actual Undo/Redo checks document, history, revisions, selection, save target and PNG. The named reopen checks the full post-edit document/PNG and frozen donor array; it does not claim cold restoration of the old Undo stack.

The same methods check source-byte refusal with document/history/revision preservation; target rotation and fractional native placement refusal; Below scope and participating-root refusal; full-tree armed ownership retirement; 12MP participant and32MiB Group scratch guards. Metadata-only budget checks allocate no large image.

## Selected Android batch

- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#rotatedRootCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#rotatedRootHealVisible`
- `com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest#visibleCloneSamplesAnOrdinaryRotatedDonorInArtboardCoordinates`
- `com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest#cloneSamplesARotatedDonorInsideAnIsolatedGroup`
- `com.greenezone.gzphotoeditor.AndroidProSampledHealGestureTest#sampledHealUsesARotatedIsolatedGroupDonorThroughNamedReopen`
- `com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest#cloneSamplesBelowAndVisibleStacksAndResamplesTheStoredScopeAfterNamedReopen`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxHealVisible`

The four rotation/scope controls preserve existing flat, grouped-child and nested budget behavior. The two #328 Visible Group-effect controls cover the grouped sampler's retained treatment order. The remaining completed #328 receipts are reused without a sweep.

## Retained evidence

#328 is complete: merge`a23f648afd4cd25401c2ac26db7b1c8d678639e5`, scoped[48460211222](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48460211222)8/8 on each tier, Standard[48464272380](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48464272380)PASS. Immutable notes`a4b00e7547b10b53065aa0aa28c1858c44596772` retain exact signed archive/APK/source proof and the deferred masked-donor proposal. G01/#320 and the earlier #323 receipts retain their actual scope; no stale CI status is revived.

## Next action and boundaries

The exact independent candidate/binding review and first scoped run are complete. All three downloaded archives passed exact size/SHA-256/CRC checks. Actual APK hashes, matching single v2 signing reports, source/tree/selectors/API/heap/install receipts, exact eight raw/JUnit starts/completions per tier and zero completion/capture proofs are verified. Android15's durable terminal is also zero. No failed attempt or rerun occurred. Current-base preparation is verified on #331. Astra assigned Pro the next slot, and PR#332 completed Standard and was merged by Sol. Run48641964237's raw verify-job checkout is `195d6975bf42123ba6b7a329e7b1777d6e74fc87`; its tree `c661a4cc6319a475c4460abcfe82b71d1af7ebdb` exactly matches actual merge `19f1ec11bc8b05513ccb9a33731c9b85b1616a4b`. Both have ordered parents `593da236c5df3e38db92cbbc4ce9254fc47a398b`, `334fa5aabaeea57db98f4327a1033e9a197aef2f`. Standard executed JVM and both assemblies/signing, 72/72 tasks in 4m19s; its Android jobs were skipped as designed, with scoped8/8-per-tier evidence retained. Sol recorded [receipt7599886926](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7599886926). The replacement Pro chat independently recovered and verified the terminal gate and live merge; it did not redownload or rerun the already verified scoped artifacts. Sol owns shared S03/recovery work, Regular, Collage, canonical docs/CI and merges.

This bounded workflow does not close P09 or the full pre-Video program. Full integrated qualification, physicalB2/F03/providerRV5, capacity, usability/accessibility and owner acceptance remain open. Four explicit owner workspace locks precede Video. The handset APK stays held.

## Verified signed inputs

Build job[149477879257](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48637538041/job/149477879257) used exact check`f121b25156c9d67f724d692c54ffab4fb404b3e8` and completed JVM plus both assemblies:72/72 tasks executed,6m21s. The input ZIP`16453470727` is210,965,491 bytes and SHA-256`ecaf955d3c1fc5ed1e27f55ba543398c2d0556758a069a139190220d978f5ade`; actual downloaded bytes, CRC, source/tree stamps and eight selectors were verified.

| Signed input | Bytes | SHA-256 |
| --- | --- | --- |
| App APK | 69,444,032 | `c70e259a28d16d37f6fa1c8e515a2019e7febfda21a2abd6a5bf27e6d9e8f082` |
| Test APK | 189,230,579 | `546eec7b869019ff7acd3bbe073a8629ddd238341cd31c38dfaea7ce6c0eb472` |

CI apksigner verified v2 for both; each has one signer and the same certificate SHA-256`c42c0b90146f640703c4e70bd680d279a73c21883aebde52b8f0de86eee3e8be`. The actual APK members match those reports' recorded input hashes. Android receipts are verified against this exact signed pair. Aggregate runtimes are the raw runner summaries; per-method times are unreported. These artifacts remain engineering evidence; handset delivery stays held.

## Android archive receipts

| Artifact | Bytes | SHA-256 |
| --- | --- | --- |
| API29 `16451924894` | 471,928 | `4e2a947ab8ca83fed8078347649add1e7320d524cf3e18a6621ae7b4110f8700` |
| API35 `16453705561` | 1,630,733 | `7fb8138252a89b065c88a0a2ec21c93caa12e71921d7eee87337698faede7e3b` |

The complete machine-readable result is in [RECEIPTS.json](RECEIPTS.json). Installed package pair is`com.greenezone.gzphotoeditor.phonetest.v29` and its`.test` package. Android10 job`149482949156`; Android15 job`149482949263`. Both exact-method identity gates passed. The local receipt verifier exited0.

## Continuation after chat recovery

Lance requested continuation after the previous chat exhausted its context. The pending Standard status above is reconciled to the live completed outcome. The next separate child is Astra's [hard geometric donor mask assignment7599752336](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7599752336), acknowledged in [7599987410](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7599987410), starting from this actual #332 merge. The original independent plan at `a4b00e7547b10b53065aa0aa28c1858c44596772/docs/pro-work/p09-target-fx/NEXT.md` is retained. This completion does not qualify that new feature or close P09.
