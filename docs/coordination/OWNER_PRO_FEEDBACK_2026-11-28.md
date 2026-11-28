# Owner Pro findings and priority — November 28, 2026

> **Evidence update — November 28, 2026.** This records the original owner report and source at intake. The [PRO-01 engineering receipt](PRO_01_ENGINEERING_RECEIPT_2026-11-28.md) supplies the later correction and exact qualification. Owner-reported v27 GIF credit and full Pro non-acceptance keep their scope.

Date: November 28, 2026 (America/Denver). Owner: Lance / Greenezone Software LLC.

**Result: Pro is the immediate engineering priority.** The owner reports that GIF Maker works, rejects the current Pro experience as professionally usable, and requests an implementation-ready blueprint and Codex handoff in this repository. This record changes documentation only. It does not claim that the new Pro corrections are implemented or tested.

Read the active [Pro blueprint](../PRO_WORKSPACE_BLUEPRINT.md), [shared workspace contract](../WORKSPACE_UX_BLUEPRINT.md), [dispatch](CODEX_PRO_ENGINEERING_HANDOFF_2026-11-28.md) and [single ledger](../WORK_LEDGER.md#next-engineering-action--pro-01). All 77 capability families and required children remain; all sixteen Pro families remain PARTIAL/OPEN.

## Direct owner report

| ID | Report or requirement | Disposition |
| --- | --- | --- |
| O28-01 | Shared UI must match. Pro's Back to Options / New canvas / Open photo as new document hierarchy is unnecessarily awkward; the photo action should simply be **New Photo**. | Authorized common presentation/wording correction, with existing source/departure safety retained. S08/Q01. |
| O28-02 | Add layer → Shape layer → trying to move the shape does not move it. | Owner-reported workflow failure with a directly supported source cause. P01/P04/P07; relevant P06/S04. Runtime red/green pointer reproduction is required during implementation. |
| O28-03 | Blend presents many choices, but changing mode appears to use the same opacity slider; the owner wants independent useful editing and clear options. | The inspected model correctly owns opacity per layer. Improve explicit target/independent-layer workflow and remove duplicate opacity editors. Do not invent independent opacity values for mutually exclusive modes. P01/P10/S08. |
| O28-04 | Focus on making Pro professionally capable and understandable; its current functions and breadth are not accepted. Research professional workflows and give Codex a complete executable blueprint. | Pro-first dispatch plus the full existing R2–R4 scope, with necessary R1 dependencies. No percentage, workspace acceptance or reduction of promised scope. |
| O28-05 | GIF Maker works fine. | Owner-reported functional phone pass in the context of the supplied focused v27 play/pause/scrub script. Preserve it; no new numerical export-performance or whole-workspace lock evidence was supplied. |
| O28-06 | Shared clickable controls, including Options, Tools and Undo/Redo, must remain in the same locations across sections, with their own appropriate tools. | Normalize actual screen-space anchors, not just use the same composable. Preserve styling and genuine workspace-specific command ownership. |

This supplements the [earlier v25 requirements](OWNER_PHONE_FEEDBACK_2026-11-25_V25.md) and [Pro non-acceptance addendum](OWNER_PRO_SCOPE_ADDENDUM_2026-11-27.md). Earlier unmentioned supplied phone checks retain their protected scope. The new Pro/common-presentation requirements and necessary dependencies are authorized exceptions; they do not authorize unrelated Regular, Collage or GIF algorithm changes.

## Supplied screenshot observations

Four private phone screenshots were inspected. They are not embedded or copied into this repository.

| Screenshot role | Visible observation | Evidence limit |
| --- | --- | --- |
| A — Regular Options | Direct New photo entry with the common project/save/export/reset/delete/help list. | Shows wording and presentation, not command execution. |
| B — Pro Options | New / Open media entry with project/save/export/reset/delete/help beneath it. | Shows the extra source-action wrapper. |
| C — Pro source submenu | Back to Options, New canvas, Open photo as new document. | Confirms the hierarchy and wording the owner objects to. |
| D — Regular empty editor | Shared brand, top-right Options, workspace selector/history arrows and lower Tools location. | Provides the visual reference; does not establish every workspace/size/busy layout. |

The screenshots do not show the reported shape gesture or a blend-layer trace. Those are written owner observations, supported or bounded by source inspection below. No exact installed package/version, device/Android version, source file, or duration can be established from these screenshots alone.

## Exact source and qualification boundary

| Reference | Identity / scope |
| --- | --- |
| Reviewed documentation/main | [cf6d029f3e2c325a97909232db262e827ab6f939](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/cf6d029f3e2c325a97909232db262e827ab6f939), PR #65 |
| Current engineering application | [ed0f21af028090839135a39d5b502020d78d8b8f](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/ed0f21af028090839135a39d5b502020d78d8b8f), PR #64 |
| Delivered focused handset source | [4114238397a2bb8c27a302082b68aec35eb0bdae](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/4114238397a2bb8c27a302082b68aec35eb0bdae), PR #62; 0.12.15 Test/code27 |
| Delivered APK SHA-256 | 45232cb9b32b60a4083a3558e07cbc238357bd5881bb8caaa86a98bf0cc72957 |

ProWorkspaceScreen, ProCanvasSurface, ProPhotoshopPanels, EditorWorkspaceHeader and ProModel have identical Git blob identities at the delivered PR #62 source and reviewed main. Thus the Pro findings are not caused by comparing different versions of those files. This does not independently identify the installation in the photos.

PR #62 and PR #64 retain their existing exact candidate/merge evidence of 313/313 per API29/API35, JVM/build/signing and their separate recovery scopes. The [integrated handoff](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/docs/coordination/GPT_6_PRO_U1_GIF_SEEK_QUALIFICATION_HANDOFF_2026-11-27.md) records the receipts. No application build or test suite was rerun for this documentation task. PR #64's standalone lane proves new-PID cold recovery after durable acknowledgement; its target was absent before shell force-stop, so it is not evidence of killing a live editing gesture.

## Source findings

### O28-S1 — new Shape enters a non-moving interaction

**Priority: high for PRO-01 acceptance.** Trigger: add a Shape layer and immediately drag its body without manually choosing another tool.

- [ProWorkspaceScreen 431–458](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt#L431-L458) selects the new layer but chooses STYLE for SHAPE.
- [ProWorkspaceScreen 1657–1685](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt#L1657-L1685) moves x/y only in MOVE; STYLE falls through without a mutation.
- [ProCanvasSurface 168–208](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProCanvasSurface.kt#L168-L208) draws selected bounds only in LAYERS/MOVE. It draws an outline, not interactive resize/rotation handles.
- [AndroidU1ProBaselineTest 376–385](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidU1ProBaselineTest.kt#L376-L385) asserts shape creation/data and switches back to Layers; it does not attempt the immediate drag.

**Impact:** the object appears static on the exact ordinary path the owner attempted. Existing Transform machinery can move shapes; this is not a finding that the renderer has no shape movement capability.

**Smallest decisive verification:** the actual Add → Shape → body-drag path changes native geometry and visible pixels without selecting another tool, commits once, cancels safely, and survives Undo/Redo, named reopen and decoded PNG. The first coherent batch also supplies usable resize/rotate affordances and explicit target state.

### O28-S2 — unnecessary nested source menu and unequal header offsets

**Priority: medium, owner-required PRO-01 correction.**

- [ProWorkspaceScreen 1518–1561](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt#L1518-L1561) supplies the wrapper and the two source choices.
- [EditorWorkspaceHeader 84–103](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/EditorWorkspaceHeader.kt#L84-L103) swaps to a submenu and inserts Back to Options.
- [Header 118–127](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/EditorWorkspaceHeader.kt#L118-L127) inserts a 48dp Back control only when the callback exists, shifting the selector otherwise.
- [PhotoEditorScreen 2380–2434](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/PhotoEditorScreen.kt#L2380-L2434) adds an outer 7dp horizontal / 3dp vertical gutter and supplies the direct Regular/child New photo action. Shared component use alone therefore does not establish equal screen-space positions.

**Decision:** flatten existing source actions into the one Options list, use New Photo directly, retain distinct New Canvas, reserve the context Back slot and normalize the existing Regular gutter in shared presentation. Keep context Back itself; it is not the removed Back to Options item.

**Verification:** actual coordinate taps and safe-area-relative bounds across all current contexts, with unique semantic command IDs and unchanged guarded callbacks. Canceling the picker/departure preserves current work.

### O28-S3 — correct layer property semantics, confusing duplicate editors

**Priority: medium, owner-required PRO-01 clarity/independence correction.**

- [ProModel 8–13, 41–59](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProModel.kt#L8-L59) defines exactly sixteen blend values and one blend/opacity pair on each ProLayer.
- [ProPhotoshopPanels 190–243](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProPhotoshopPanels.kt#L190-L243) reads that layer's values and labels the slider only Opacity. Normal appears in the selector as well as a Restore Normal button.
- [ProWorkspaceScreen 1822–1858](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt#L1822-L1858) exposes the same opacity property again in Transform.
- [ProWorkspaceScreen 2052–2068](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt#L2052-L2068) binds the edit to the selected layer and guards a stale target.

The same layer retaining opacity when changing Hard light to Lighten is conventional behavior, supported by [Adobe](https://helpx.adobe.com/photoshop/desktop/create-manage-layers/apply-layer-effects/set-layer-opacity-and-blending-modes.html) and [GIMP](https://docs.gimp.org/3.0/en_GB/gimp-concepts-layer-modes.html). The report does not establish a global cross-layer opacity bug. It does establish a required clearer workflow.

**Decision:** one canonical Layer opacity / Blend mode editor with explicit selected name/type/percentage. Separate layers and later implemented effect instances provide independent contributions. Consolidate duplicate opacity and Restore Normal editing routes.

**Verification:** A Hard light/40%, B Lighten/75%, alternate selections and change A only. B remains unchanged; changing A's mode retains A's opacity. Check actual input/history/reopen/independent output, while retaining all-mode existing tests.

### O28-S4 — professional scope remains substantial

[ProModel 41–71](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProModel.kt#L41-L71) is a flat layer foundation, with no complete group/lock/clipping tree. [ProTools 13–66](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProTools.kt#L13-L66) supplies rectangle/ellipse/lasso masks and bounded retouch marks, not full editable mask painting, compound selection or professional healing.

The [matrix at review](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/cf6d029f3e2c325a97909232db262e827ab6f939/docs/CAPABILITY_MATRIX.md#L29-L44) correctly retains seven PARTIAL and nine OPEN Pro families. No numerical completion estimate is established. The new blueprint expands the acceptance instructions for those existing children; it does not claim they now exist.

## Priority and protected scope

PRO-01 is the immediate bounded editing outcome. Continue required R2 foundation, early R3 editable selection/mask work, the rest of R3 and R4 under the single ledger. Bring forward actual R1 dependencies; retain broader Regular source custody, all-workspace recovery, RV5 and bundles without requiring all of them before a shape/menu correction.

The GIF statement credits the supplied focused functional observation. B2/F03's quantitative 120–300-second workload and matched-source/provider evidence, wider GIF/collage scope, device tiers, four formal workspace locks and release gates remain open. No new duration or explicit whole-workspace acceptance was supplied.

Codex has authority to diagnose, implement, correct failures, perform necessary qualification, independently review and merge agreed work without a relay for every technical step. Update actual applicable project-local cached instructions to these repository references; do not claim changes to unseen files or override higher-priority rules. Keep originals/private screenshots/delivered APKs protected. No new questionnaire, engine rewrite or competing roadmap.
