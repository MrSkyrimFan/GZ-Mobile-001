# Cancel successor: current-base evidence review

This is a source-only applicability review, not an additional runtime result. It supports preserving the existing API29/API35 Cancel proof while preparing the three exact leaves on Sol's eventual actual Pro 1 merge.

## Qualified source and required preimages

Qualified combined app: 4c8e2069257c741892b452ba74913782eac12da2, tree 6d6e7c97cefbeb61d8d549addd87336f5ad40a4d.
Released Pro 1 parent: e0a46816ba25d833b471ffe6a1ebe83712d25023, tree 79b364a14277f55a60dfb4fd6f423b92fcca89d4.
Corrected Pro 1 READY: 99138f26aac24decf8b36c8be08fb298bbbb8b8d, tree d1f4a8ecfd782ddf412a820be7da717559177cc8, based on #417.
#418 actual main: 891761e18422cc9bad9c9b09fb2cf7a35ca7b8b3, tree 270e10100ee38c3cdf563c79bf42b8405d3458ed.

Required actual preimages after the parent merges:
- ProWorkspaceScreen.kt: 48f17a02949f63099665becbe49cf710bc4c1866.
- ProEffectActionDialog.kt: cc9aa044f5e1f5f65d7a17d422883e0795f72d25.
- ProActionCancelTest.kt absent.

Qualified replacements:
- Host 53240fc1238b0d021373993a247faeb196657aa1.
- Dialog de6f3982fa625e97b91caaf5ba60c1dad48f87ff.
- Test 463032ed6afe3e39b307571f73de0a5b93235fae.

Do not assume an unobserved merge matches these preimages. Root must verify actual main and every relevant delta before making eligible READY. Sol alone owns Standard and integration.

## Exact dependency delta

Root and the independent source helper directly compared complete recursive trees, rather than relying on a merge-base diff. Both trees have 1123 entries and neither is truncated. The difference from released Pro1 e0a46816 to corrected READY99138f26 is exactly the sixteen previously reviewed #417 leaves plus AndroidProSavedSelectionGestureTest.kt to c6573736baa0754872845fb6cfffb056a0958686. CANCEL_CARRY_DELTA.json preserves every before/after blob.

The qualified combined source already contains all five #418 guidance leaves, with the dialog extended by Cancel. No Pro production dependency changed in the reviewed parent correction. The saved-selection fixture is not invoked by the Cancel selector or its helpers.

## Shared caller review

ProActionCancelTest directly mounts ProWorkspaceScreenContent and uses Effects → ordered effects → Saved actions.

The shared SaveNameDialog is never mounted: the prior named project is seeded using ProStore.save, and the action dialog has its own OutlinedTextField. Shared Unicode/default-name validation does not participate.

WorkspaceTransferDialog is not mounted. Both tested Activity Back events are consumed by the action-state branch: draft to library, then library to editor. The fixture asserts zero parent onBack calls. The changed Regular, Collage, creative, privacy and sticker controls are not mounted.

#418 guidance was already in the tested combined tree. It does not add a new Cancel dependency. Preserve all its five qualified leaf identities on the successor.

## Journey, failure and recovery

The fixture begins with two real PNG originals, a selected photo with one Invert effect, a prior named project, both Undo and Redo entries and an existing action with protected stored bytes.

It retains the old library Close and Draft alpha Cancel callbacks, cancels alpha normally, opens Draft beta and invokes each retired callback. Beta must remain with its exact name. Current beta Cancel returns to the usable library. Draft gamma exercises current Activity Back, then another Back closes the library without workspace departure. A separate fresh Save creates one exact supported action successfully.

Every stage preserves full document/history, selected layer, content/source revisions, saved target, prior named project, existing action bytes and original photo bytes. These are the actual scoped observations from run49172025491, 1/1 on each tier, with no runtime retry.

The fix binds cancellation to draft identity, guards outer Close during a draft/removal, and resolves the current draft for Activity Back. Removal's previous identity guard and exact-object Save guard remain.

## Limits and standing engineering direction

This review adopts Astra/Lance7681962964 in the existing handoff: identify the starting state, stale-callback fault, adjacent callers, actual refusal and successful way forward, and preserved evidence limits. Frozen inputs are not changed or rerun.

Retained semantics callbacks deliberately exercise stale events. Fresh buttons use the fixture's touch path. This does not establish physical handset/assistive-technology behavior, Activity recreation, process death, cold named UI reopen, every action type, removal-dialog behavior or all of S03. Seeded Undo/Redo entries establish preservation, not how the earlier edits were authored. Rendering/output code is unchanged, so no new decoded image result is claimed.

The old guidance compile miss and source-parser lesson remain preserved; current composed source/callers were inspected. No new dispatch or gate was added.

After actual parent integration, carry only the three leaves, confirm the qualified blobs and unchanged neighboring work, post READY and wait for Sol's slot. No additional Android repetition is justified by this reviewed source delta alone. Helper completed and stopped.
