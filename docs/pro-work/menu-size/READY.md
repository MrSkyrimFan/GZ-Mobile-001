# READY — source-aware Image size availability at the canvas cap

## Outcome and scope

The Image size action is now reachable for the qualified ordinary root-photo case when a legal intermediate reduction exists beyond the two original menu probes. This fixes the decisive **4096 × 4096 canvas with a 256 × 256 original**, an attached inverted feathered Ellipse, and the actual export budget observed on Android 10 and Android 15.

The separate native reduction implementation is already integrated as **#397**, actual commit `237095ed5f67590e705338818c0f6bfab5cd3c56`, tree `be387b5c3cc40be6fa0d644f36142335de981c34`. Its bounded Rectangle/Ellipse qualification, original failed guard calibration and corrected guard receipt remain separate. This follow-up is assignment [7665434777](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7665434777), claim [7665686267](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7665686267).

**One new signed run passed two new methods on each tier.** No prior mounted method or inverse guard was repeated, no retry was needed, and no failure was removed.

## Exact source, check and current-base preparation

| Input | Identity |
| --- | --- |
| Tested application | `8c8c1d821aee7bebf19cbece0a3d5be7266cdf1b` |
| Application tree | `8bd3d5bddeddb11a23eb6bc666abab6f3dc02044` |
| Application branch | `gpt/pro-menu-size` |
| Frozen qualified parent | `924bd7717a20024df05e4ed5db997ec3577e78fa`; its complete tree equals actual #397 |
| Check | `174d7a912c5ef34889e2653260db21ad2155159f` |
| Check tree | `1b250bdada87e81b4366bc606e6d2ab32e4757b0` |
| Check branch | `gpt/check-menu-size` |
| Current-base preparation | `2c7f9bbb7611e549291f595b47f21cfbcf38be56` |
| Preparation parent | actual #398 `966f51e28ad885c08153aa03e2d751ef1e065efe` |
| Preparation tree | `c969ec0f5bb1df2b9815716fd79bf3dc32ccb3e1`; only the24 reviewed #398 leaves differ from the signed tree |
| Preparation branch | `gpt/pro-menu-398` |
| Signed run | [49065880021](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49065880021), attempt 1 |
| Input job | `150927961051` |

Exactly three Pro leaves change:

| Path | Qualified blob |
| --- | --- |
| `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProImageSize.kt` | `3fdfcdf111a1f0b31573ef03ef2c086ee75d6f08` |
| `app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProAdvancedTransformTest.kt` | `d07a7d990976408f0d2ba98712fb0825366c3d80` |
| `app/src/androidTest/java/com/greenezone/gzphotoeditor/editor/ProCanvasExtentTest.kt` | `9e5fac1f66f2fe46d2e39f3b9f84d8b0bbe63f70` |

The application delta is +477/−1. The source preflight independently checked the component parent/tree/blob identities, exact old method preservation, imports, UI readiness and dialog ownership, native oracle geometry, allocation cleanup, stored names, and single fixture cleanup ownership.

The check changes only seven `.github` leaves. The six established runner blobs are unchanged. Only the workflow name, branch, application commit, application tree and exact two-method CSV differ from the prior qualified wrapper. Required JVM/build/signing, original fixtures, timeouts, resource limits and API29/35 heaps remain unchanged.

## Product behavior and bounds

Both original successful menu probes remain first and preserve their short-circuit behavior. Only after both fail does the fallback consider a single ordinary Normal root photo with an attached, aligned, positive-Feather inverted Rectangle or Ellipse, through the existing composition and root-owner gates.

The fallback validates before opacity conversion, uses the current effective export size, and checks a fully contained photo-pixel window. It then ceiling-halves the exact proportional multiplier using existing source decode metadata. The 4096 edge bound gives at most **12 transitions and 11 new candidate sizes**, enforced by an explicit 13-iteration bound.

The first candidate with a full photo pixel and fewer decoded source pixels receives **one existing full downsample admission**. A native refusal ends the search. No source stream, decoded source bitmap or full preview is created in the menu. The existing native current/proposed-grid coverage, Normal opacity, ratio, owner, precision and resource checks remain authoritative.

All model methods from `ratioStep` onward, `canDownsample`, and every prior test method are byte-identical. The inverse admission retains its at-most-two-row/four-center witness, bounded A8 band and row array, and reusable one-pixel native opacity check.

## Measured Android results

| Observation | Android 10 / API29 | Android 15 / API35 |
| --- | --- | --- |
| Exact methods | 2 starts, 2 successful completions | 2 starts, 2 successful completions |
| JUnit | 2 tests; 0 failures, errors or skips | 2 tests; 0 failures, errors or skips |
| Runner duration | 24.333 seconds | 37.322 seconds |
| Observed memory class | 256 MB | 192 MB |
| Actual export pixel budget | 10,066,329 | 6,710,886 |
| Current effective grid | 3172 × 3172 | 2590 × 2590 |
| Midpoint tested | 1586 × 1586 | 1295 × 1295 |
| Actual current source decode | 256 × 256 | 256 × 256 |
| Actual midpoint source decode | 256 × 256 | 256 × 256 |
| Requested output | 128 × 128 | 128 × 128 |
| Actual target source decode | 125 × 125 | 125 × 125 |

These dimensions are recorded in each tier's `GZImageSizeMenu` and `GZProMenuGuard` log lines. They are measured runtime results, separate from the earlier source-only feasibility calculations.

The mounted method proves the public Image size action is enabled on the authored4096 canvas, applies the independently chosen128 target, and checks:

- The original midpoint refusal is specifically unchanged sampling.
- Independent literal native inverse-Ellipse samples on both the current effective grid and128 grid, including exterior, feather transition, concealed interior and outside-photo output.
- Pure source color channels away from the red/blue seam.
- Exact native128 pixel-array equality with independently decoded exported PNG.
- Cancel and a captured stale Apply invoked against a fresh dialog, with unchanged document, history, revisions and saved target.
- Exactly one history edit and content revision, preserved photo/mask/anchor/source/tree/setup/codec data, and exact Undo/Redo.
- Actual Save under the checked display name, unmount to a blank document/session, remount and named Open.
- Reopened native/PNG equality, unchanged seed and saved records, and byte-identical originals.

The baseline native render uses the actual product export cap and retains only ten sample colors. Its bitmap is recycled before independent reference tiles. The tile oracle uses literal global Ellipse and photo-aperture coordinates, integer translation, a three-radius-plus-two-pixel halo, native DST_OUT inversion and native Normal opacity. It calls no production path/projection/coverage helper for expected pixels. No full4096 pixel array or full-sized reference is retained.

The separate guard verifies both capped256 Rectangle and Ellipse cases, legal128 intermediates, native positive output and metadata250→125 sampling, flat and sole-root-leaf ownership, a legal2:1 reduction, ratio refusal, the real4096/256 metadata trap, and all assigned invalid/no-reduction controls. Native guard renders stay at or below256².

Refusals include NaN opacity, nonpositive budgets, a96 source at its decode floor, hidden/zero-byte-opacity source, empty exterior, native disappearance at a nonzero opacity byte, hard inversion, missing attachment, Group ownership, and a wide proportional view with no complete photo pixel.

## Signed input and per-tier receipts

Required JVM tests, both APK assemblies and v2 verification passed in **5m15s**. The independently verified input archive is:

- Artifact `16656077822`, 211,943,758 bytes.
- Archive SHA256 `1e7e389255445d0a18bdba8b408242f62a15a6ff207df7c22ef09e546f79d888`.
- App SHA256 `d51ed851fd3e74c1b06dcc7c0a53603d029516fe948ffaace21f963babbd1fa7`.
- Test SHA256 `6785845bd8a6a2d5c20748c3daed70e9b722a54e60f368e2b6d675fa4dadfe88`.
- Current signer SHA256 `e99da489f29b5ed23dc140257637b6726c903a6cd96654ce838db1e71f5bb816`.
- Packages `com.greenezone.gzphotoeditor.phonetest.v29` and its `.test` package.

Verification covered the archive's exact size/hash, eight unique entries and CRC, source/tree/selector pins, independent APK v2 cryptographic signature and chunked content digest, binary package identities and exact APK hashes. Each extracted signer matches **its own current archived signature receipt**; no older signer constant is assumed.

| Tier | Job | Receipt artifact | Archive SHA256 |
| --- | --- | --- | --- |
| API29 | `150929611892` | `16655789333` | `27a6e2ba680a5f8854a6be22fef177b84f8c11756c23e012c41760d0761fe6e6` |
| API35 | `150929611854` | `16656212707` | `4cbcf15545ed93761c344746deb4bf96d9f81491b3dab529031c613179a6c07d` |

Both archives independently match their advertised sizes/hashes and pass unique-entry/CRC checks. Both pin the same exact input APK pair, check and application tree. Raw starts and successful completions match the two-method CSV exactly, once each. All required ordinary runner, capture and guest proof exits are zero. API35 has durable terminal0 and zero guest capture statuses; stock Home input readiness passed without a launcher restart. No installed-byte pull is claimed.

Raw instrumentation SHA256:

- API29: `8b0233ef9287585a4ed70b1e44e7b2374b397b7e31f341b6cced477f62ed2f4c`.
- API35: `e234bbcb73f39dceffb17e4c117363ffd019fb769591c8b1c45cdd7d0d1d082d`.

Exact methods:

1. `com.greenezone.gzphotoeditor.AndroidProAdvancedTransformTest#imageSizeMenuFindsAnInvertedFeatherReductionFromA4096Canvas`
2. `com.greenezone.gzphotoeditor.editor.ProCanvasExtentTest#imageSizeAvailabilityFindsSourceAwareInverseReductionAtTheCap`

Root alone owned this run. Discovery start04:17:55UTC was recorded against expected head/event before lookup. Status requests were04:20:59,04:24:04 and04:27:26UTC. The terminal watch is closed at04:27:26UTC. There was no duplicate dispatch, retry or local verifier failure.

## Current integration preparation

The current-base preparation on actual#398 carries exactly the three qualified Pro leaves. The preceding actual#397 preparation06bfe948 remains preserved and has exactly the signed application tree. Sol merged#398; its actual commit, tree, ordered parents and24 leaves match the reviewed proposal. All24 incoming#398 leaves have now received a split source review: root reviewed five Regular production paths; independent reviewers covered four shared/Regular model paths, six Batch/control paths, six Android tests, one JVM test and two canonical additions. The three Pro preimages, direct native/decoder/UI/storage/export/build dependencies and role instructions remain exact.

Two shared model types do change semantically: `DevelopControl.TEXTURE` is added, and `RegularDetailEdits.texture` defaults to zero. The unchanged codec persists control names rather than ordinals. Neutral defaults, old three-field detail wires, old reads and the P04 neutral-edit gate preserve this ordinary proof. Nonzero Texture can reach precision Pro/linked-finish routes; that belongs to Sol's qualification and remains outside this P04 scope. No statement that every shared input is byte-identical is made.

Actual#398 is966f51e28ad885c08153aa03e2d751ef1e065efe/tree2c8adc66f8821f4d5987904bf39a1ed5185b8c28, ordered parents237095ed5f67590e705338818c0f6bfab5cd3c56 and56195ccc3c2215142adeeb12d7371878b4846dc5, receipt7665951716. Root checked the untruncated1119-entry actual tree, all24 reviewed leaves and three exact preimages. The prepared current tree differs from the signed tree only in those24 reviewed leaves. No Sol CI, job or artifact has been read by Pro. READY7665970832 requests the next eligible slot. The PR and body are prepared; wait for Sol's acknowledgment and then perform final full board/edits/holds/open-PR/main/head reconciliation. Sol alone owns Standard and merge.

## Preserved evidence and limits

The prior inverse feature READY remains at `4c98a182f2c99e7f5aeaee207e7545ec500793cd/docs/pro-work/invert-feather/READY.md`; actual#397 binding is separately recorded. Its original run49061567148 preserves three passes plus the failed final-fringe fixture; corrected49063323763 proves only the affected inverse guard. Together those establish four distinct methods per API across two signed inputs. This new run adds two different methods per API, not a replacement combined run.

Prior#389/#392 and earlier scoped evidence retain their original inputs and failures. Actual#392's merge receipt is7664786490;7664701170 remains the historical opening receipt. No existing record was rewritten to conceal that correction.

The menu fallback is deliberately conservative: if its first metadata-reducing candidate fails native admission, it stops even if another unexamined size could work. No exhaustive discovery, source-alpha, wider graph, precision, hard-inverted-mask or physical-device claim is made. The measured current grids are device-budget3172/2590, not a full authored4096 raster proof. The new mounted route uses Ellipse; both shapes are covered by the new guard and retain the separate prior mounted Rectangle/Ellipse receipts.

Lance owns acceptance. The handset APK remains **HELD**. New intake closes05:00UTC December13; finish the current safe handoff and stop helpers/polling at the interval boundary.
