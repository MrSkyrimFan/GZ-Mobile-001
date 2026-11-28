# PRO-02 stable layer targets and legacy compatibility receipt

Updated November 28, 2026 (America/Denver). [Application PR #70](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/70) · [Current work ledger](../WORK_LEDGER.md#next-engineering-action--pro-02) · [PR #68 v28 handset handoff](PRO_01_ENGINEERING_RECEIPT_2026-11-28.md).

## Qualified behavior

Newly authored, imported and duplicated Pro layers carry a document-local durable identity. Reorder, property edits, image replacement, history and native save preserve the same layer identity. Reset preserves the IDs of retained imported layers. A new duplicate receives a separate layer identity. Its source-placement record also receives a separate identity when needed, with the existing neutral geometry preserved. Regular↔Pro placed, reset and editable copies retain the same logical layer identity. Existing image-placement custody remains independent.

The codec emits v8 for documents containing a layer ID. It rejects invalid or duplicate IDs and permits older rows to coexist without IDs. An all-legacy document preserves the established v5–v7 writer path, geometry and exact output. Legacy IDs remain absent through decode. History resolves a known stable ID inside its own work and native owner and falls back to the restored slot when that target is gone. An ambiguous legacy row also falls back to its historical slot.

Replace Image resolves its target after the owner's Save or Discard choice. An absent stable ID or ambiguous legacy occurrence declines the replacement while preserving current work. For a changed legacy snapshot the resolver needs a unique original object reference or existing source-placement identity.

## Baseline and focused evidence

The exact PR #68 old-code writer probe `fbce52735cce52a5eed5dac7e8470df41c65fbb3` used no changes to application source or build settings. Its API35 instrumentation passed. The complete captured ZIP SHA-256 is `3a38abf2c22f5479dbc7f89a1bf80c66a1f087953f74457e3f540cb2c0eabf10`. The pinned UTF-8 assets are byte-identical to the raw files and have no trailing newline. [Raw baseline writer archive](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46171322049/artifacts/15273842494).

| Native writer fixture | Bytes | SHA-256 |
| --- | ---: | --- |
| prostore-v5.json | 4,567 | `b0b3286ecc862a3cdd4dea787eefa00e2ac8a5457520a844876f7cfe9003d5fc` |
| prostore-v6.json | 2,089 | `c365cff5467771a25ecc08ca6e309e74b92e85391574d4540f1cddb41cf1dc74` |
| prostore-v7.json | 2,277 | `8b9cc887c1912bf58afb3aedc1dc0b27db725c114f5d2e3961b1ea0ab7228272` |

The separate old application probe `4f0886e039b2cd66ec7bf47a52d84b24e70e8b43` reproduced the wrong target. Two originally equal legacy image occurrences became one row containing the replacement URI after Discard, even though the selected occurrence was absent from the retained baseline. Its actual state assertion failed. The current focused test drives the same route and checks that both original rows stay. [Original wrong-target failure](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46172105606/artifacts/15273784424).

The exact focused pilot `f91521a702ef4e8584994cc1b799ea57e8f7161f` passed eight selected Android methods, JVM/build, and the actual Pro seed and cold-reopen process phases. The separately launched host PID 4684 was observed and externally stopped. Cold PID 4738 completed actual linked named Open and further durable editing with source bytes preserved. The pilot also checks old v7 staging with an actual PNG and a nonempty Regular edit, including successful finish preparation for the exact parent and rejection when the parent differs. That staging test exercises the digest check independently of the full UI process route. [Focused evidence](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46171840396/artifacts/15273987472).

The first complete candidate found an inherited test oracle that expected a newly duplicated layer to have no ID. The actual document order, selected layer, visibility and other copied values agreed. The updated existing test requires the duplicate's new ID, compares the complete ordered document, and checks the same identity after Redo. Its named Save guard, exact Undo, selection and history assertions remain. This correction changes one test file only and preserves the failed runs for review. [Initial API29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46172594426/artifacts/15275027450) · [Initial API35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46172594426/artifacts/15275615112) · [Exact targeted oracle retest](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46174443256/artifacts/15274849757).
 
The next full API29 run passed 326/326 and all three process paths. Its API35 suite stopped after reporting 281 case results. In the failing PhotoFirst case, framework logcat first showed a test-composition UI mutation on a background thread. Slot-table disposal failed afterward. The runner change only switches the inherited PhotoFirst class to the AndroidX v2 rule and leaves its real Activity and all 13 test bodies intact. The complete focused class passed on both Android APIs before another full exact qualification. [Interrupted API35 receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46175264774/artifacts/15275957490) · [Focused v2 API29 raw](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46177706611/artifacts/15276282253) · [Focused v2 API35 raw](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46177706611/artifacts/15276741614) · [AndroidX migration guide](https://developer.android.com/develop/ui/compose/testing/migrate-v2).

## Exact qualification

Candidate `b2bd341be419ba3e9cbcf5897afec1b65cf1a5e8` and exact application merge `a737086480f8f5188afb51492c28a1144ad3a3fc` have identical complete tree `f16275a3c7cc2b52c772d89503988adf396c8967`. Both passed JVM/build/signing, 326/326 ordinary tests for each API and three independent recovery paths. All 319 inherited identities and their scoped substantive assertions and limits remain. The seven additions cover the codec, legacy storage, actual source owners and stable layer interaction. Sorted method identity SHA-256 `2a73cc3d6714936772fab5881c6c17cfa9582ef4dd6324e91dd93aadce9ad699`.

| Input | Ordinary | Linked seed → cold PID | Standalone Regular seed → cold PID | Pro seed → stopped host → cold PID | Raw archive |
| --- | ---: | --- | --- | --- | --- |
| Candidate API29 | 326/326 | 18570 → 18612 | 18740 → 18812 | 18905 → 18958 → 19013 | [15277591004](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46178180869/artifacts/15277591004) |
| Candidate API35 | 326/326 | 9594 → 9632 | 9768 → 9852 | 9947 → 10027 → 10081 | [15277416526](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46178180869/artifacts/15277416526) |
| Exact merge API29 | 326/326 | 18321 → 18367 | 18492 → 18557 | 18639 → 18692 → 18746 | [15278860272](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46180874424/artifacts/15278860272) |
| Exact merge API35 | 326/326 | 9604 → 9643 | 9778 → 9845 | 9937 → 10018 → 10069 | [15278402243](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46180874424/artifacts/15278402243) |

- Candidate API29 archive SHA-256 `780e706d0fce50df34251b6b804629479b2006f8a429667f5e8658934712f019`.
- Candidate API35 archive SHA-256 `dab9ece84dd78e5a29e1ab921ad0ea8fa6f3738b3df054405a236aa6db4269f0`.
- Exact merge API29 archive SHA-256 `9a95da9625fd2a33bbf6494b61b291b1e1120ee79e5ee5a5abf05153ffdd4d08`.
- Exact merge API35 archive SHA-256 `ce7016ba59f8508ae490857c79a13002fe01fd3e2b563032e6b02995845695f2`.

The rolling audit independently checked the exposed legacy target defect, the compatibility archive and pinned assets, the scoped run, and the exact candidate and merge. The navigation review checked actual pointer and picker states. The model review checked the existing canonical bytes, same-work history selection and separate image placement.

## Continued professional scope

Prepare the first native image-mask target and coverage path. Bind the edit to an identified image and verified source geometry, with separate content and mask controls in the existing Tools dock. Use the established viewport mapping and apply coverage once in the isolated image composition. Compare transparent, partial-alpha and opaque values from a rotated source in preview and a decoded PNG before wiring editable Reveal/Conceal and the overlay and mask-only previews. Preserve old analytic masks and exact linked parents until an explicit owned editing transaction changes their state.

Groups, clipping, locks, multiselect, valid canvas-only editing, composition capacity, complete selections and refinements, editable brush/mask workflows, retouch, effects, native interchange and Subject & Background remain in the single roadmap. All 77 families and every required child are preserved. The v28 focused handset package remains the exact PR #68 build. Wider handset, B2/F03, RV5, workspace acceptance, website, Play Console and release gates remain open at their own scopes.

## GPT-6 Pro review route

Read this receipt and the [v28 PRO-01 engineering handoff](PRO_01_ENGINEERING_RECEIPT_2026-11-28.md) in full, then compare the current ledger and exact application tree with the owner blueprint. Inspect the stable-ID representation, the clear boundary between layer identity and image placement, and the legacy Replace Image refusal. Independently verify the captured legacy files and the exact candidate and merged receipts. Review the two inherited test-harness corrections against their failure evidence and preserved assertions. Report substantiated blockers first, with exact file or receipt evidence. Keep the PR #68 handset scope and all open app and release gates intact. The next bounded action is the image-mask target and coverage contract in the ledger.
