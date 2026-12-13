## Why this change is needed

Two retained Pro photo-perspective tests still reject their original two-ancestor graphs even though the current bounded model admits those exact inputs. This leaves obsolete negative controls in otherwise useful mounted workflows.

## Changes

In AndroidProAdvancedTransformTest.kt only:

- Keep the cropped-photo graph with two isolated ancestors and its owned Group mask as an explicit accepted control. Add a unique third ancestor for the separate masked-ancestry refusal.
- Keep the feathered-photo graph with two isolated ancestors as an explicit accepted control. Add a unique third ancestor for the separate feathered-photo refusal.

The complete graphs were checked against current model admission before editing. All other statements, method bodies, pixel tolerances, native format assertions, mounted actions, history, named reopen, output checks and original-byte comparisons are unchanged. No production behavior or resource limit changes.

## Qualification

Independently verified the one signed app/test pair from run49152203787, attempt1, exact check3e7d57cefb5958e5b2a28ea49127dd6aea90f8b0 and appb382e16c0780f572520ba44d1e4c65b810702588/tree944d9d61a9ac131977ca2efbab0d18b88692bde4. Both affected mounted methods passed on Android10/API29 and Android15/API35: exact2/2 raw starts/completions and JUnit cases per tier, zero errors/failures/skips and all required exits zero. Archive hashes, each APK's own signature receipt, binary packages and full APKv2 cryptography independently match.

Retained P06 evidence, including the frozen-mask Reset correction, remains scoped to its original signed inputs. The new depth2 positive controls prove model admission, not a new mounted depth2 rendering permutation. Physical performance/capacity, owner acceptance and handset delivery remain separate.

## Integration

Prepared head b7147cc6a7381c7f35c58abc9bee2513deea0f8e, tree 3909deb1022994851c998c132b8a4c4e179b01c7, on actual #408 9a1f5da250b517de99b0a3caffa5c0e713bd03de, carries only the identical qualified test blob. Full-tree and scoped Collage-dependency review preserve all four #408 changes. Slot acknowledgment is pending. Sol alone owns Standard and merging. Check/notes refs are separate from this source change.
