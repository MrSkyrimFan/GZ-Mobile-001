# P04 inverted Feather — source feasibility and interval constraint

## Disposition

**SOURCE FEASIBILITY COMPLETE; NOT IMPLEMENTED OR QUALIFIED.** Astra assignment [7664606394](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7664606394), exact read-only input claim and acknowledgment [7664690800](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7664690800).

The bounded exterior witness is feasible within the existing geometry and explicit allocations. A new native proof is still required. This assessment makes no runtime pass, decoder observation, completed feature, source-alpha or whole-image visibility claim. No inverted source edits, candidate/check branch, CI dispatch, PR or Standard reservation was created.

Positive-Feather [PR #392](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/392) stays frozen and independently qualified. Sol owns its Standard and integration. The same interval closes intake at **03:15 UTC December 13, 2026**. A new candidate must bind actual #392 and then-current roles/holds/shared changes before editing or qualification.

At assessment entry roughly23minutes remained. The comparable positive-Feather run took11m30s from acceptance to terminal success, and complete independent evidence closure followed6m56s later: **18m26s after dispatch**, excluding implementation, review, exact preflight and current-base binding. Inversion adds unmeasured A8/ARGB native parity and refusal fixtures, while #392 is still in Sol's integration path. There is no reliable interval budget for all of those steps and a complete safe handoff; per Astra's explicit fallback, preserve this concrete plan without a speculative run.

## Exact inputs and ownership

Frozen source head **cbe3719e2abc1c13ee066bb7539ad84746baf94a**, tree **c73d5b6f33f841656ea73760a74614a2f79f9756**, parent actual #391 **6135064543801368244e850dba268bcdd4e3bd84**.

| Proposed editable Pro path | Exact assessed preimage |
| --- | --- |
| app/src/main/java/com/greenezone/gzphotoeditor/editor/ProImageSize.kt | 3c8a5ee82c0730e105f77251170d6b37cba6d455 |
| app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProAdvancedTransformTest.kt | e99203765f9a816664e51a9ab25a939f89f934ff |
| app/src/androidTest/java/com/greenezone/gzphotoeditor/editor/ProCanvasExtentTest.kt | cf23f02cdb6c26443731c1c6a82565e4ed0a3dfd |

Read-only dependencies: ProRaster.kt **0a2e8de57c26cd3d683cde2d11c706ab129dabb6** and ProPaintedMaskProjection.kt **bf56cfe06e0eb4025f914317a5cfa8742cbfb84d**. No shared or canonical files are proposed.

Finite source reviews completed by p11_model (production/geometry/native lifecycle), p11_mounted (mounted oracle/control/history/custody), and p11_ui (complete validity/refusal inputs). Root independently read the admission, existing witness, native FeatherMaskDrawing/FeatherCoverage, projection, existing positive mounted oracle and superseded guard row. These helpers made no source/branch/workflow/board mutations or CI reads.

## Production change to prepare

The existing common alignment predicate rejects inversion. Move that restriction into the zero-Feather branch:

```kotlin
return aligned && (
    mask.feather == 0f && !mask.inverted ||
    mask.feather > 0f && supportsRootFeatherReduction(document, layer)
)
```

This is a proposed expression, not committed code. Keep alignment's attached Rectangle/Ellipse, zero layer/anchor rotation, absent precision and absent Group-mask requirements. Keep supportsRootFeatherReduction unchanged: one ordinary Normal root photo, no pixel effect, precision PNG, painted/compound mask, Group or clipping. Preserve all existing composition/edit/source/graph restrictions, true sampling reduction, hard-mask and enlargement routes.

Simply removing the inversion guard is insufficient: the current positive witness samples near the mask center, which is concealed in the mounted inverted case.

### Inverted-only full-pixel candidate window

Use only fully contained destination pixels:

```text
left   = max(canvas.left,   ceil(frame.left))
top    = max(canvas.top,    ceil(frame.top))
right  = min(canvas.right,  floor(frame.right))   // exclusive
bottom = min(canvas.bottom, floor(frame.bottom)) // exclusive
```

Reject an empty window. Distinct columns {left, right - 1} and rows {top, bottom - 1} give at most four candidates across two rows. Each full unit footprint lies within the ordinary photo frame, avoiding reliance on a fractional outer photo-edge pixel. Keep pointAt(x+.5,y+.5) and explicit source x/y <1 ownership checks.

Source basis: ordinary unrotated, nonprecision photo rendering passes FILTER_BITMAP_FLAG and draws directly into the photo frame. This is a geometric support argument, not measured native equivalence. **Leave the existing positive-mask window and nine-center selection unchanged.** Do not clip inverted candidates to the selection's hard contour.

Read actual inverted FeatherCoverage. FeatherMaskDrawing initializes white and draws the blurred path with native DST_OUT. Do not subtract positive coverage bytes or complement the final positive output. Retain arithmetic-positive filtering plus the reusable one-pixel native saveLayer opacity confirmation. Require a positive witness at both current and proposed grids after the real sampling decrease.

### Remaining correctness boundary

The eligibility band uses ALPHA_8; the ordinary photo-mask route uses ARGB_8888. Independent signed API29/API35 tests must establish the inverted-band witness agrees with actual masked-photo output at admitted samples, especially the native zero-to-one opacity boundary. Existing positive-Feather receipts do not prove that inverted case.

Finite failure remains a conservative refusal, not proof that the entire image is invisible. This can refuse an image whose only contribution is on excluded fractional-edge pixels, when no full pixel fits, when all four candidates miss contribution, or when the arithmetic prefilter excludes a native rounding boundary. Eligibility continues to avoid source-alpha decoding; the decisive mounted source must be opaque.

## Allocations and work bound

Reuse the existing width × min(height,128) ALPHA_8 band, width-sized IntArray, and one reusable1×1 ARGB opacity bitmap. At4096edge the explicit payload remains524288+16384+4bytes, excluding objects/filter/saveLayer internals. Inversion visits at most2rows/4centers per grid and at most2band redraws; grids run sequentially. All buffers retain existing close/recycle handling. No full-image menu scan, new decode, limit increase or performance claim.

The independent test oracle may render and scan a complete small256/128image; that test-only reference is not a proposal for production eligibility.

## Existing test that must change honestly

ProCanvasExtentTest#featheredRootReductionRequiresNativeCoverageAndARealDecodeReduction has exactly one inverted rejection row:

```kotlin
refused("Inverted mask", document(photo.copy(mask = requireNotNull(photo.mask).copy(inverted = true))))
```

Its complete input is a valid ordinary centered scale1 photo, attached Rectangle/Ellipse width/height.5, Feather.05, source/canvas256², target128², default Normal and neutral edits. That positive-Feather refusal becomes superseded.

Replace only that row with explicit **hard inverted** feather=0f,inverted=true refusal; retain original signed input/receipt and all independent unsupported examples. Continue ProMath.valid assertions before unsupported eligibility checks. The modified existing guard is affected and must be included in the new scoped check.

No other inverted=true input occurs in this test file. Older contributor/joint-opacity/compound/extent examples retain their original scope. Preserve unrelated evidence and avoid a whole-class rerun.

## Independent inverted refusal cases

Use source256², canvas256²→128², centered scale.5 ordinary photo, attached centered width/height1 Rectangle or Ellipse, inverted=true, transparent background, flat or one unclipped root leaf, sourceCanvasSetup and original placement retained. Source metadata predicts a real decode-bound drop166²→96²; assert those bounds and retain actual decoder observation in the mounted case.

- **Empty exterior:** Feather.005 and opacity1. The photo footprint [.25,.75]² sits well inside either contour. Independently establish every native alpha is zero on both grids, then require sampling refusal with the document unchanged.
- **Post-opacity disappearance:** same geometry, Feather.2. Independently establish full-opacity native maximum in1..127 on both grids. Set opacity1/255; independently require every output alpha0 and unchanged refusal. This distinguishes residual mask coverage from a layer whose opacity itself rounded to0.

These native maxima are source-grounded proposed assertions, **not measured passes**. If either is wrong, preserve the original failure and revise only after diagnosis; do not relax the claim.

Reference sequence at each grid: white ARGB coverage; literal full-canvas Rect/Oval drawn using BlurMaskFilter(feather×edge) and DST_OUT; literal opaque photo rectangle [edge×.25,edge×.75]² inside Normal opacity saveLayer; apply mask with DST_IN; restore; scan all pixels and compare actual ProRaster. Do not use production projectedPath, FeatherCoverage or proposed corner candidates as the reference. Add fractional-placement coverage/refusal cases to test the full-footprint boundary.

## Mounted inverse proof

Proposed new methods:
- imageSizeDownsamplesRootInvertedRectangleFeatherWithEditablePixelsAndReopen
- imageSizeDownsamplesRootInvertedEllipseFeatherWithEditablePixelsAndReopen

The existing verifyRootFeatherImageSize helper can gain inverted=false. Preserve positive oracle/assertion blocks in their unchanged positive branch. Reuse source256², photo x.375/scale.75/opacity128/255, attached centered.5×.5 mask and Feather.05. Existing real decode observation is250²→125²; the inverse runs must observe it anew.

Construct the inverse reference on128²: white ARGB mask; literal Rect/Oval(32,32)..(96,96); native blurred DST_OUT with radius6.4; literal opaque photo aperture(0,16)..(96,112); mask viaDST_IN inside Normal opacity128 saveLayer. This preserves inversion→mask→opacity and native rounding. Never complement positive final bytes.

| Sample | Expected discriminator to verify |
| --- | --- |
| 64,64 | Concealed interior alpha0 |
| 12,64 | Visible exterior inside photo alpha128 |
| 32,64 | Fractional contour boundary |
| 28,64 | Soft inverse below hard inverse alpha128 |
| 38,38 | Shape-specific corner; hard Rectangle0/Ellipse128 |
| 100,64 | Outside photo, transparent |

Retain the12.8px wrong-radius reference, exact RGB away from the48px source seam, full native/decoded PNG equality, and preview route. Keep actual Cancel/no-history change, one Apply/UndoRedo entry, unchanged layer/tree/mask/source coordinates, actual named Save and blank remount/Open, saved action-independent source custody, Feather→0 then Undo, and unchanged provider bytes/named originals.

## Proposed affected check scope

Prefer one distinct new inverse native-boundary method, the modified old guard, and the two new inverse mounted methods: **four selectors per API**. Suggested new guard name: invertedFeatheredRootReductionRequiresNativeExteriorAndARealDecodeReduction. Final selector names must be confirmed from actual code.

The two existing positive mounted selectors retain their original3/3signed input. If the helper's positive logic changes materially, include those affected methods; an isolated default=false inverse branch with positive code preserved can be reviewed for applicability without claiming it reran. Do not label the new scope as all previous tests or aggregate unrelated receipts into one run.

## Next safe action on authorization

1. Read current main, complete new/edited #251 holds, open PRs and roles. Bind Sol's actual #392 tree and ordered parents; account for later shared/canonical changes.
2. Reclaim the exact three current preimages and create a separate inverted source candidate. Keep original positive app/check/current/component/notes refs frozen.
3. Implement the narrow admission and full-pixel inverse candidates; prepare independent native guard/mounted fixtures and complete valid-input/control/lifecycle preflight.
4. Check once for surviving inverse claims/refs/accepted runs. Publish one exact source/tree/selector-pinned private check with one owner, unchanged budgets/receipts, and current app/test signer binding to that input's own archived receipts.
5. Preserve any original failure before a bounded correction. Complete per-tier raw/JUnit/required-exit and signed input proof, then return READY with exact current-base preparation.
6. Obtain Sol's slot acknowledgment and immediate full-board/open-PR/main/head clearance before one own source-only PR. Sol owns Standard/merge, Lance acceptance, handset stays HELD.

There is no inverse source or run to recover, cancel, repeat or infer as passed from this interval.


## Subsequent integration binding at interval closure

Positive #392 merged as8cdcfdf5f23244230c5f678d928ea83505b08523, treec73d5b6f33f841656ea73760a74614a2f79f9756, ordered parents6135064543801368244e850dba268bcdd4e3bd84 / cbe3719e2abc1c13ee066bb7539ad84746baf94a. Root bound Sol7664786490 to the complete actual tree and exact three assessed preimages. Thus the positive merge prerequisite is satisfied at closure; future work still must reconcile then-current main and any later shared changes. This did not trigger inverse implementation or qualification. The timing constraint above describes the assessment decision at02:56:26, not a claim that Sol remained unmerged after02:59:30.
