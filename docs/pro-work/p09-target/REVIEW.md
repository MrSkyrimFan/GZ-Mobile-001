# P09 masked target Group review

Status: combined source candidate saved; independent review pending. No compile or Android result is claimed.

## Exact source

Assignment: [Astra in #251](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7571944616). ACTIVE: [7572102540](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7572102540).

Base main after Sol's #321: `b3965b82e76a78527454c65d478a7b120319010e`, tree `dbee2eef145d8d154630253468808ac8025ec0cd`. Candidate on `gpt/pro-target-mask`: [`93ba4c6f20e67e5c9e80196c70fda04f0096ff29`](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/93ba4c6f20e67e5c9e80196c70fda04f0096ff29), tree `c7ccf2386d22846d925c6f770e19109b53b13a73`.

The complete nontruncated tree comparison has exactly the three claimed Pro paths changed among 1,056 leaves. All three source texts read back exactly. Root AGENTS `74f451e080f4fe964e7be28a1f99fd8b6723a4a0` is the only applicable AGENTS file. No source checkout or local copy was created. All earlier halt branches, originals and G01 evidence are retained.

## Behavior and source trace

The selected photo can use Current and below or Visible sampling while inside an otherwise eligible isolated Group with a composition mask. The only production admission change removes the specific target-ancestor mask refusal from `ProCloneStackSample.sampledGroupTree` and updates its comments. The target remains on its integral native grid.

The unchanged `ProRaster` renders retained children, applies their Group composition mask, then composites Group opacity. Captured donor pixels therefore include that mask and opacity. A repair remains an immutable stored patch; a later mask edit changes the live composition and invalidates the armed original tree, but does not rewrite stored pixels. Explicit Clone resampling replaces the chosen patch. Heal re-arming captures new texture while preserving the original target tone.

The original `sourceTree` equality and re-preparation in `ownsGraph`, bound source SHA/byte/size verification, fully opaque sampled-area read, 3-million-pixel native source/artboard cap, 12-million participant cap, 65,536-pixel patch cap, 196,608-pixel document repair cap, 32 MiB Group scratch cap and existing document paint/vector/sample budgets remain unchanged. Target masks, target transforms, Pass Through, target-ancestor effects, clipping and unrelated nested donor restrictions retain their existing checks.

The native store already encodes Group masks and sampled repair records separately, with existing Clone sampling version 75 and Heal sampling version 78 semantics. Source/placement identities, unique operation IDs and document donor limits remain validated. No renderer, storage, shared-path or format change is included.

## Deliberately superseded expectations

The old `ProMaskedDonorTest` assertion refusing a masked target ancestor now requires admission for both repair kinds and sampling scopes. Its separate ancestor effect, Pass Through, clipping, spatial-effect and paint-budget checks are preserved.

The old nested Clone helper removes only the masked-ancestor item from its unsupported list. Positive verification now covers both scopes and both repair kinds, retained mask, ownership of the masked graph and rejection of the prior unmasked graph. Lock, visibility, opacity, effects, clipping, unrelated nested donors, participant and scratch limits are preserved.

## Independent fixture oracle

Four new mounted methods share one helper: Clone and Heal, each with Current and below and Visible. The 64 by 64 white artboard has one isolated Group at 0.4 opacity and a mask exposing its left half. Lower source rows 15–17 are gray 200, otherwise 100. The selected target is transparent above row 32 and gray 80 below. An upper 64 by 32 sibling is gray 115 in the stripe, otherwise 140.

The donor is (8.5, 16.5). A horizontal repair from (26.5, 48.5) to (38.5, 48.5) crosses the mask boundary while its donor support stays inside the exposed half. Current and below captures composed 233/193; Visible captures 199/209. Independent five-pixel means yield Heal stripe/surround values 96/64 and 76/84. Final repair centers after Group opacity are Clone 246/233 and Heal 191/183. The original target field is 185. Fixed source/mask edge bands and brush bounds are declared without calling the production sampler for expected pixels.

An actual Mask → Invert action reveals the old repair on the right while hiding its donor. The entire copied donor array must remain unchanged and the old armed graph must become invalid. Clone previews and applies a different donor point at (10.5, 16.5), now wholly white; the preview must not change document or history. Heal re-arms and draws a disjoint stroke whose zero texture residual produces stored gray 80 and unchanged output. The fixtures check source and target identity, unchanged siblings and Group tree, single-step history/revisions/save target/selection, Undo/Redo, real named reopen, decoded PNG pixels and exact original bytes.

## Finite batch

The four new methods and four existing masked-donor/nested/Heal-tone controls are pinned in STATE.json. One batch on API 29 (256m heap) and API 35 (192m heap) will use the frozen scoped wrapper and six runner blobs. JVM, build and matching signed app/instrumentation checks remain required. No runtime verdict exists yet.

## Review ownership and next action

The bounded fixture author `/root/p09_fixture_plan` completed the common fixture and its exact transfer. Root verified the four chunks and complete file by UTF-16 FNV and exact readback, traced the production and history paths, and authored the small admission and nested-guard changes. A different helper, `/root/p09_source_review`, is reviewing the whole candidate before dispatch. Its independent verdict will be appended here.

Sol owns shared changes, Standard integration and merge. The handset APK remains held. This bounded workflow does not close the wider P09 family, physical capacity, full integrated qualification or owner gates.

## Independent source verdict and dispatch

**CLEAR** from `/root/p09_source_review` for the complete candidate `93ba4c6f20e67e5c9e80196c70fda04f0096ff29`. The reviewer independently verified the one executable admission change, retained original-tree/source/geometry/opaque/budget guards, both superseded expectations, current UI labels and dock/readiness helpers, history/publication/restore behavior, native Group geometry and all independent pixel values. No source or fixture correction and no broader test expansion was requested. This is static review, not runtime qualification.

Scoped [run 48453349451](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48453349451) attempt 1 started from check `7cda7a825781e110937e489d5fad5209c4e791a4`, tree `d95b073beaf5e52e568f229313f06d6726439dc1`, with the reviewed application as its sole parent. Wrapper blob `9273079c80123fd7dfae7a3576e9aa301bf6e4b7` differs from the frozen reference only at lines 1, 5, 12, 13 and 100 for the name, branch, exact app/tree and eight selectors. All six frozen runner blobs and 100644 modes match; the complete check-tree diff is confined to these seven files. Root verified the live check ref, actual push-event head, parent/tree and exact wrapper readback. Initial input job `148834882727` has passed source-pin and selector-mode checks; build/JVM/signature and emulator verdicts remain pending.

Independent **BINDING CLEAR** from the same source reviewer separately confirmed the actual app/check trees and sole parent, exact seven-file delta, five wrapper binding lines, all eight selectors, API29/35 matrix, preserved identity/signature/failure gates and six frozen 100644 runner blobs against reference check `9d0d511f888c87f4f3bb7a43e1e1fd1a25dcddda`. No mismatch or correction was required.

## Build milestone

Input job `148834882727` passed with executed `:app:testDebugUnitTest`, application/instrumentation compilation and signing commands. Its decoded log records `BUILD SUCCESSFUL in 4m 5s` and `72 actionable tasks: 72 executed`. Input artifact `16356509731` is 210,919,652 bytes with GitHub ZIP digest `c75a5c7f378d871ebb3ff02c0fae8f84b488159ac3877a1bd0adb3816a136e1c`; independent download/byte/signature receipt verification remains pending. API29 job `148837350371` and API35 job `148837350348` have verified the exact shared APK pair and are running the selected workflows. No Android verdict is claimed at this milestone.

## Scoped result and signed/raw verification

Run `48453349451` completed successfully on its first attempt. API29 passed **8/8**, 163.597 seconds; API35 passed **8/8**, 212.088 seconds. Each has zero failures/errors/skips, exactly eight expected raw starts and completions, matching JUnit identities, and all required zero exit proofs. API35's durable guest terminal is also zero.

Root downloaded all three archives and verified their exact byte counts/SHA-256, ZIP CRC and unique entries; independently hashed the actual app and instrumentation APK bytes against their manifest; checked the matching single v2 signature reports; and matched each tier's source/tree/selectors/API/heap/install records to that same signed pair. Exact IDs, ZIP/APK hashes, signer digest, per-method outcomes and timings are in RECEIPTS.json. No application or fixture failure occurred in this batch.

## Current-base preparation

Sol merged #322 during the scoped run. Its verified main commit is `fb4f5e0ab25ff27ad534256d89852bd971a82723`, tree `b3bfed5aa884ec58b871f3f2c13e8b14ab2262df`, with the original P09 base as first parent. The seven later changed paths are confined to the five Regular Batch source/test paths plus its two canonical receipts. Root prepared `c8011dd95065344861057d96628cabd39d0183e1`, tree `7cce704c716d5adbc7ecdd4d322d74aec6e390b4`, on `gpt/pro-target-mask`, with the qualified app and current main as ordered parents. Every one of 1,056 leaves preserves current main except the identical three qualified Pro blobs, including unchanged modes/types. This preserves both lanes' history and source. A bounded independent review of the later Regular changes and P09 evidence reuse is pending. Standard PR qualification and Sol's merge remain required; the scoped receipts stay bound to their actual immutable build source.

## Current-base reuse verdict

Independent **CLEAR** for current-base preparation `c8011dd95065344861057d96628cabd39d0183e1`. The reviewer compared all 1,056 leaves in all four relevant trees and inspected the complete four-file R12 production diff and its changed instrumentation fixture, including actual entry points and the output boundary. The new fields originate in Regular Catalog Batch selection, freeze into its OutputPlan/journal and enter its private native-precision writer preparation. The Regular batch store is separate from Pro persistence. Pro PNG export remains the unchanged `ProRaster.renderOutput` → `ExportSizing.layout` → `ImageExportWriter.write` path. The eight P09 methods/harnesses, source assets, Pro/GIF dependencies, shared raster/export implementation and all build/fixture inputs are unchanged. No material invalidation or scoped rerun was found. The existing 8/8 per-tier receipts remain attached to their actual qualified source `93ba4c6f20e67e5c9e80196c70fda04f0096ff29`; this does not assert that new combined APK bytes are identical. Standard PR CI and Sol-owned merge remain required.

## Standard PR gate started

[PR #323](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/323) uses the next available Pro-priority Standard slot explicitly confirmed by Sol in #251 comment 7572637293. Root verified no open PRs and freshly checked both base and feature refs before creating the PR. The PR has exactly three changed paths, head `c8011dd95065344861057d96628cabd39d0183e1`, base `fb4f5e0ab25ff27ad534256d89852bd971a82723`, and no conflicts. READY is posted in [#251 comment 7572742735](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7572742735).

[Standard 48455876595](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48455876595) is in progress, attempt 1, pull_request event. Verify job `148843694682` is building/testing. The synthetic commit `80a4951d0b0a35b6a8bc448c4bfd2d7d989f874f` has prepared tree `7cce704c716d5adbc7ecdd4d322d74aec6e390b4` and current-base/feature parents in that order. The two full Android jobs are skipped under their unchanged workflow_dispatch-only conditions; they are not additional Android qualification. The verified scoped run above supplies the eight-case per-tier proof. Sol owns the merge after Standard/exact-source verification.

## Standard and final Sol merge verified

[Standard 48455876595](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48455876595) passed on attempt 1. Verify job `148843694682` checked the actual synthetic commit `80a4951d0b0a35b6a8bc448c4bfd2d7d989f874f`, tree `7cce704c716d5adbc7ecdd4d322d74aec6e390b4`, with ordered parents `fb4f5e0ab25ff27ad534256d89852bd971a82723` and `c8011dd95065344861057d96628cabd39d0183e1`. Root checked the completed job log: JVM tests executed, app and instrumentation assembled, 72/72 tasks executed, BUILD SUCCESSFUL in 4m53s, app v2 verification passed with one signer. The two full Android jobs were skipped under the unchanged workflow_dispatch-only conditions. The scoped 8/8 API29 and 8/8 API35 receipts remain the runtime evidence against their actual signed input pair.

Standard artifact `16359462278` (`gz-editor-pro-debug`) is 35,043,939 ZIP bytes with SHA-256 `ada3cc412c0e2954e1075d4e9b20f2b9756f4a4efaf0e977d5c0a7043023047d`; GitHub metadata matches the upload log. It was not independently downloaded or promoted. The handset APK remains held.

Sol merged [PR #323](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/323) at `2026-12-10T02:29:34Z`. Actual merge/current main `e854dc74869b26a81dfcbcbaadbf63ffe3a9be83` has the exact prepared tree and ordered base/head parents above. Independent final verification is CLEAR: the complete recursive tree has 1,056 leaves, all three qualified Pro blobs remain exact, root AGENTS remains `74f451e080f4fe964e7be28a1f99fd8b6723a4a0`, and canonical CI remains `82c3788c5248ace8419e2e143f344586e0931b76`. [Sol's confirmation](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7572879670) records the same identities and releases the Standard slot. Root separately read the merged PR and Sol's confirmation.

The assigned masked-target-Group workflow is complete. This does not close the wider P09 family, physical capacity, full integrated qualification, usability/accessibility, provider/RV5/B2/F03 or owner acceptance. G01 #320, both lanes' previous commits and receipts, original assets, halt branches and historical failures are preserved. Sol's independent R10/R11 work continues under its own receipts.
