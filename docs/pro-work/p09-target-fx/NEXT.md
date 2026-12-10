# Preparatory P09 audit — masked donor leaves

This is a read-only next-work finding, not an active source claim, dispatched test or qualified feature. Complete the current Group-point-effect PR #328 handoff first. Live scope remains the canonical P09 wider editable repairs row and #251.

## Concrete unsupported user workflow

A user puts an existing Rectangle, Ellipse or Freehand selection mask on a photo inside an otherwise eligible isolated Group, selects a different eligible unmasked repair target, and chooses Current and below or Visible for Clone/Heal. Current source rejects the individually masked participating photo inside a Group, although an equivalent flat masked photo can already participate.

Independent audit used feature17c0238179f9133f92911d2e50031b2ec2845fc4/tree27553f24384a6e4cd49ead7d0d8576add83c6d48, with sampler blobf631e5f7a8545364d4ba0b8e227f8b64c4a7d881. Those three qualified Pro blobs are unchanged in current78635cb78e4875c0f0a5fb9d765429ae8caaa584. The specific remaining scoped-participant guard is `participant.mask != null` in ProCloneStackSample.prepare. Actual scope controls derive availability from that prepare result.

## Narrow candidate and prerequisites

Likely owned paths are `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt` and `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt`. Admit only the existing geometric selection mask on a donor leaf. Keep the selected target's own mask refusal, painted/compound masks, attachment/subject masks, transformed targets, spatial/unsupported effects, graph/source/opaque-area fences and all capacity budgets. No shared dependency was identified by the audit; this must be confirmed against the next verified main before claiming files.

Existing ProRaster blob0a2e8de57c26cd3d683cde2d11c706ab129dabb6 supports hard and inverted geometric masks and ordinary positive Feather. Group scratch already accounts for two simultaneous Feather/layer surfaces and ancestor Groups; preserve the32MiB cap. Do not claim Feather without its distinct pixel and unchanged-budget evidence. Full participant-layer comparison retires an armed graph when the donor mask changes even if the source tree itself is identical.

## Necessary observable evidence for any future implementation

Use an actual donor Mask→Invert action, distinct lower/upper contributions for the two sampled scopes, independent whole-donor and exported-pixel witnesses, unchanged complete saved donor arrays, explicit Clone resampling or separate Heal rearm, exact Undo/Redo and named reopen/source custody. Check old armed graph retirement on a changed donor layer with the same tree, transparent sampled-neighborhood refusal without history/document change, and a Feather footprint exceeding the unchanged scratch cap. Trace the nearest passing public mask/editor fixture before dispatch. No new method, source edit, CI run, public ACTIVE claim or P09 family closure has occurred for this preparatory finding.
