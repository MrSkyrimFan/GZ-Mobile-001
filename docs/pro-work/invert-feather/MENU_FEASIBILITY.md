# P04 Image size availability — source feasibility

Assignment: [7665224476](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7665224476). Acknowledged 7665338710; immediate limitation flag 7665355357. This is a separate source-only review. No menu source was changed and no new check was launched for this assignment. The inverse guard retry remains independent.

## Exact inputs and authority

Model candidate `40390a061e083b73d038cd989bbc027ce6041601`, tree `c51af849ec7f7acd3c1b568773a8f7a794e9c1bf`; its production is unchanged in corrected guard app `952ccdd6caef6e95af7718017c5d83e9d693e031`. Root reviewed model, actual menu/budget calls, pixel-size bounds, decode budget and decode-size functions; p11_model performed an independent complete source feasibility review. Exact files/blobs are in STATE.json. Sol owns shared paths/Standard/integration; Lance acceptance; handset held.

## Concrete capped counterexample

Use the already mounted ordinary 256×256 source/canvas with photo x=.375, y=.5, scale=.75, Normal opacity128/255, and attached inverted Rectangle or Ellipse centered .5,.5, diameter .5, Feather .05. Keep the exact neutral edits, single root, original metadata and source setup. Cap the model budget at65,536 pixels.

canResize probes only the integer ratio step1×1 and enlargement257×257. At1×1 the photo frame is x=0…0.75,y=.125….875, giving an empty fully contained inverse photo-pixel window (left=0,right=0;top=1,bottom=0). This refusal does not depend on unknown native alpha. Enlargement exceeds the cap:66,049>65,536. Thus canResize is false.

Direct128×128 preserves the exact previous/proposed effective grids of the existing mounted case under its1,000,000 budget: both budgets retain256 and128. Subsequent native/decode/graph validation receives the same values. The applicable original49061567148 raw receipts prove both mounted inverse methods succeeded on API29/35 with actual250×250→125×125 decoding. Transferring that direct-admission result across these two budgets is source applicability reasoning, not an additional execution of the capped call.

The real menu uses GeometryMath.safeExportPixels(ActivityManager.memoryClass). Its minimum attainable value is2,097,152, so257² is allowed even on the smallest budget. The current256→128 mounted route remains available through the existing enlargement probe.

## Real edge-cap mechanism and measurement boundary

At4096×4096 the same inverse inset has an empty1×1 witness. The other probe4097×4097 always exceeds ProMath.MAX_EXPORT_EDGE4096. Therefore canResize returns false for this geometry at every actual device budget without considering intermediate targets.

For an ordinary opaque4096×4096 source, independent calculations from the reviewed source give:

| Memory class MB (example, not observed) | Device pixel budget | Current effective square | Legal target square | Metadata source decode |
| --- | ---: | ---: | ---: | --- |
| 128 | 3355443 | 1831 | 1024 | 1785 → 998 |
| 256 | 10066329 | 3172 | 2048 | 3093 → 1997 |
| 512 | 23488102 | 4096 | 2048 | 3464 → 1997 |

These targets retain exact integer aspect ratio, fit both limits, lie below the current effective export, reduce source sample counts and have nonempty full-pixel witness windows. Their native inverted coverage/opacity must still be measured; source geometry does not replace the native proof. The512 MB case's previous decode is capped by the existing12-million-pixel source limit.

A4096 canvas with the existing256 source can also target128, giving metadata256→125 under every actual device budget. This can exercise the actual menu edge limit without requiring a large source bitmap. No actual test device memory class, mounted4096 result, real large-grid decoded bitmap or native admission is claimed here.

## Smallest bounded correction proposal

Keep the two existing successful probes. Only if both refuse, compute the current effective output with existing edge/pixel limits. With reduced integer ratio step(sx,sy), let:

    m = min((effectiveWidth - 1) / sx, (effectiveHeight - 1) / sy)

If m>=1, try one distinct intermediate multiplier(m+1)/2 using the existing full downsample validation. This chooses128 for the capped256 square,2048 for an uncapped4096 square, and adapts to a memory-limited effective output. The menu enables only when that unchanged validation returns Changed. Apply remains authoritative with its existing document/workId/revision ownership checks.

This adds one bounded native witness candidate only after current probes fail. It does not decode a source, create a full preview, scan source alpha or relax any eligibility/resource rule. It remains conservative: one midpoint does not promise to discover every possible admitted grid.

## Decisive next checks if implementation is assigned

1. Both existing inverse shapes: capped65,536 case has direct128 Changed, old canResize false, corrected canResize true.
2. Actual mounted4096 canvas: record device memoryClass and computed budget; show enabled Image size; Apply a legal intermediate target with real decode decrease, native contribution on both grids, independent PNG, atomic history/reopen/originals.
3. Preserve empty exterior, no full pixel, rounded-zero contribution, no decode drop, hard inversion and unsupported geometry/ownership; retain stale Apply refusal.
4. Preserve exact ratio and budget refusal; no exhaustive visibility claim.

This follow-up was source feasibility only. Implementation and a new signed check await an explicit bounded assignment in #251.

## Root applicability addendum — midpoint scope

The optional4096-canvas/256-source example is a valid additional reachability limitation, but it is **not a passing acceptance case for the single-midpoint proposal**: at the midpoint under actual device budgets, the256 source already fits the decode budget, so no source sampling decrease occurs. Direct128 can still reduce it. Use the sufficiently large-source examples to qualify the minimal midpoint correction, or explicitly assign a separate bounded decode-aware candidate if the small-source case must also be covered. No exhaustive discovery was promised, and no new menu implementation or check has been authorized.
