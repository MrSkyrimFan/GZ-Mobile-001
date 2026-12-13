# P05 linked and fixed masks — original requirement review

## Status and authority

Read-only reconciliation under Astra #251/7678186090, after P04 B READY and submission407. Root is GPT-6 PRO; Sol owns canonical dispositions and integration. This review does not itself change a canonical status or reserve a slot.

Source baseline actual405 `53eafaf0064141a08d99f5fd1f8bdc5c72965d38`, tree `b47753a58a973082e28b6bef8fdebf3eb50d88c8`. Actual406 `110d31bf3dca4eab080b952bc4489c405cc6ebd1` changes one Collage test and two canonical records; it preserves the mask source. P04 submission407 changes Image size and two related fixtures only. No P05 source or test edit, new CI invocation or receipt reread accompanies this map.

**Outcome:** the original contract, retained method-specific receipts and current source support the declared linked/fixed Group/filter behavior. No concrete new owner/action/observable difference or relevant changed-input qualification gap was found. Recommend disposition of the existing engineering row, with limits retained; no new implementation or replay is proposed.

## Original required result

The original P05 family requires linked/unlinked layer, Group and filter masks, independently editable selection/refinement/paint, explicit targets and native persistence. The mask workflow says that fixed coverage must not accidentally follow transformed content and that linked geometry must not be applied twice. Group/filter routes are enabled only when the scoped renderer exists.

Primary repository sources on the baseline:

- PRO_WORKSPACE_BLUEPRINT.md, blob `b17dd0318cd6a7d9dc4947bd2946a7faf1886f23`, P05 family and “What an acceptable mask workflow actually does.”
- PRE_VIDEO_COMPLETION_BLUEPRINT.md, blob `94d39df4406434fb96a394dd5653b21ec4c214db`, selections/editable masks.
- GZ_ENGINEERING_ROADMAP.md, blob `0fccf4bf74c0168b1e9f0b931fceb39072b85129`, R3.
- OWNER_PRO_SCOPE_ADDENDUM_2026-11-27.md, blob `13b287117d0f2c521806b74d4bd7c3f83b53cbc9`.
- Actual405 PRE_VIDEO_CHILD_EVIDENCE.md, blob `d7aad53a0b18b3dbdb08d51d1501eec309acfaed`.

The existing row “Remaining linked/refined masks across supported owners” still begins Implementation remaining but records successive qualified outcomes through268. The later381 brush-opacity route appears under P10. The historical opening is not evidence that another arbitrary graph variant is required.

## Owner, action and observable result

| Owner/action | Observable result | Retained evidence |
| --- | --- | --- |
| Photo mask Link/Unlink and Position | Linked coverage follows content once; fixed coverage retains independent placement | Qualified photo-mask row;46195402640,46622408133, native projection and later fixed/perspective receipts |
| Selected photo filter mask | Linked offset follows the horizontal photo flip; fixed coverage keeps captured orientation |47594310118; decoded PNG, history, named reopen, paint ownership |
| Whole-Group content offset/scale/rotation | Linked composition coverage follows children once; fixed coverage stays on canvas |47597858944,47724528383 |
| Directly selected nested isolated Group | Linked masks move; fixed, ancestor and sibling masks stay independent; outside ancestor clipping refuses |249,47990460076 and corrected47992158055 |
| Whole-Group saved selection and refinement | Feather/Grow/Shrink retain saved channel, strokes and link/fixed placement |47612135009,47756850126 |
| Individual Group-effect placement | Selected effect alone links/unlinks and changes numeric placement; selected/descendant Group transform applies once; painting uses inverse placement |268, `linkedEffectMaskMovesWithNestedGroupAndFixedOwnersStayIndependent` |
| Individual Group-effect copied selection/refinement/paint | Chosen effect gets an independent copy; Feather/Grow/Shrink and paint preserve channel, neighboring effect and composition mask |268, `savedSelectionRefinesAndPaintsOnlyTheChosenEffectThroughNamedOpen` |
| Individual Group-effect brush opacity | One effect's stroke opacity stays distinct from Flow and Partial; whole-Group mask keeps its separate restriction |381, original49041086525 plus corrected49042515729 |

Each row retains its own source, signed receipts and limits. This is not one aggregate run.

## Live public controls and ownership

Whole-Group: Layers → selected Group → Mask, through ProGroupMaskWorkspace/ProGroupMaskPanel. The real `pro-group-mask-link` and `pro-group-mask-position` controls expose Link/Unlink and Position, with offsets/scale/rotation. Linking changes the relationship without moving coverage immediately. Separate imported-base placement remains separate.

Individual effect: Layers → selected isolated Group → Effects → selected effect → Mask, through ProGroupFilterPanel/ProGroupFilterEditor and ProEffectMaskPanel. The real `pro-effect-mask-link` and `pro-effect-mask-position` controls expose Link/Unlink and Position; the status identifies Linked to group or Fixed to canvas. Selection base, refinement, paint opacity, Flow and Partial remain independently targeted.

Root checked current ProGroupFilterPanel's `ownsCaptured`: mounted panel, live availability, external owner, no stroke, exact current document and mask identity are all required. `withGroupEffectMask` replaces only the expected attachment of the exact selected Group and effect. Whole-Group controls bind work, revision, session and target. Retired controls cannot redirect to another mask.

ProLayerArrangement collects typed composition and effect attachments, including descendant Groups. Replacement checks the exact composition object or exact effect and attachment. Only linked placement transforms; fixed objects remain unchanged. Disabled masks/effects retain their authored relationship. Group content/placement is built before the normal one-checkpoint commit with existing render/source/resource gates.

The native composition order remains children → ordered Group effects with their own coverage → whole-Group composition mask → parent composition. ProGroupMaskPlacement uses the output grid and inverse mapping for paint. Codec placement/link fields and native version guards preserve v137 placement, v138 selection/refinement and v141 effect-owned brush opacity.

## Decisive retained mounted tests and honest pixel scope

`ProFilterPlaceUiTest#linkedEffectMaskMovesWithNestedGroupAndFixedOwnersStayIndependent` mounts a nested Group with two separately masked effects, independent fixed Group/ancestor masks and protected sibling. It uses the actual controls, checks unchanged output on Link, translation/scale/rotation, independent hole centers, inverse painting, stroke cancellation, Unlink then Group movement with exact fixed mask retention, retired Link and placement Apply, Undo/Redo, named open and original bytes.

Its independent interior pixel oracle excludes a 1.5-pixel raster-edge band and checks more than7,000 interior pixels. Full-array PNG equality is additionally checked across named reopen. The interior oracle does not independently establish every raster-edge pixel.

`ProFilterSelectUiTest#savedSelectionRefinesAndPaintsOnlyTheChosenEffectThroughNamedOpen` separately checks copied saved channel ownership, editable Feather/Grow/Shrink, retained paint/placement, history prefix, stale Apply, native v138 and named PNG.

Whole-Group methods already include `wholeGroupMaskPlacementPreservesVectorAndImportedAlphaAcrossMountedEdits`, `groupCanvasTransformKeepsLinkedMaskWithContentAndLeavesFixedMaskInPlace`, and `nestedGroupTransformsLinkedAndFixedMasksWithoutChangingTheParentOrSibling`.

The matching codec methods cover v137/old forms, downgrade and shared budgets, nested ownership and native/proxy coordinates. They remain model/codec evidence with their own scopes.

## Preserve split receipts and original failures

268 final head `fc32ca7224d0e73c19342c642852e8c9223add74`, tree `bb017b578496b084b6fb194ea2a89168e9edd8f8`, actual merge `80924ae503d7cec163ea6f22253db1cd4d965979`.

|268 run|Retained per-tier result|
|---|---|
|48011319847|8/10 passes; two UI fixtures fail on invalid scroll requests|
|48015215319|Placement passes; selection reaches premature retained-history read|
|48022261569|Corrected selection1/1 passes|

Ten distinct methods per API across separate inputs. Earlier48008683626 retains13/14 and its stale-Link fixture diagnosis. API35's48013296200 infrastructure receipt has zero completed tests. Fixture corrections preserved safety assertions; they did not weaken product thresholds.

381 retains nine controls/API from49041086525 and one corrected mounted pass/API from49042515729. Original visibility failure and converter error remain. Parent-first scrolling repaired the fixture; the product and output assertions stayed intact. The mounted literals distinguish opacity/Flow/Partial: coverage/RGB153/115,204/89,179/102. Reduced-opacity records are bound to the exact effect owner; whole-Group composition masks still require100% stroke opacity. Source/mask/group/sibling custody, stale callbacks, history, named v141 and independent PNG remain at that proof boundary.

[268 PR and exact receipt table](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/268).
[381 PR](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/381).
[381 READY](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7662555442).
[381 durable handoff](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/3733e3aded8516116270063af799ebf0214789d6/docs/pro-work/fx-opacity/HANDOFF.md).

## Exact current fixture identities

|File|Current blob|Compared qualified source|
|---|---|---|
|ProFilterPlaceUiTest.kt|264fce8f207e74d99276b680e17b0ec842daf7a4|268 finalfc32ca72; identical|
|ProFilterSelectUiTest.kt|de3251acb92afe429194b41434918c439e280918|268 finalfc32ca72; identical|
|ProGroupFilterUiTest.kt|7f16140d147a9b6eb60603776a75b030e1d163d4|381 corrected9bef743b42576e27b4309bcf64dda587226ec2d2; identical|

Unchanged fixtures alone do not establish unchanged production. Intervening production changes receive a separate applicability review below.

## Limits and proposed canonical disposition

Production applicability is confirmed for the retained method scopes. Recommend qualifying only the existing linked/refined-mask engineering row for its declared supported owners, replacing stale blanket wording in place and retaining prior evidence and original failures. Sol/Astra own that disposition.

Preserve source/precision/projected/frozen-mask/parent-effects/clipping/hierarchy/resource admissions. Group effect pixel bases and canvas-extent attachments remain outside that mask form. Unsupported Group-effect Bring retains the editable native owner. This does not establish masks for every broader spatial effect or an unbounded selection/graph matrix. Whole-Group stroke-opacity restriction remains.

P05 production-size responsiveness, sustained brush behavior, peak memory, physical/OEM evidence, difficult-edge refinement-family requirements, Q01, workspace acceptance and handset release remain separate. No physical or broad mask-family acceptance credit follows from this engineering map.

## Intervening source applicability

Independent source comparison is CLEAR for the retained method scopes. Corrected381 is `9bef743b42576e27b4309bcf64dda587226ec2d2`, tree `015b0a8d935b48958df4c2fa9abdecc11538c8c1`.

From corrected381 to405, the critical Group mask model, codec, effect stack/tree/arrangement/store, mask panels/editors, native ProRaster, projection, coverage and refinement kernels are byte-identical. Workspace changes are three hunks/seven lines for P11 photo Blend+Opacity capture, dialog argument and recording allowlist; the Group-mask route, history and preview spans are unchanged. ImagePipeline's later Regular edge-lightening and bitmap-ownership refactor preserve ordinary decode size/software sRGB and borrowed-input ownership on the neutral fixture inputs; the new correction branch is inactive.

From268 to current, optional effect ownership and reduced brush opacity preserve legacy null effectId/full-opacity strokes. Native137/138 interpretation stays, while141 fences the new owned form. Group inset-bevel admission adds an eligible effect without changing old Invert behavior. Whole-Group null-owner/full-opacity guards accept the existing composition masks. ProRaster's eight-line new analytic-photo Feather scratch admission is inactive because the fixtures' photos have no analytic photo mask; their Feather is Group-effect selection coverage. Later perspective eligibility is likewise inactive on those ordinary photos. Preview stale-result and Group-action owner changes retain or strengthen protection.

Linked/fixed placement math, inverse paint projection, selection/refinement sampling, ordered replay, density/inversion and effect-before-composition rendering order remain unchanged. No changed dependency requires a duplicate268 or381 run for these exact outcomes.

Root checked current ProGroupFilterPanel ownership and actual Link/Position actions; ProLayerArrangement's linked-only transform/translation loops and exact typed replacements; and the mounted independent pixel oracle and named reopen assertions. Root also bound the fourteen listed current model/panel/test blobs to the prepared407 tree. That carry changes Image size only and does not invoke this route differently. Full app/test identities still differ; no current whole-APK qualification is claimed.

Three independent bounded helpers covered original requirements/receipts, live production controls/native behavior, and intervening source applicability. All completed; no helper read CI/artifacts, changed application files or dispatched checks. See SOURCE.json for exact identities and semantic applicability.

Final recommendation: Astra/Sol can disposition the existing linked/refined-mask engineering row for the declared supported owners. Preserve all limitations above, each original failed input and separate passing receipt. No automatic new variant or test matrix is required by this review.
