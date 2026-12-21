# Codex handoff — complete the pre-Video professional app

> **Historical November 28 dispatch.** This package preserves the owner’s scope and the original application and evidence. The [December 3 safe halt](SAFE_HALT_2026-12-03.md) records the earlier hold. Follow Lance’s latest direction through [Astra’s operating role](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/main/docs/PARALLEL_HANDOFF.md#operating-roles) for authorization. See [issue #463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463) for new entries and [the #251 index](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7708488650) for carried decisions and holds and [main](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/main) for current repository source. The [work ledger](../WORK_LEDGER.md#current-engineering-qualification) retains qualification and artifact custody.

November 28, 2026 (America/Denver). **Original engineering dispatch.** Read this entire handoff and its new blueprint/audit/research documents before editing. The owner relay supplies the exact commit containing this package; resolve all relative references at that commit, then compare live main and preserve any newer authorized work.

The owner reports that the supplied v28 functions work, rejects Pro's tool-use UI, and directs a full completion program. Pro must use Regular's actual easy inline tool pattern with Pro tools. Complete the remaining required Pro, Regular, Collage, GIF and shared pre-Video scope before presenting one coherent final phone package. The owner does not want a relay after each small implementation or diagnostic.

## 1. Authority and exact starting point

| Item | Exact reference / boundary |
| --- | --- |
| Audit documentation baseline | add7f9261c291e7189ecb1bf7797e10cba658b60, PR #71 |
| Qualified application | a737086480f8f5188afb51492c28a1144ad3a3fc, PR #70; qualified app tree f16275a3c7cc2b52c772d89503988adf396c8967 |
| Qualified Android inventory | 326 per API29/API35 at candidate and exact merge, all inherited identities retained; JVM/build/signing and three process routes recorded in the stable-target receipt |
| Owner-observed v28 | PR #68 app 9fbd563acd7b37bf78adcecf04a05c26e4c40b14; 0.12.16 Test/code28; SHA-256 d75b2a2bb72ccb00cf7bebad4fe27896ff2ec309a3c7d033f2a9e3eaf270a216 |
| What this handoff changed | Documentation, audit, execution contracts and scoped phone credit only. No new application implementation, APK or runtime result. |
| Current priority | Regular-style Pro tool presentation, real image masks early, complete remaining R2–R4; parallel/interleaved R1/R5/R6/R7 through pre-Video R8 readiness. |
| Preserved gates | Four explicit owner workspace locks before Video; all-five editing acceptance before final EN/ES onboarding; finished app and website before Console; explicit public publication approval. |

Standing agreed branch/PR/review/qualified-merge authority applies once Lance directly resumes. Diagnose, implement, independently review, test, repair failures, integrate and continue. There is no arbitrary one-experiment rule and no owner approval required for ordinary algorithm/library investigation, bounded dependency repair or a justified test-harness correction. Preserve failures and explain what each new observation resolves. Do not retry unchanged failures until green or weaken established limits.

A genuine owner-only scope decision, essential inaccessible input with no authorized alternative, higher-priority restriction or unresolved material limitation may block its named action. State it precisely and continue independent authorized work. Do not convert a missing physical observation into a blanket engineering stop.

## 2. Read and align the actual environment

Read once, in full:

1. [AGENTS.md](../../AGENTS.md).
2. [Latest owner directive and pass scope](OWNER_PRE_VIDEO_COMPLETION_DIRECTIVE_2026-11-28.md).
3. [Pre-Video completion blueprint](../PRE_VIDEO_COMPLETION_BLUEPRINT.md).
4. [Complete source audit and all 77 family mappings](PROFESSIONAL_APP_AUDIT_2026-11-28.md).
5. [Primary research and boundaries](PROFESSIONAL_REFERENCE_RESEARCH_2026-11-28.md).
6. [PRODUCT_SPEC](../PRODUCT_SPEC.md), [shared UI contract](../WORKSPACE_UX_BLUEPRINT.md) and [Pro child requirements](../PRO_WORKSPACE_BLUEPRINT.md).
7. [Single roadmap](../GZ_ENGINEERING_ROADMAP.md), [matrix](../CAPABILITY_MATRIX.md), [release gates](../RELEASE_GATE.md), [continuity](../CONTINUITY.md), and the active sections of [WORK_LEDGER](../WORK_LEDGER.md#next-engineering-action--pre-video-completion).

Use the [PRO-01](PRO_01_ENGINEERING_RECEIPT_2026-11-28.md) and [PRO-02](PRO_02_STABLE_TARGET_RECEIPT_2026-11-28.md) receipts to establish the exact baseline. Do not restart completed 25/50 alignment, frozen-appendix intake, selected-Open scheduling analysis, legacy format capture or prior qualification audits absent a specific new dependency.

Inspect applicable AGENTS files and actual project-local plans/blueprints/routing notes in your environment. Reconcile their active directions to this committed package, preserving original historical intake. Record which paths were actually inspected/updated and the repository ref. A cache points to the repository instead of becoming a second live roadmap. Do not claim to change an unavailable file, alter global agent configuration, override higher-priority rules or touch unrelated projects. New source, handoffs and evidence stay in this repository; no source clone/mirror or local handoff copy on the owner's SSD/OneDrive.

## 3. First bounded implementation: make Pro work like Regular

### User-visible exit

From loaded Pro, Tools expands the same inline supporting region as Regular. A persistent peer strip selects one active deck. Layers is an inline deck, not a second modal. Selecting a layer and changing a tool remains obvious; Content/Mask state appears when supported. A newly inserted shape remains selected and immediately manipulable. One layer-properties home owns Blend mode and Layer opacity. Options, history, workspace selection, tools, gutters and chrome behavior stay in their common locations.

Use the blueprint's canonical Pro taxonomy: **Layers / Select / Mask / Transform / Paint / Repair / Shapes / Adjustments / Effects / Subject / Canvas**. Do not expose unfinished tools as working buttons; add their real decks as the program implements them. Tools expands the inline dock; the existing trailing toggle handles collapse/expand. Transform contains its warp/liquify subtools. Layer creation and layer mode/opacity belong in Layers; Shapes edits selected vector geometry and routes new-layer creation there. Mask owns its Reveal/Conceal and brush controls; Paint owns paint-layer content, sharing the engine without a duplicate mask editor. Do not duplicate a property editor or add another task-launcher menu. Numeric and categorical control presentation follows Regular, with clear layer/mask/effect ownership.

### Exact source to start from

- Regular reference: `ui/PhotoEditorScreen.kt` Tools callback and `ui/EditorDock.kt` active deck/chips/adjustment controls.
- Shared anchors: `ui/EditorWorkspaceHeader.kt`, existing workspace command and mode adapters.
- Pro presentation: `ui/ProWorkspaceScreen.kt`, `ui/ProStudioMenus.kt`, `ui/ProGradePanel.kt`, relevant `ui/ProPhotoshopPanels.kt`/canvas adapters.
- Native/history/render/store modules are qualified dependencies, not disposable UI code. Preserve `ProModel`, `ProStore`, stable target identity, gesture transaction and linked-parent invariants unless a named outcome requires an owned change.

Record actual integration/file owners before edits. The UI owner may extract/reuse the smallest shared presentation primitive but must prove Regular's existing behavior and layout are preserved. Root integrates changes to the large shared Pro screen; agents must not concurrently overwrite it. Independent test/review work can proceed in parallel.

### Decisive baseline and exits

Capture the current difference through real navigation at the exact baseline: Regular opens inline; Pro opens its modal chooser/stack. That is a usability contract mismatch, not evidence that the passed shape or blend engines broke. Do not re-run old red shape reproduction as a substitute.

Verify peer switching, inline Layers selection, property targeting, actual pointer hit regions, one-gesture Undo/Redo/cancel, no drag-induced chrome toggle, Save/Open, linked Bring and decoded output. Test populated decks plus busy states in portrait/landscape, 320dp/200% text, system insets and accessibility. Existing header-only evidence is not full-panel evidence. Map changed UI assertions to the new route while retaining every inherited identity and safety/output intent. Independent review must inspect actual screens/interactions, not only semantics calls or helper results.

Qualify the coherent internal integration under the current [project verification rules](../../AGENTS.md#engineering-behavior). Continue the next workstream directly and reserve owner handset testing for the integrated package.

## 4. Continue through the whole authorized program

The blueprint supplies detailed contracts and observable exits. Workstream letters are implementation organization, not new capability IDs or a second roadmap.

| Workstream | What to complete | Dependency and autonomy |
| --- | --- | --- |
| A | Pro's Regular-style inline tool presentation and clear targets | First visible integration; preserve protected current behavior. |
| B | Native image coverage, separate Content/Mask targets, Reveal/Conceal, overlay/mask/composite views, native persistence and independently decoded alpha | Stable IDs are already qualified. Use real source geometry and isolated compositing; retain legacy masks and exact old linked derivatives. Start early, not after unrelated interchange. |
| C | All remaining P01–P16 children: tree/groups/clipping/locks/multiselect, tiled composition/canvas-only, compound selection/channels, transforms/vectors/brushes, real retouch/effect stacks, interchange/actions, subject/background/refinement/removal/warp/retexture | Follow representation, color, geometry and renderer dependencies; do not mistake one working slice for a completed family. |
| D | All remaining R01–R18: real RAW/managed precision/color, optics/detail/merges, catalog/metadata/variants/sidecars/batch, complete creative/typography/privacy and at least 500 real stickers, truthful export | Can proceed on independent modules while Pro progresses. Set shared color/source/format contracts before integrating; retain Regular's simple UI and exclusions. |
| E | Remaining R1/S01–S08, precise G01–G08/C01–C04 gaps, RV5 and F03/B2 | Interleave actual dependencies. Protect passed GIF playback/seek and Collage layouts; implement missing photo-sequence/timeline/recovery and selected-tile inheritance instead of redoing them. |
| F | Complete pre-Video engineering/device readiness, all-family/child evidence reconciliation and one owner delivery | No false completion with missing capabilities or essential evidence. Prepare four finite acceptance dossiers; owner locks remain pending until explicitly given. |

Record each user-visible result, relevant source and decisive evidence in the existing ledger. Use targeted checks during implementation and full qualification at coherent checkpoints and for final delivery. Keep one owner handoff for the complete integrated package.

If execution limits interrupt an active batch, preserve the exact state and next action in the ledger. For an owner-requested halt, wait for Lance’s direct resume and use the checkpoint. Keep the complete pre-Video delivery gate.

## 5. Non-negotiable correctness and product contracts

- Preserve all 77 IDs and every required child in the roadmap/Pro table. Keep measured, source-inspected, fixture-tested, handset-observed and owner-accepted states distinct. A family is not complete from a label/button/compile or test count.
- Regular is photographic development; Pro is editable layer/object/mask composition. Reuse UI components and numeric kernels, not an untargeted duplicate Regular inventory. No Regular Masks authoring/Histogram/Create collage surface and no new Pro Text authoring; preserve legacy decoding/rendering.
- Keep direct New Photo, layer Add Photo, New Canvas, source-specific GIF/Collage actions and one Options home distinct. Delete clears the active working owner; Reset retains defined media and is undoable. Preserve independent named saves, originals and export retries.
- Keep one Discard / Save current work / Bring current work / Cancel switch in both directions. Bring needs no named Save and retains editable native lineage through repeated mixed edits and eventual Save from either workspace.
- Treat selected layer/content/mask/effect and source geometry as a versioned transaction target. Stale completion/cancellation cannot mutate a replacement owner or roll back a newer revision.
- General working draft, named project, child transaction and pending external export are different owners. Preserve exactly acknowledged generations/history and do not auto-Apply a recovered Collage child.
- Retain v5–v7 byte fixtures, v8 stable IDs, historical render semantics and exact linked-parent derivatives. Introduce explicit transactional upgrades when new capabilities require new representation.
- Audit source findings include RV5 unchecked stage rename/deletion. Publish/validate the replacement before retiring a healthy stage; inject publication failure and verify the old job remains recoverable.
- No runtime AI/ML, cloud/account, telemetry, ads, subscription, IAP or watermark. Inspect every new code/font/profile/sticker/dependency license before integrating. Kotlin stays primary; native/GPU work needs a measured correctness/performance reason and applicable Android compatibility.
- No arbitrary SDK/library or advertised camera/device/PSD support. Implement/measure the declared feature/variant matrix. Conventional fill/subject selection must be editable and honest about limits.
- No architecture reset, broad Regular repaint, unrelated feature removal, premature Video, website work, final onboarding, Console setup or publication.

## 6. Evidence and review

Preserve all **326 baseline Android test identities** and their substantive assertions. Add meaningful cases for new risks; UI route changes may require a documented assertion mapping, not coverage deletion. Retain original failing attempts.

The final coherent signed candidate requires JVM, builds, signing, API29/API35, applicable independent new-process recovery and independent decoded outputs. Verify source and relevant build inputs at merge and promote the exact signed artifact when they match. New source and format features need numerical or external-reader oracles.

Review the relevant risks below. Use bounded independent review when it adds evidence:
1. Interaction, discoverability, target ownership and accessibility.
2. Numerical/native/format/source custody and compatibility.
3. Lifecycle, provider/export recovery, performance and inherited coverage.

Preserve the existing dense Regular acceptance: twelve projects, API29 256 MiB/API35 192 MiB managed heaps, migration 12 s/112 MiB, metadata list 150 ms/8 MiB/zero decodes, selected Open 650 ms/64 MiB/exactly one recipe decode, warm median 300 ms. Preserve GIF 6-second sampled-motion and 15-second Save limits and full fidelity. Do not transfer a tiny fixture result to the historical handset workload. Set additional representative capacity budgets before seeing the result; distinguish preview feedback from correct final pixels and provider copy time.

A real runtime failure triggers causal investigation and justified correction/experiment. Continue engineering until solved within authorized scope; no automatic owner relay after a miss, no unchanged retries until green, no renamed workload/relaxed gate. Missing optional trace metadata does not by itself invalidate proven application behavior, but evidence limits must be explicit.

## 7. Final delivery to Lance

Deliver one integrated, uniquely identified test APK from its actual qualified build. Verify manifest, signature, package/storage isolation, size and SHA-256. Include the direct APK download when supported and link the pinned source and test receipt. Label any ZIP clearly.

Give:
- A plain-language list of implemented capabilities and how to find them in the common layout.
- Exact candidate/merge/raw-receipt identity, review dispositions, compatibility/device limits and any genuinely unavailable external evidence.
- Short task-based phone cards for new Pro composition/masks/retouch, Regular RAW/catalog/batch, added Collage/GIF behavior, and shared recovery/navigation. Do not ask for repetition of all already-passed checks.
- Expected visible outcomes and a simple way to report a mismatch: build, workspace, last few actions, expected/actual result; screenshot or recording if convenient. No technical vocabulary required from Lance.
- Four clearly separate workspace acceptance/lock requests only when their complete required engineering exits are met. Do not infer a lock from this handoff or prior “works.”

Update the one ledger/matrix/canonical docs accurately. Full professional/release acceptance remains separate from engineering qualification. When all authorized engineering is done, the next owner action is the integrated phone acceptance run; Video follows the four explicit locks.
