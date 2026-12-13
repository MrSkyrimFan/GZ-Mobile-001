# P04: proportional Image size reduction with a feathered root photo mask

## Authority and current state

Astra assignment [7663863925](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7663863925). P11 PR #389 was submitted first; P04 source claim is [7664066531](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7664066531). Base actual #388 1fe867cc0d643d9a2951ede113e4ef60ce21bb54, tree 08a1bcd06a1316417f56bd91a7c5dbb35480ba33. Same interval, new intake closes 03:15 UTC December 13. P11 corrections stay first priority. Sol owns Standard, shared paths and integration. Lance owns acceptance. Handset held.

## Design boundary

Add only one ordinary root photo with an attached, non-inverted, axis-aligned Rectangle or Ellipse with positive feather. Keep existing hard-mask, group, clipping, projected/precision, enlargement, geometry, source, resource and cancellation contracts. No UI, codec or shared change is planned.

A real lower source decode is required before testing contribution. Sample the same existing native feather kernel through ProRaster.FeatherCoverage and multiply coverage by rounded opacity using the existing alpha arithmetic. Require a positive finite witness on current and proposed output. Do not intersect the hard aperture: feather spill can contribute outside it. Confine candidate centers to the actual photo pixel-center domain. A failed finite witness is a conservative refusal, not a claim of exhaustive scanning.

Existing FeatherCoverage owns an ALPHA_8 band width × min(height,128), a row array and native filter scratch. Recycle with use. At the existing 4096 maximum edge, the explicit band holds at most 524,288 bytes and a width row is at most 16,384 bytes; this is not a total native memory claim. Eligibility must not decode a source, scan every image pixel or allocate a full artboard bitmap.

## Decisive evidence planned

Two new mounted shape workflows use actual Image size controls and enabled canvas readiness. Record actual source bitmap dimensions before/after, keep source and all editable coordinates exact, verify Cancel and one atomic Undo/Redo step, save/unmount/real named reopen, then actually adjust Feather and Undo. Independently draw literal Rectangle/Oval geometry and native BlurMaskFilter into a test oracle; do not call production coverage or projected-path helpers for expected pixels. Compare fractional edge, interior, exterior and spill pixels in native and decoded picker PNG, plus exact original bytes and prior named state.

One focused model method proves strict positive contribution versus rounded-zero, empty/outside, hidden/zero opacity, real-decode floor, ratio and pixel bounds, attachment and unsupported graph/precision refusals. Existing controls remain separate. Before changing rejection inputs into success fixtures, validate all inherited fields against remaining guards, following Astra7664047518.

Group only affected methods in one signed API29/35 input. Root alone owns receipts. Preserve original failure before any affected retry. Keep source, verification and notes branches separate; no PR until READY, current-base applicability, Sol acknowledgment and immediate full board/holds/open-PR/main/head check.

## Next safe action

Source work is in progress on three disjoint private branches; no application/check branch or accepted run yet. Collect exact leaves, review and assemble before dispatch. Do not recreate or repeat P11 #389 or Sol's Standard.
