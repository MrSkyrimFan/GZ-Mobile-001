## Why this change is needed

An eligible isolated Group can render a feathered Freehand mask, but Clone and Heal currently refuse that photo as a sampled donor. This change lets an unmasked photo use that rendered contribution with Current and below or Visible sampling.

## What changes

`ProCloneStackSample` adds `LASSO` to its existing explicit feathered-shape admission. Rendering, original-source ownership, native placement, precision restrictions, opaque capture and memory budgets stay in force.

`ProMaskedDonorTest` adds eight mounted workflows: Clone/Heal × Current and below/Visible × normal/inverted Freehand. A literal asymmetric contour and an independent native Path oracle distinguish its sloping feathered edge from its bounding rectangle. The two sampling modes produce distinguishable expected colors. Checks cover the off-contour bounding-box point, partial coverage, exact stored donor bytes, real Invert action, donor-mask edits, frozen repair and named reopen, explicit Clone resample, Heal rearm, Undo/Redo, independently decoded PNG and unchanged original bytes. Source-mutation cancellation and existing opacity and memory refusals remain covered.

Four inherited helpers that refused valid feathered Lasso now assert admission. Their twenty affected Rectangle, hard-mask and Ellipse workflows are included alongside the eight new workflows.

## Qualification

- Signed application: `47bd3fe0c158dc7c653af6fedf64fcd1286a164d`
- Application tree: `3b5e5e9dab8739bcd61cbfbc61202178bd66604e`
- Check: `d4e6aa650973194ce21a68c2f96ed656cfd40df9`
- [Scoped run 48712496839](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48712496839): attempt 1, **28/28 on API29 and 28/28 on API35**, zero failures, errors or skips.
- JVM, APK assemblies and signing checks passed. Independent source, geometry, fixture, complete app/check binding, actual-APK signer and raw-receipt audits are CLEAR.
- API35 used one permitted stock-launcher recovery before instrumentation; each selected method executed once.
- [Immutable qualification receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/22b89df7ec3f2bbc5ed52803d1fbba61dbd281dd/docs/pro-work/p09-lasso/QUALIFIED.md).

## Integration binding

Prepared READY is `0d01cf6c0348ebd32dad49d81db389e59455b892`, tree `591c7d8646a3fd03c59225b202e72c487b331453`, with sole parent actual #359 main `d9b69cf08918b2a0ea2f612d5912d50044496cb3`. Exactly the two qualified Pro blobs differ. The corrected Vertical Upright guard is retained.

If #360 merges first, its reviewed candidate tree is `8a3c6a3f4f3b64af56ad70f8eec2b29b68c8bc62`; overlaying the same two Pro blobs yields `eeee8bd55a155810a6cf2d1cf9b00734b20bd3d7`. The actual merge must be verified before refreshing the PR head. Canonical evidence additions require their own explicit delta review. Runtime remains credited to the signed source above.

The final exact PR head, Standard checkout/result and actual merge receipt belong to Sol's serial integration step. At the interval handoff, #360 occupies Standard and the next eligible slot is reserved for Pro. This text is prepared for that slot; it is not a claim that Standard or the Freehand merge has completed.

Rectangle and Ellipse receipts retain their original attribution. Broader P09 and physical-device capacity remain open. The handset APK remains held.
