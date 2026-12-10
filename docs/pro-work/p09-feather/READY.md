# P09 Rectangle Feather donor — Clone replacement failure retained

Status: **SECOND_SCOPED_FAILURE_UNDER_REVIEW**. No READY, Standard or integration qualification.

Run **48658806193**, application `681db3e15a82bf7013143a75ef40999e0f1f2963` / tree `72917981c98f6d47ed9ffde30e4239b5c563431b`, check `e7b13bc40a08f22cf4abaa2aca3a609a0ee6f9f7`, executed all eight methods on both APIs. **6/8 passed per API**: four hard-mask controls and both new Feather Heal workflows. Both new Feather Clone methods timed out at test line1617 waiting for the replacement preview after tapping the original donor coordinate again.

## What completed and what remains

Both Heal methods completed the real Feather0 edit, frozen repair through named reopen, explicit rearm/new stroke, Undo/Redo, final named reopen, independent pixels and exact custody. Both Clone methods completed soft capture, Feather0 edit, frozen arrays/UndoRedo and named reopen, then stopped during explicit replacement. The replacement/apply/final-reopen Clone tail remains unqualified.

Build/JVM/assembly/signing passed (72 tasks,5m48s). Signed input proof remains in INPUTS.json. Second API archives16463575305/16463670052 match exact digests/sizes/CRC and signed source/selectors/APKs, fresh installation, heaps256m/192m, zero process/capture/guest proofs and API35 durable0. Raw method results remain failed despite zero process status. Raw elapsed214.123s/API29 and285.708s/API35.

## Source-derived diagnosis, pending explicit mounted confirmation

`ProCloneDonorResample.prepare`, blob `c02cf77a0a788e4683eba37c99d665a12ac5f62c`, intentionally refuses the same donor coordinate or unchanged offsets. `pickReplacementDonor` maps a refused plan to “Choose a different donor with room for the whole repair.” The new fixture arms and replaces at31.5,16.5; the passing hard-mask fixture chooses a distinct point. Raw timeout alone did not expose the UI issue.

Root and bounded helper are reviewing a fixture-only correction: explicitly assert same-coordinate refusal/no mutation, then choose31.5,15.5, a distinct point on the same hard Rectangle edge within the three-row stripe. Map the replacement donor and PNG witness to row15 explicitly. Keep full donor-array arithmetic, frozen arrays/history/reopen and source/memory controls unchanged. Do not alter production no-op semantics or merely extend waits. No new run is dispatched until reviewed changed input exists.

SECOND_FAILURE.json and SECOND_CONFIG.json retain this exact run. FAILURE.json/FAILED_INPUTS.json/FAILED_CONFIG.json retain the first run48655096152 (4/8 perAPI) and its independently reviewed quantization correction. Neither failed run is retroactively qualified.

Current feature head remains `681db3e15a82bf7013143a75ef40999e0f1f2963` on verified #336 main `a60a1d514a9caf6f8e3b57e0c06af6dca12d38c4`, exactly two Pro changes. Incoming Sol c21930b2 applicability is conditional on actual merge matching. #334/#332/#328 remain complete. Sol owns shared paths, Standard and sole integration; handset APK held. NEXT.md remains inactive.
