# P09 original requirement review — concrete Heal revision gap

## Decision

Assignment7679023970, acknowledgment7679040578, finding7679178634, Astra disposition7679198382. Keep the existing wider donor-stack/editable-repair engineering row OPEN for a concrete original outcome: deliberate revision of an already committed Sampled Heal. Retained sampling, frozen repair, history, reopen and output proofs remain credited. No additional donor/tree permutation is required by this finding.

This is a source/requirement/evidence reconciliation. No P09 application edit, new test, run or reservation was created. No current runtime failure is invented. Astra directed a bounded handoff, no extra CI for this review, and a later normal canonical wording correction by Sol. P06 submission410 remains separate.

Reviewed base actual4089a1f5da250b517de99b0a3caffa5c0e713bd03de; root rebound the relevant source to actual409585ff225c11faaab2a8f4e5db8bc2a9ec01c1107. SOURCE.json binds33 relevant paths against signed385:30 unchanged; three inspected caller/output/storage changes are unrelated to retained P09 inputs.

## Original contract

|Source|Exact blob|Requirement|
|---|---|---|
|PRO_WORKSPACE_BLUEPRINT.md|b17dd0318cd6a7d9dc4947bd2946a7faf1886f23|P09 line179: Fixed/Aligned Clone, Current/Below/Visible, frozen donor revision, explicit undoable resampling, editable spot/heal/patch/inpaint and local retouch.|
|PRE_VIDEO_COMPLETION_BLUEPRINT.md|94d39df4406434fb96a394dd5653b21ec4c214db|Repair exposes donor policy and target; true conventional healing, editable results and unchanged pixels outside declared support.|
|coordination/CHATGPT_RESPONSE_TO_50_2026-11-24.md|35773d887942e4289bf3d8a53c5a143d9d55c254|CQ28 requires source/revision, coordinates, mode and scope; frozen committed operations; explicit undoable Resample/Rebase; editable true-heal parameters; transform provenance and legacy replay.|
|PRE_VIDEO_CHILD_EVIDENCE.md at408|c3fd99009b30a8f86718a73e275fef56df83c7d0|Rows70–77 separately Qualified; row78 accumulated wider evidence; row79 physical capacity remains separate.|

CQ28 asks for independent donor patterns, later-edit invariance, rebase Undo, processing boundaries, named reopen and output. Healing quality must be distinguished from copying. Its text does not require every geometry×mask×hierarchy×repair permutation.

## Concrete current UI/source difference

Current ProWorkspaceScreen.kt blob3ef56c42dd1c6005881cfdcc71d0ee151ca41661:

- canEditCapturedDonors reads layer.authoredClone only.
- ownsCloneDonorReview and openCloneDonorReview require authoredRepairKind==CLONE.
- The mounted onEditDonors callback is present only for CLONE.
- Review capture publishes owner.layer.copy(authoredClone=recipe).
- Heal authoring instead calls ProSampledHealing.capture and appends a DONOR operation to the separate authoredHeal recipe.
- There is no mounted selection/donor-revision/strength-editor route for an existing authoredHeal operation. Global brush controls configure the next stroke.
- The separate Fill editor has existing strength/removal controls; it does not edit Heal.

ProMaskedDonorTest.verifyRootFeather makes the evidence boundary explicit. After changing the actual donor mask, the Heal branch rearms and draws at a disjoint destination. It asserts a new ID and preserves the first frozen repair. The Clone branch selects the first repair in donor review and replaces its stored patch while preserving that repair's ID, destination and saved sampling scope.

Therefore Heal rearm/new-stroke proof is not proof of revising the existing Heal. The minimum outstanding owner/action/result is: select the earlier committed Heal, deliberately capture an appropriate updated donor with true Heal tone transfer, preview it, and apply one undoable revision without changing later repairs or unrelated pixels.

### Same-coordinate Clone boundary

ProCloneDonorResample.kt blobc02cf77a0a788e4683eba37c99d665a12ac5f62c refuses equal donor coordinates and equal offset before capture. This refusal is unconditional even if composition changed. The root fixture deliberately taps the old coordinate, asserts refusal, then samples the adjacent row. Its pass proves coordinate replacement against updated content, not same-coordinate Rebase.

Keep this as an explicit current boundary. It is not a new executed regression. Changing it requires a separate explicit behavioral decision, related-fixture scan and affected qualification; do not silently remove those controls while adding Heal revision.

## True healing and the implementation constraint

ProSampledHealing.kt blobe5bce92f39b1d0ebbc5bc4401cb42f349e5c1904 captures donor high-frequency residual plus the original target's local mean. It freezes the already tone-corrected patch. Donor and target neighborhoods must be opaque; each window is capped262144pixels, and radius is bounded2..12. The existing capture has separate readTarget/readDonor forms for stacked sampling.

The current Clone resampler calls raw ProCloneDonorPatch.capture. Simply exposing it under Heal would replace the healed patch with raw cloned color. A real Heal revision needs typed operation ownership and the existing healing capture math, with the original target reader and newly verified saved-scope donor reader. It must retain all original source, target, footprint, aggregate and cancellation checks.

Native rendering replays frozen Heal before ordinary grade/repairs. Authored Clone replays after ordinary/legacy retouch. The two fields must not be confused merely because both store ProAuthoredClone and operation kindDONOR.

No storage-format change is justified by this review. Existing native records already store immutable operation IDs, target/source identity, coordinates, sampling scope, destination stroke parameters, capture revision and hash-verified frozen pixels. Replacing only the chosen operation must preserve all unaffected metadata and legacy interpretation. Any actual future representation change needs its own compatibility proof.

## Retained original outcome map

|Outcome|Retained scoped evidence|
|---|---|
|Continuous Fixed/Aligned Clone|AndroidProContinuousCloneGestureTest; selected Aligned replacement47708692132 with one Undo and protected other strokes.|
|Original, Current and below, Visible; explicit Clone donor replacement|46455127277 and actualDonorResamplingChangesOnlyTheChosenRepairAndSurvivesNamedOpen. Saved scope, selected ID, original verification, preview/Cancel, history and named PNG.|
|Conventional Sampled Heal|46480463208 and3MP46492893524. Independent texture-versus-target-tone witnesses.|
|Spot, Match patch, Fill, local retouch|46214691049; harmonic-fill strength/removal tests; local-tone tests; seeded Grain46258071652. Their own support and editable-result boundaries remain.|
|Nested/Group Below and Visible|47135977763;47615585167; locked donor47624892098.|
|Composed donor geometry|Rotated flat47666188197; root perspective47675857012; Group rotation Clone47760139493 and Heal47824262667; rotated root to Group332/48637538041.|
|Masked/effected donor and target Groups|264/48014640719;275/48031894865;280/48040716993+48045267525;323/48453349451;328/48460211222.|
|Hard/feathered photo apertures|334/48645894002;338/48662957247;341/48670534872+48673554936;356/48704932771;368 carried Freehand/root extension.|
|Feathered root donor → Group target|368:42 carried +8 corrected method identities/API, preserving original failure and split.|
|Feathered Rectangle root donor → root target|383/49045707124: four root-target tool/scope methods plus one Group-target control,5/API.|
|Feathered Ellipse/Freehand root donor → root target|385/49048337400: eight new methods plus rootTargetCloneBelow and rootRectangleCloneBelow controls,10/API.|

Earlier descriptions excluding subsequently qualified cases are historical scope statements, not current implementation gaps. The new finding does not invalidate any of these existing passes.

## Exact late signed inputs and preserved failures

###368 — Group target

Original app3aab22b3bca94bc6341951b63a40970cc6dca206/tree8d43b9befd0f6d0a4f58384e5bb1533c66889ce3; checkf306d76593885a59656228b36006be26fbb38e66;49019806116.
Corrected app7d9dae90e34034f6c54aaa629f2f441b5694c12c/treea734377a872753c8c02a4238c6b4930fbdceacf4; check3f402b4181ca999456079dbb62ce01ff6711bca5;49024642943.

Credit42unchanged +8corrected identities per tier, not one green50-method run. Retain eight original API29 Rectangle oracle failures and the separate suite diagnostic. Only ProMaskedDonorTest changed between the two app trees,79e1431deb7f856d72d074a019fd5f6c0e315d4d→6d3602ef86536dff58ffe609cf52ba2dd14f24ea; production and color/alpha bounds stayed.

###383 — Rectangle root target

App9b43d2289c7c661dd8444b72560b82c4f2ed6a0c/treeeb1520fdefa02e0f024bc58995139b3a4f254997; check1615bd0d5fdeb2057c055f70c0f9f14f9cadaa4a;49045707124,5/API.
rootTargetCloneBelow, rootTargetCloneVisible, rootTargetHealBelow, rootTargetHealVisible plus rootRectangleCloneBelow. The last is a Group-target control. Both polarities are exercised through actual Invert.

###385 — Ellipse/Freehand root target

App2907edd66617afb126c1f77a617650e42554bf88/treeba5994efd7673ee8387217c91d4f5523e0f99c63; check1090634d33c7fc0b129f3cc44005f8f757df4276;49048337400,10/API.
Eight rootTarget{Ellipse,Lasso}{Clone,Heal}{Below,Visible}, plus rootTargetCloneBelow and rootRectangleCloneBelow. Other Rectangle root-target Heal/Visible credit stays on383. Neither383 nor385 needed a CI retry.

Private source maps:368 faad1ef94a44c8663bff7832fe4d0eebca60ff14/docs/pro-work/p09-root;383817daeb5686ff7af65f6208b21900bae5189588c/docs/pro-work/root-pair;3853e417fc6b26bcbcce296e5899e04a8d2c104b5b7/docs/pro-work/root-shapes. The latter's then-pending merge is historical; current canonical records establish integration.

Also retain338quantization/same-point fixture failures,341split polarity inputs and280API35 pre-instrumentation failure with same-pair recovery. No CI or artifact was reread for this review.

## Source applicability

SOURCE.json records the exact33-path binding. Six clone/heal core blobs, the three critical Clone/Heal/masked-donor test files, renderer/store/source geometry and relevant build inputs match signed385.

The three changed paths were reviewed:
- Workspace: separate P11 action capture/identity additions; repair owner/capture/history/reopen/export body unchanged.
- ImageExportWriter: sharpened SDR TIFF path; retained PNG writer unchanged.
- NativeWorkStore: Regular named-open/publication addition; existing Pro branch/readLinkedPro unchanged.

The Group-target default paths also remain applicable. Later sampler changes narrowly removed the both-root qualification fence for Rectangle, then Ellipse/Freehand. Twenty-four original Group-target wrapper methods are unchanged. The shared helper gained repairAtRoot=false by default, preserving previous construction/oracles/history/output. Group effect-only mask-owner/opacity additions leave old null-effect-owner masks and their native versions intact.

## Preserved supported boundary

- Native integral neutral repair target; donor transform coverage does not imply arbitrary transformed targets.
- Original/Below/Visible are actual mounted modes. Below captures the ordered prefix through the target; Visible includes the admitted upper composition.
- Required independent isolated Group stays in the retained root-feather sample. A Below prefix excluding the sole Group refuses.
- Rectangle/Ellipse/Freehand whitelist; rotation/anchor precision/Upright/source/target-treatment rules remain.
- Ancestor masks and point effects have separate qualified scopes. Clipping, pass-through, unsupported independent nesting/spatial effects retain refusal.
- Captured composite patch must be opaque. Partial donor-mask coverage over an opaque fallback is supported; nonopaque sampled payloads remain refused. Heal also requires opaque original-target neighborhoods.
-3MPsource/canvas;12MPparticipant total;4096edge;65536patch pixels;196608stored Clone+Heal donor pixels/document; existing stroke/point/decoder/Group scratch/Heal window limits.
- Root Feather's two sequential ARGB surfaces add at most24000000bytes under3MP. groupScratchBytes does not count root Feather; the separate sampler cap supplies this bound. This is allocation reasoning, not total-process/physical evidence.
- Root-shape native witnesses are64×64; large-source budget controls are metadata admission checks. Existing3MP fixture and separate physical sustained/12MP aggregate/peak-memory obligations retain their scope.

## Canonical next action and authority

Astra7679198382 directs Sol to keep the wider P09 row open for existing-Heal revision and narrow the prior Sampled Heal row's “remains editable” wording to actual creation, history and replay. This is a next suitable existing canonical carry, not a new documentation PR/gate.

No mandatory shared-file dependency was established. ProWorkspaceScreen's private repair body is Pro-owned under PARALLEL rule2 and prior exclusive claim7663642414; an initial helper claim that the file automatically required Sol was corrected before any public dependency request. Shared contracts, if actually needed by a later implementation, still go to Sol.

NEXT.md is a proposed bounded implementation/qualification handoff, not source already written, a run authorization, or a slot. Reconcile live rules/base/claims once, preserve any new work, claim exact paths before edits, and continue at the first genuinely unfinished point. Handset held.
