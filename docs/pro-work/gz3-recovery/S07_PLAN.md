# S07 package planning — authenticated first-finish witness

Status: planning only, December 14, 2026. No portable schema/version, new admission, application edit, shared source claim, runner or runtime qualification is authorized by this note. Existing refusals and budgets remain. The exposed S03 publication correction has priority.

## Authority and source basis

This refines the existing Pro3 plan [7710669153](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7710669153) under Astra [7711001777](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7711001777) and [7711939566](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7711939566), Pro2's exact reconstruction agreement [7712503429](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7712503429), and Pro5's proposed receiving policy [7712698266](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7712698266).

Read-only source baseline: actual441 bb5047d170615a0294d2448dfcd9bfc75b8812bd.

| Source | Immutable blob | Relevant boundary |
| --- | --- | --- |
| editor/EmbeddedProProjectFile.kt | d571d4b0ce45a5c41f8b905b894ab18afebb3648 | Current/Reset and selection package; standalone guard, exact original inventory, size/checksum/canonical guards |
| editor/NativeWorkModel.kt | b99e66cc269cbd3076db7b97db2af899e44e0d79 | Native/Pro/Regular state, explicit origins, derivative, finish and receiver view |
| editor/NativeWorkStore.kt | 1517cf37731adb285e77e1b9f36f0c7145af5868 | stageDerivative235–344, relink346–394, stageFinish397–415, acknowledge142–181 |
| editor/NativeWorkCodec.kt | da866128fd0037204ad2390380316289da292176 | origin defaults91–96, derivative verification998–1006 and exact native references |
| ui/RegularProSwitch.kt | 4ad09116b0a3e562de80e7b35de0c1ec8b556f37 | exact derivative comparison and one finish in prepareBring254–363 |
| editor/EmbeddedProSources.kt | 272f1120b95769c68b4a67d419bd46c1bfdaee8f | prepareAdoption101–112, adopted115–117, destructive discard119–121 |
| editor/ProLayeredFormat.kt | 5421370ba9b4cb1e31118c14f210f53d37d60c47 | opened result only has document/Reset/selection and adoption callbacks |
| editor/NativeWorkFiles.kt | 7318247f5d03a125969942e4b56cc84dee041e6f | existing store/record/derivative/draft limits |
| editor/ProPrecisionBridge.kt | 2f5da4d62401f702b8b2550c7e1f11369d94b7ac | single-placement versus at least two typed layers |
| ui/ProWorkspaceScreen.kt | 65fff4fce5a8e830a5d8b3dd0d2f2aa6d3ec6072 | explicit None and initial finished-output context |
| ui/PhotoEditorScreen.kt | 6c82f56d6bd2a95c899a96b1d083ceebb243e1f1 | captureNativeWork3015–3035; applyNativeWork3106–3133 |

The shared parent/host may change for S03. Any later implementation must reconcile the released correction and serial codec ownership before using this source assessment.

## Finite witness

One already admitted tagged-sRGB PNG16 original enters Pro, receives a real opacity edit, goes to Regular as a quantized precision derivative, receives one Exposure finish, and returns to Pro. No earlier finish is present in the pre-Exposure parent. Original source interpretation, typed profile, geometry, layer and placement identities remain distinct from the delivered derivative identity and output profile.

The package projection must authenticate the exact Current and exported Reset plus the reachable records needed to interpret this one lineage. It must not infer the pre-Exposure parent by deleting a finish from the final Current, or substitute decoded visual similarity for encoded record identity.

## Minimum reachable projection for owner agreement

The following are semantic requirements, not a proposed wire schema.

| Item | Required custody |
| --- | --- |
| Pro Current | Exact authenticated final native document and its one finish reference |
| Pro exported Reset | Its own authenticated document and required references; not silently replaced with Current |
| Pre-Exposure opacity Parent | Exact authenticated Pro revision, including mode, encoded length and digest; the source for reconstruction |
| Finish | Unchanged authenticated Exposure recipe, original parent and derivative association, input and output dimensions |
| Derivative | Original digest, byte length, dimensions, alpha and typed precision/output profile; its original parent reference |
| Origins | Explicit authenticated regularOrigin and proOrigin. A distinct earlier import/Reset parent must keep its own mapping; neither defaults to whichever receiving document is convenient |
| Regular receiving Reset | Pro5's neutral Reset proposal needs confirmation against the exact default EditDocument used by the current Reset action |
| Selection | Existing valid selected layer ID or explicit absence. Invalid selection remains a content refusal, not an optional-view fallback |
| Originals | Only originals reachable from these retained documents/parents, with exact bytes/length/dimensions and preserved typed interpretation; do not collect unrelated projects or sender history |

The old-to-new revision map must key each authenticated (mode, old SHA, old byte length) to its exact rebuilt receiving record, consistently across Current, Reset, origins, derivative parents and finish parents. Relocation changes encoded URI bytes and can therefore change native record digests; the mapping is not a string substitution. Deduplicating original bytes does not erase a per-use typed profile or geometry declaration. Missing/inconsistent reference, unsupported relation, invalid source/profile or over-budget content retains refusal before adoption.

Embedded form retains the existing plan to carry exact originals, expected derivative bytes and bounded reachable records. Linked form carries the authenticated graph and expected derivative identity, then obtains the exact original and reconstructs the derivative in the receiving store. Neither form can rely on the sender's archive, URI grants or local NativeWork files remaining accessible. The present package cannot express this graph and still correctly refuses linkedWork/linkedFinishes; removing requireStandalone alone is not a solution.

Preserve the existing 120MiB embedded file, 112MiB asset, 24-original, 128-artwork, source-dimension and native-document budgets. Any graph inventory must fit the existing envelope decision and accounting; this note does not enlarge a limit or allocate a new format. The linked file's existing6,010,000-byte cap and standalone native6,000,512-byte envelope remain existing limits, not an assertion that an unapproved graph wire already fits them. Preserve the source vault and native-store capacity/reserve, manifest/record/derivative, draft-count, six-second derivative staging, managed/native-memory and dynamic safe-pixel limits. Account for receiving graph, derivative, preview, outgoing preservation and simultaneous stages together. Capacity failure must not silently drop an outgoing root or trim its history.

## Reconstruction and one finish

1. Authenticate all required original record bytes and relations before relocation. Retain the source's typed sRGB interpretation and exact layer/placement/geometry/opacity.
2. Rebind only verified source locators in the authenticated pre-Exposure Parent and any independently required origin/Reset documents.
3. Call the existing stageDerivative on the relocated pre-Exposure Parent with required sRGB. It renders the quantized opacity result. It must match the authenticated derivative's digest, byte length, dimensions, alpha and typed precision exactly before its new parent is accepted.
4. Use the receiver's content-addressed derivative URI. Existing verifyDerivative requires local verified bytes; the two relink helpers verify those bytes before their later steps and cannot bootstrap a hash-only fresh receiver.
5. Use stageFinish with the relocated Parent, verified rebuilt Derivative and unchanged Exposure recipe; append its result once. Require receiving Current to equal authenticated Current after only the agreed locator/reference substitutions. Do not bake Exposure into the source or reconstruct the derivative from the already-finished Current.
6. Populate both origin references explicitly. Codec91–96 otherwise invents defaults from the current Regular document, derivative parent or current Pro document.
7. Keep complete derivative equality, including parent identity, in subsequent Bring behavior. The existing prepareBring renders final Current when returning to Regular and creates a neutral recipe if the derivative identity differs, avoiding a second Exposure application.

This one-photo witness retains the admitted single-placement precision path and its ownedPlacementId. The layered precision route requires at least two typed layers; this proposal creates no layered binding or outer40 dependency.

A failed source/record/output identity check remains a refusal with the populated receiver unchanged. Exact reconstruction is an acceptance condition; it is not assumed from source review.

## Proposed receiving policy, still owned by Pro5

The package plan accepts Pro5's proposed semantic projection for discussion: fresh native-work, Pro and Regular owners/clocks, mode PRO, Current/Reset from authenticated relocation, Pro entry=received Current, work0/native owner/no named target, nextWorkId1, one entry baseline with saved=null and empty Undo/Redo. Regular uses the verified pre-Exposure derivative plus one unchanged Exposure recipe as Current/entry/clean, authenticated neutral Reset, empty history and no saved authority.

This does not transport sender entry, baselines, Undo/Redo, saved target, viewport, selected tool or owner clocks. New Save must not overwrite a sender named record. It preserves Current/Reset and the agreed lineage, rather than claiming universal session-history portability.

For valid archived selection, Pro5 proposes a fresh Leaf/Layers context with receiving clocks; absent selection becomes explicit None. An integer selected index alone does not preserve absence: native decoding clamps it, while the restored None context gives the host its no-target state. Use stateForInstall and the actual installed document reference, including equal-document installation. Source/identity/selection failures must not be disguised as optional context fallback. A non-null imported context initializes the existing native-editing presentation rather than automatically enabling finished-output preview; initial Exposure-composited display remains a presentation decision for Pro1/Pro5. No durable first-warning cue is transported.

## Populated receiver is an unresolved installation dependency

Source review confirms the concrete risk raised in Pro5's proposal. NativeWorkStore.acknowledge accepts one displaced root. Its new draft list preserves existing drafts plus that one supplied root; it does not automatically park the previous active root. PhotoEditorScreen.captureNativeWork(PRO) includes the Regular companion only if its owner matches the current native root. applyNativeWork installs the incoming Regular companion as well as Pro.

Therefore, capturing the receiving Pro root and acknowledging one displaced root is insufficient by itself to preserve a separately populated, independently owned live Regular workspace. The package projection must not silently merge those unrelated states, reuse sender history as storage, or introduce multiple commits to pretend the install is atomic.

An outgoing root that already coherently owns both workspaces can be one displaced root. An independently parked draft can remain preserved only with verified catalog ownership/revision and an owner-approved installation path; its presence must not be assumed. Pro1/Pro5 must specify how independently populated receiving workspaces are preserved, or retain the existing refusal for the unsupported receiving topology. This is an unresolved owner contract, not a new blanket admission restriction invented by the package author.

## Publication and cleanup requirements

Capture the departure choice, both receiving owners/clocks/document identities, exact active NativeWork reference and catalog revision before staging. Prepare all fallible source adoption and the Regular preview before mounted state changes. At the final writer boundary, verify that same captured reference and revision; a helper reading the latest catalog at publication cannot substitute for the earlier compare-and-set intent.

The linked import needs a shared route-PRO installation. Existing openedPro/openedRegular flags require unlinked single-workspace named-open cases and cannot be repurposed to bypass that guard.

After successful acknowledgment, source adoption, committed bookkeeping and detachment of destructive cleanup handles must complete inside the same NonCancellable handoff before applying acknowledged state. Do not wait for an outer Boolean return to disarm cleanup. NativeWork release removes staging leases; Embedded discardUnadopted can remove physical files. There must be one actual owner for all staged original, derivative, finish and preview handles, including cancellation after acknowledgment. A precommit verified-catalog observer while the pending marker exists is not the final adoption boundary.

A frozen export Retry retains the exact verified sender graph and inputs, without recapturing later edits. A fresh import attempt captures fresh receiving owners and catalog intent while preserving the authenticated package content. Neither retry relaxes custody or commits a partially staged import.

## Owners and next decisions

- Pro2: exact reconstructed derivative identity/profile and producer lease handoff.
- Pro1: Pro host install and outgoing-root preservation; initial finished-output presentation.
- Pro5: receiving owner/entry/Reset and selection policy, captured-catalog final guard, atomic acknowledgment and cleanup; shared serialized writer.
- Pro3: finite package projection and existing asset/inventory/refusal/budget requirements after the owner agreement, with exact path release before any future implementation.
- Astra: scope and slot decisions after the S03 corrective priority.

Remaining agreements are the authentic neutral Regular Reset, independent populated-receiver preservation, final shared install/cleanup boundary and presentation policy. No new format, code or run follows from this note. Later decisive proof must retain sender-unavailable fresh reception, correct relocation, one Exposure, populated receiver preservation, picker cancel/wrong source/profile/missing parent/stale receiver refusal and healthy fresh retry, independent native RGB16/alpha, named Save/fresh Open and current holds.

## Coordination receipt

[Package-side agreement7713258585](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7713258585) records this planning boundary. The independent source assessment is retained alongside this document in S07_REVIEW.md. No current portable implementation or runtime proof is claimed.
