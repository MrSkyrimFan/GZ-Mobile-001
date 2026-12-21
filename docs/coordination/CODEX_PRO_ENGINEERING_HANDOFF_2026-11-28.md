# Codex Pro engineering handoff — November 28, 2026

> **Historical checkpoint.** The [December 3 safe halt](SAFE_HALT_2026-12-03.md) retains the earlier hold. The original commands and evidence below describe their dated revision. Follow Lance’s latest direction through [Astra’s operating role](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/main/docs/PARALLEL_HANDOFF.md#operating-roles) for authorization. See [issue #463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463) for new entries and [the #251 index](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7708488650) for carried decisions and holds and [main](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/main) for current repository source.

**Original, completed dispatch: implement PRO-01, then continue the unblocked professional Pro program.** Lance has made Pro the immediate priority, reports that the supplied GIF functional check works, and requests coherent professional editing rather than more isolated labels. The broader roadmap and safety obligations remain. This documentation package does not implement application changes.

## 1. Read and reconcile once

Read these current documents at the committed reference supplied in the owner relay:

1. [AGENTS](../../AGENTS.md).
2. [Owner report, screenshot observations and exact source findings](OWNER_PRO_FEEDBACK_2026-11-28.md), in full.
3. [Pro workspace blueprint](../PRO_WORKSPACE_BLUEPRINT.md), in full.
4. [PRODUCT_SPEC](../PRODUCT_SPEC.md) and [WORKSPACE_UX_BLUEPRINT](../WORKSPACE_UX_BLUEPRINT.md), including the existing Delete/Reset and four-choice transfer contracts.
5. [Current ledger dispatch](../WORK_LEDGER.md#next-engineering-action--pro-01), [single complete roadmap](../GZ_ENGINEERING_ROADMAP.md), [77-family matrix](../CAPABILITY_MATRIX.md), [release gates](../RELEASE_GATE.md) and [continuity](../CONTINUITY.md).

Compare live main to the relay's documentation commit and the exact source checkpoints below. Preserve newer authorized work. Inspect actual applicable AGENTS and project-local instruction/task/cache files in your environment. Update their active routing to these committed repository contracts, preserving historical input. Record the actual paths and references; do not claim to edit inaccessible files or override system/developer instructions, permissions or unrelated projects. The owner's SSD/OneDrive is not a source workspace, and there is no new local handoff copy.

Do not reread every frozen roadmap appendix or restart the 25/50 exchange. Previous receipts supply established evidence; inspect them again only to resolve a concrete changed dependency or contradiction. This handoff replaces the former automatic “finish remaining Regular R1.2 first” dispatch and the old nested source-menu wording. It does not delete R1 or revoke qualified repairs.

## 2. Exact baseline and retained evidence

| Input | Exact identity and interpretation |
| --- | --- |
| Documentation/source reviewed | cf6d029f3e2c325a97909232db262e827ab6f939, PR #65 |
| Latest qualified application | ed0f21af028090839135a39d5b502020d78d8b8f, PR #64; candidate c2a29a574f6e73a9c710915fd72b6ae5175be087; identical application/test inputs and tree e3705c8ec73ebc2640904f7a07623dbbead47616 |
| PR #64 evidence | [candidate 46117654704](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46117654704), [merge 46119442817](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/46119442817): JVM/build/signing, 313/313 per API29/API35 and separate linked/standalone recovery lanes |
| Delivered focused handset source | PR #62 4114238397a2bb8c27a302082b68aec35eb0bdae; 0.12.15 Test/code27/phonetest.v27 |
| Delivered APK | SHA-256 45232cb9b32b60a4083a3558e07cbc238357bd5881bb8caaa86a98bf0cc72957, exact merged API35 run 46114849773 |
| Preserved evidence index | [Pinned integrated handoff](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/docs/coordination/GPT_6_PRO_U1_GIF_SEEK_QUALIFICATION_HANDOFF_2026-11-27.md) |

The relevant five Pro/header/model blobs are identical between PR #62 and reviewed main. The phone screenshots do not themselves identify the installed version. Do not claim the latest phone pass tested PR #64's later standalone recovery.

PR #64's standalone receipt is cold recovery after durable acknowledgement and a new PID; the target was absent before shell force-stop. Preserve that exact scope. The historical PR #50 GIF timeout remains unattributed. Neither issue is a reason to restart a completed diagnosis for this Pro task.

## 3. First bounded implementation package — PRO-01

**Outcome:** a person can open a photo, add a native shape, immediately move/resize/rotate it, independently blend two layers, undo/revise the result, save/reopen native work and export matching pixels through a consistent app shell.

Implement all of the following as one coherent qualification/delivery package, using reviewed commits/PRs where useful:

1. **Direct, consistent Options.** Use New Photo exactly for the photo-document action. Remove the New / Open media wrapper/Back to Options page and display actual supported source actions in the one menu. Pro retains direct New Canvas. Preserve distinct Add Photo insertion and Replace image targeting. Preserve Collage and both GIF routes' current handlers, supported source variants, dirty/cancel/busy semantics and command uniqueness.
2. **Actual common anchors.** Keep shared brand/Options, workspace/Undo/Redo, lower Tools and context positions. Reserve the 48dp context Back slot when absent, without fake Back semantics. Normalize the existing Regular header gutter once through shared presentation. Compare real screen-space bounds, not just component names.
3. **Immediate object manipulation.** A newly inserted Shape layer is visibly selected and directly draggable without another tool choice. Provide usable bounds, uniform resize and rotation handles plus precise existing-model values. Shape-property editing must not silently disable object movement. Do not rewrite the renderer to fix STYLE-versus-MOVE routing.
4. **One independent layer-property workflow.** Explicit selected layer name/type, Blend mode and Layer opacity percentage. Each layer keeps its own values. Changing one layer's mode retains its opacity. Remove duplicate Transform opacity and redundant Restore Normal editing action; Normal stays in the selector. Preserve sixteen modes, native compatibility and rendering.
5. **History/custody/output.** One gesture transaction, complete cancellation, stable target/revision, real pixels, native save/reopen, applicable new-process recovery, linked Regular↔Pro preservation, independent decoded export and unrelated-layer/source safety.

Full advanced transform/paths, zero-layer persistence, groups, editable mask painting and other professional features retain their later named exits. Do not falsely close those families; also do not stop the Pro program after this first package.

### Source entry points and bounded file ownership

Before editing, record actual owners and dependency interfaces in the ledger. The following allocation is a starting boundary, not authority to edit every listed file speculatively.

| Responsibility | Likely files / rule |
| --- | --- |
| Integration and Pro state/target ownership | One integrator owns ProWorkspaceScreen.kt and cross-workspace adapter changes. Trace addLayer, selection/native-entry, changeLayer, gesture snapshots, slider completion, Save and linked-work boundaries. |
| Shared UI and properties | One UI owner: EditorWorkspaceHeader.kt, WorkspaceCommands.kt, ProPhotoshopPanels.kt, ProStudioMenus.kt and relevant WorkspaceHelp text. Integrator applies minimal caller changes in PhotoEditorScreen.kt, CollageWorkspaceScreen.kt, GifMakerScreen.kt and VideoGifScreen.kt; do not allow conflicting writes to these files. |
| Canvas and geometry | One canvas owner: ProCanvasSurface.kt and directly required ProHitMath/ProImageGeometry helpers. Reuse actual ProRaster geometry. No speculative compositor replacement. |
| Model/storage dependencies | ProModel.kt, ProStore.kt, working-store/snapshot/codec files only where a demonstrated new representation requires change. Preserve legacy decoding and exact-owner custody. Schema changes need migration/failure evidence. |
| Regression and independent review | Independent test/evidence owner retains AndroidU1ProBaselineTest, ProCanvasInteraction/Lifecycle, header/contract, native save, blend and recovery assertions; adds actual pointer reproductions. Reviewers inspect source and raw evidence, not merely implementation summaries. |
| Documentation / merge | Integrator alone updates the canonical ledger, evidence links and capability descriptions, with independent scope review. No second master roadmap or local handoff copies. |

Use available parallel agents for disjoint work and independent review. Agree interfaces before concurrent edits; one owner per shared file. A production author does not supply the sole independent approval of their own change.

### Established source facts to turn into runtime evidence

- Shape: ProWorkspaceScreen 431–458 sets SHAPE to STYLE; 1657–1685 moves only in MOVE. ProCanvasSurface 168–208 has bounds only in LAYERS/MOVE, with no interactive resize/rotation handles.
- Test gap: AndroidU1ProBaselineTest 376–385 confirms shape data, not Add → immediate drag.
- Options: ProWorkspaceScreen 1518–1561 and EditorWorkspaceHeader 84–103 implement the nested source page.
- Header: EditorWorkspaceHeader 118–127 conditionally inserts Back before the selector; PhotoEditorScreen 2380–2384 adds a caller-specific gutter.
- Blend: ProModel 8–13 and 41–59 stores sixteen modes and per-layer blend/opacity. ProPhotoshopPanels 190–243 edits them; ProWorkspaceScreen 1822–1858 duplicates opacity in Transform; 2052–2068 guards the selected target.

All line references are pinned to the [reviewed source](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/cf6d029f3e2c325a97909232db262e827ab6f939). Follow symbols if newer authorized work shifts lines. The [owner/source record](OWNER_PRO_FEEDBACK_2026-11-28.md#source-findings) contains direct file links.

## 4. Verification and failure handling

Implement the blueprint's [E01–E07 exits](../PRO_WORKSPACE_BLUEPRINT.md#8-pro-01-engineering-acceptance).

Capture the owner-path baseline failure with actual input. For the layer-opacity report, verify and preserve correct same-layer semantics; do not create a false red expectation that every mode has its own opacity. Separately reproduce the duplicate UI/unclear-target condition and verify independent layers.

The decisive composition uses a photo and two overlapping native shapes/layers with distinguishable colors. Exercise the exact Add → drag path, resize/rotate, a second-pointer/cancel case, different layer modes/opacities, one-step history, Save/Open and decoded PNG. Include non-default zoom/pan and rotated targets so coordinate errors cannot hide behind a centered fixture. Inject a newer authoritative revision during a held gesture: its later cancellation must discard only the stale draft/preview, preserving the new document/history. Restoring a pre-gesture snapshot is allowed only while the original target/revision ownership still matches.

Existing gates remain:
- All 313 inherited Android identities and substantive assertions, with new tests justified by the changed workflows.
- All sixteen blend modes and established pixel/fidelity behavior.
- Both inherited linked and standalone recovery lanes, with explicit live-process versus cold-reopen evidence scope.
- Regular selected-Open 650ms per Open / 300ms warm median and other existing limits; GIF 6s sampled-motion / 15s Save fixture limits; current heap, recipe and capacity bounds.
- Candidate and exact merged application JVM, build, signing, API29 and API35 qualification; exact raw test inventory, failures, source/artifact hashes and signature.

If an inherited assertion names a deliberately superseded duplicate/menu route, keep its test identity and safety intent and document the route mapping. Do not delete meaningful assertions or loosen budgets to obtain a pass.

Run targeted checks while changing code. Full suites belong at the coherent final candidate and exact merge. Inspect and correct attributable failures autonomously; retain original failures and explain what each necessary new run resolves. Do not run unchanged retries until green or reopen general scheduler profiling without a specific new causal need. Routine infrastructure corrections and appropriate implementation experiments are authorized.

## 5. Continue the professional work after PRO-01

PRO-01 is the first deliverable, not the finished Pro mode. Continue the [ledger's Pro sequence](../WORK_LEDGER.md#ordered-remaining-work), using the blueprint to turn existing families into reviewed useful workflows:

- **PRO-02 / R2:** native layer/tree/target foundation, groups/clipping/locks/multiselect, real canvas-only documents, explicit alpha/geometry/effect semantics and bounded reference compositing.
- **PRO-03 / early R3:** prioritize useful compound selections and editable masks, including clear content/mask targets, reveal/conceal/partial painting and saved/refined alpha. Bring forward only actual foundation dependencies; avoid postponing all masking behind unrelated capacity work.
- **PRO-04 / remaining R3:** precise transforms/vectors, brush dynamics, source-safe retouch, ordered effects, native fidelity and declared interchange/actions.
- **PRO-05 / R4:** conventional subject/background extraction/refinement/replacement, bounded removal and reversible reshape/retexture.

Keep all P01–P16 children, including masks/channels/group/filter scope, difficult edges, preserved donor sampling, deterministic replay and source-safe output. The blueprint gives the full mapping. No partial slice establishes a percentage or formal owner acceptance.

Remaining Regular source custody, all-workspace/child draft recovery, RV5 and portable bundles stay required. Take their concrete dependencies when needed and resume the remaining work under the canonical roadmap. No blanket “finish all R1 first” hold remains.

## 6. Protected product and owner evidence

Preserve:
- Earlier phone passes and qualified repairs; current GIF functional phone credit.
- Original media, healthy legacy projects, named identity, independent drafts/export retries and Collage child/parent ownership.
- Delete versus Reset and the symmetric single four-choice Regular↔Pro flow with no named Save for Bring and complete editable lineage.
- Common styling/anchors, one-tap unconsumed chrome behavior, active guides and valid existing processing kernels.
- Every one of the 77 capability families and required children.

B2/F03 performance measurements, RV5, wider device/media coverage and formal workspace/release gates remain open. The GIF statement supplies no new timings or owner lock. No runtime AI/ML, ads, subscriptions, IAP, watermark or cloud/account requirement. Kotlin remains the foundation; C++/GPU only on measured evidence. No Regular Masks/Histogram/Create collage entry or new Pro Text authoring.

Four explicit owner locks precede Video. All-five editing acceptance precedes final English/Spanish onboarding. Finished app AND Greenezone website precede Play Console. Publication remains an explicit owner decision.

## 7. Completion report and autonomy

For each completed functional package, publish in the repository:
- Exact application candidate/merge, files and completed observable behavior.
- Original reproduction and all meaningful failed attempts, smallest correction, independent source/evidence review and complete qualification receipts.
- Exact single handset APK identity when ready, with a short changed-behavior script.
- Remaining family children and next finite unblocked Pro action.

Give Lance one consolidated completed package; keep routine engineering moving. A focused phone observation holds only that acceptance, not independent Pro development. Do not require another GPT review or owner relay for every experiment, setup fix or next already-authorized slice. Ask only for a genuine owner-only decision or essential missing access/input without an alternative, identifying the exact blocked action while continuing independent work.

The owner can relay this document's pinned link as the continuation instruction. It is authority to start the agreed engineering work after the required read/reconciliation, not a request for another planning or approval cycle.
