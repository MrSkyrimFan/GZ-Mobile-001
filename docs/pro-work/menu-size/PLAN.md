# Source-aware Image size availability

Assignment: #251/7665434777; implementation claim #251/7665686267 after inverse feature PR #397 was submitted.

Frozen base: 924bd7717a20024df05e4ed5db997ec3577e78fa, tree be387b5c3cc40be6fa0d644f36142335de981c34, parent actual #396 b6c2a015b8b521cdf595c9cf46b67774503996e3.

Three owned Pro leaves: ProImageSize.kt (b956557b43307134caff875a9ef3afbe2ec1513e), AndroidProAdvancedTransformTest.kt (5484f3f33bd248a4f5a5a4dc0ac3b4a2f8ac920f), ProCanvasExtentTest.kt (6d8cbb9f2569e00fa4bfd9c37c21b235c46d6366). Source, check and notes stay separate. No shared/canonical paths.

The current menu tries the smallest proportional grid and one-step enlargement only. At the 4096 cap a 256 source retains its full decoded dimensions at the effective midpoint. The fallback is eligible ordinary root inverse positive-Feather only: validate/budget guard, compute effective output, exact ratio multiplier, cache source decode metadata, bounded ceiling-halving, require fully contained photo-pixel window and a strict decoded-pixel reduction. At most one additional existing full downsample admission. No source I/O or full preview, no exhaustive grid search. Existing successful probes and Apply remain unchanged.

Two new selectors only: ProCanvasExtentTest#imageSizeAvailabilityFindsSourceAwareInverseReductionAtTheCap and AndroidProAdvancedTransformTest#imageSizeMenuFindsAnInvertedFeatherReductionFromA4096Canvas. Guard proves both shapes, capped probes/intermediate, exact ratio, real 4096 canvas/256 source midpoint trap, floor/no-full-pixel/native-zero/unsupported/invalid/budget refusals. Mounted route uses actual ActivityManager export budget, source decode256 to125 for independent128 request, bounded literal translated native reference samples, native/PNG parity, Cancel/stale callback, one history, Undo/Redo, named reopen and originals. Existing qualified inverse and positive methods remain unchanged and retain their own evidence.

Root owns combined review and sole signed run evidence; p11_model owns model, p11_ui guard, p11_mounted mounted test. One focused signed API29/35 pair after source preflight. Each new pair binds to its own archive signatures, exact hashes/packages/source/tree/selectors/raw/JUnit/exits. Record discovery request start before lookup and maintain per-run last-request timestamp at 3–5-minute cadence. Preserve failure before any retry; no repeat gates or duplicate dispatch.

Intake cutoff05:00UTC Dec13. Sol alone Standard/integration, Lance acceptance, handset HELD.
