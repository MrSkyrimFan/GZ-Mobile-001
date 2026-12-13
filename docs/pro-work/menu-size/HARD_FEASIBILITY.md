# Source-only feasibility — inverted hard Rectangle/Ellipse

**Closeout instruction:** #251/7666047973. Frozen #399 head `2c7f9bbb7611e549291f595b47f21cfbcf38be56`. No product/test edit, native execution, new run, reservation or helper was made for this finding. Implementation requires a fresh assignment.

## Native semantics and present constraint

At model blob`3fdfcdf111a1f0b31573ef03ef2c086ee75d6f08`, `supportsAnalyticReduction` still accepts the zero-Feather branch only when not inverted. The hard positive `hasAnalyticSample` intersects the photo with the mask interior, choosing an interior/nearest-Ellipse-center sample; its hard return checks the previous grid. Removing the inversion gate alone would therefore use the wrong visibility witness.

Native renderer blob`0a2e8de57c26cd3d683cde2d11c706ab129dabb6` gives the relevant distinction: zero Feather produces no Feather bitmap; `clipMask` projects the analytic path and calls `Canvas.clipOutPath(path)` for inversion. The ordinary hard image branch saves the canvas, clips, and draws the placed photo directly with anti-alias/filter paint, rounded/clamped layer opacity and Normal/SRC_OVER. It does not restore opacity through the feather branch's isolation layer. `ProTools.kt` blob`eb87ce5ffc5c34a21729161deea5e89ca24e4896` constructs native Rectangle/Oval paths and applies the stored anchor transform.

**Do not substitute FeatherCoverage, a zero-radius blur,255-minus-positive-alpha, or an analytical center complement for that native hard clipping operation.**

## Bounded candidate

Source review indicates a narrow route is feasible, subject to fresh signed native proof. Keep one ordinary Normal root photo, attached aligned Rectangle/Ellipse, all current precision/graph/source/resource exclusions, and a real source-decode decrease. Derive the fully contained photo-pixel rectangle with ceil(left/top), floor(right/bottom), clipped to the output and verified by the existing source projection/half-open ownership check.

Probe at most its four corner pixels on each current and proposed effective grid. A reusable tiny native tile could replay the **full-grid projected path**, translated by the candidate's integer pixel origin, using clipOutPath and an opaque photo proxy with the actual direct paint opacity. Build the path with the original grid dimensions before translation; calling the existing private clipMask against a1×1canvas would incorrectly rebuild it at1×1. Require a positive native result on both grids, otherwise conservatively refuse. No source decode/full preview is needed in the predicate. This is an existence-witness proposal, not an exhaustive visibility or source-alpha guarantee.

The capped menu would also need narrowly scoped metadata discovery for this new hard case: the current fallback explicitly requires Feather>0. Preserve the original successful probes and one-extra-admission bound.

## Decisive future control

For an opaque256² original, alpha128/255, source-following attached inset mask (.5×.5 at the canvas center), photo x=.375/y=.5/scale.75 and256→128 output, the existing decode policy predicts250²→125². Full photo pixels(24,128) and(12,64) lie well outside both inset shapes and should retain native direct opacity; this is **not yet measured**.

Pair it with a centered scale.5photo enclosed by a full-canvas inverted hard Rectangle or Ellipse. It still predicts a genuine166²→96² decode decrease, but the entire photo lies inside the cut-out, so both native outputs must remain empty and reduction must refuse. This distinguishes native exterior visibility from sampling reduction and catches reuse of the positive interior probe. Fractional-photo/no-full-pixel and low-opacity controls must use hard native clipping semantics rather than inherit Feather calibration.

## Inherited assertions and minimum paths

Three currently qualified methods in `ProCanvasExtentTest.kt` blob`9e5fac1f66f2fe46d2e39f3b9f84d8b0bbe63f70` contain blanket root-hard-inversion refusals:

- `featheredRootReductionRequiresNativeCoverageAndARealDecodeReduction`: “Hard inverted mask”.
- `invertedFeatheredRootReductionRequiresNativeExteriorAndARealDecodeReduction`: “Hard inverted contour”.
- `imageSizeAvailabilityFindsSourceAwareInverseReductionAtTheCap`: “Hard inverted mask”.

A fresh assignment must explicitly reconcile those assertions with the admitted case while retaining independent empty/opacity/owner/geometry refusals and their original receipts. Preserve the positive hard-mask path and existing mounted evidence.

Minimum Pro-owned implementation/qualification paths are `ProImageSize.kt`, `ProCanvasExtentTest.kt`, and `AndroidProAdvancedTransformTest.kt` (current mounted blob`d07a7d990976408f0d2ba98712fb0825366c3d80`). Existing raster/projection code can remain read-only if the bounded witness accurately replays its native operation. No shared-path blocker is established. Actual hard clip/tiny-tile rounding, both-grid pixels, menu reachability, history/reopen/PNG/originals remain **unqualified**.
