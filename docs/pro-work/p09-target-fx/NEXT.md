# Preparatory P09 audit — masked donor leaves

This is a read-only next-work finding, not an active source claim, dispatched test or qualified feature. The current Group-point-effect PR #328 handoff is complete and merged at `a23f648afd4cd25401c2ac26db7b1c8d678639e5`. Live scope remains the canonical P09 wider editable repairs row and #251.

## Concrete unsupported user workflow

A user puts an existing Rectangle, Ellipse or Freehand selection mask on a photo inside an otherwise eligible isolated Group, selects a different eligible unmasked repair target, and chooses Current and below or Visible for Clone/Heal. Current source rejects the individually masked participating photo inside a Group, although an equivalent flat masked photo can already participate.

Independent audit used feature17c0238179f9133f92911d2e50031b2ec2845fc4/tree27553f24384a6e4cd49ead7d0d8576add83c6d48, with sampler blobf631e5f7a8545364d4ba0b8e227f8b64c4a7d881. Those three qualified Pro blobs are unchanged in current78635cb78e4875c0f0a5fb9d765429ae8caaa584. The specific remaining scoped-participant guard is `participant.mask != null` in ProCloneStackSample.prepare. Actual scope controls derive availability from that prepare result.

## Narrow candidate and prerequisites

Likely owned paths are `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt` and `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt`. Admit only the existing geometric selection mask on a donor leaf. Keep the selected target's own mask refusal, painted/compound masks, attachment/subject masks, transformed targets, spatial/unsupported effects, graph/source/opaque-area fences and all capacity budgets. No shared dependency was identified by the audit; this must be confirmed against the next verified main before claiming files.

Existing ProRaster blob0a2e8de57c26cd3d683cde2d11c706ab129dabb6 supports hard and inverted geometric masks and ordinary positive Feather. Group scratch already accounts for two simultaneous Feather/layer surfaces and ancestor Groups; preserve the32MiB cap. Do not claim Feather without its distinct pixel and unchanged-budget evidence. Full participant-layer comparison retires an armed graph when the donor mask changes even if the source tree itself is identical.

## Necessary observable evidence for any future implementation

Use an actual donor Mask→Invert action, distinct lower/upper contributions for the two sampled scopes, independent whole-donor and exported-pixel witnesses, unchanged complete saved donor arrays, explicit Clone resampling or separate Heal rearm, exact Undo/Redo and named reopen/source custody. Check old armed graph retirement on a changed donor layer with the same tree, transparent sampled-neighborhood refusal without history/document change, and a Feather footprint exceeding the unchanged scratch cap. Trace the nearest passing public mask/editor fixture before dispatch. No new method, source edit, CI run, public ACTIVE claim or P09 family closure has occurred for this preparatory finding.

## Bounded fixture plan retained after current completion

Independent fixture planning recommends a first slice limited to **hard analytic donor masks**, with an explicit positive-Feather refusal. Removing the entire geometric-mask guard would admit positive Feather too; that wider behavior needs its own intermediate coverage and unchanged scratch-budget evidence. This proposed subdivision does not close or reduce the wider P09 requirement, and no admission predicate has been implemented.

Use one 64×64 artboard, isolated Group opacity1, and four native-aligned photo children: index0 full opaque fallback gray50 on rows15–17/gray200 elsewhere; index1 donor64×32 at y=.25 gray200 on rows15–17/gray100 elsewhere, with a hard Rectangle mask showing its left half; index2 selected full target transparent above32/gray80 below; index3 upper64×32 at y=.25, uniform gray140, opacity.4. Build the donor mask through existing ProToolMath.applySelection with center(.25,.25), width.5, height.5, canvasAspect1 and feather0. Both sampled scopes then have a distinct witness.

Reuse the existing mounted editor, actual Save/Open, independent PNG decode and history harness. Four cases would cover Clone/Heal × Current and below/Visible. Original donor point(8.5,16.5); first stroke(26.5,48.5)→(38.5,48.5); replacement Clone point(10.5,16.5); disjoint second Heal(44.5,56.5)→(54.5,56.5).

| Witness | Below before | Visible before | Below after Invert | Visible after Invert |
| --- | ---: | ---: | ---: | ---: |
| Donor stripe, row16 | 200 | 176 | 50 | 86 |
| Donor side, row14 | 100 | 116 | 200 | 176 |
| Stored Heal center | 120 | 104 | 20 | 44 |
| Stored Heal side | 40 | 56 | 140 | 116 |

Visible composition is .6×lower + .4×140. Heal uses original target80 and a five-row donor mean; fresh Visible center after inversion is80+86−(3×86+2×176)/5=44. Target repair centers lie below the donor/upper photos, so rendered centers equal stored values. Keep alpha255 and ±1 channel tolerance. Full output's top left stripe/field is176/116 before inversion, top right86/176; these fields swap after inversion. Bottom outside repairs stays80. Declare x30…33 and y30…33 edge exclusions independently.

The actual mask change selects donor row1, opens Mask and activates the visible enabled “Invert mask” chip after scrolling that chip into view. ProAnalyticMaskPanel routes this through changeLayer and changes only layer.mask.inverted; the Group tree remains identical. Assert before.layerTree==after.layerTree and oldArmed.ownsGraph(after,target)==false, while the first stored donor and repair remain exact. During this action the selected layer is donor1, whereas the repair target is2: any copied awaitCommit helper must preserve the selection captured for each operation instead of demanding target2 for every commit.

Explicit Clone replacement changes only the chosen operation; explicit Heal rearm adds only a disjoint new stroke. Preserve preview nonmutation, exact single owned history entries, effect/mask Undo/Redo, actual named reopen/readiness, stable mask/repair IDs, full donor arrays, expected PNG and originals. Before any implementation, enumerate inherited masked-donor negative assertions and replace only those superseded by the stated hard-mask admission. Keep target masks, positive Feather, painted/compound/attached masks, unsupported geometry/effects/graph, source/opaque-area and all budgets refused. Exact admission predicate, mounted behavior, pointer-derived bounds and API29/API35 outputs remain unverified. No feature or runtime pass is claimed for this plan.
