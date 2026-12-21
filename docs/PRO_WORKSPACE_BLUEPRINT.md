# Pro workspace blueprint — usable professional composition

Updated November 28, 2026 (America/Denver).

**Status: controlling Pro capability contract, supplemented by the [pre-Video completion blueprint](PRE_VIDEO_COMPLETION_BLUEPRINT.md).** The owner credits the supplied v28 functions and rejects the tool UI. Pro must use Regular’s actual inline interaction and complete P01–P16. The [December 3 checkpoint](coordination/SAFE_HALT_2026-12-03.md) retains the prior execution state. [Exact application status](WORK_LEDGER.md#current-engineering-qualification) · [Current execution](WORK_LEDGER.md#next-engineering-action--pre-video-completion).

Read with [PRODUCT_SPEC](PRODUCT_SPEC.md), [the shared workspace contract](WORKSPACE_UX_BLUEPRINT.md), [the single roadmap](GZ_ENGINEERING_ROADMAP.md), [the single ledger](WORK_LEDGER.md#next-engineering-action--pre-video-completion), [all 77 families](CAPABILITY_MATRIX.md), [release gates](RELEASE_GATE.md), [the new owner/source record](coordination/OWNER_PRO_FEEDBACK_2026-11-28.md), and [the November 28 execution handoff](coordination/CODEX_PRE_VIDEO_COMPLETION_HANDOFF_2026-11-28.md). These current contracts supersede conflicting older interaction wording. Frozen snapshots remain historical evidence.

## 1. Product result and evidence boundary

Pro must let a person construct and revise an image from independently editable layers, masks, objects, adjustments and effects. The person must be able to tell what is selected, what a control changes, how to revise it, and whether the work is saved. A collection of panels or passing helper tests does not establish that result.

**Historical PRO-01 intake, before PR #68:** the owner specifically reported the following. The repaired v28 behavior now has scoped phone credit; do not reproduce these old failures as new findings. The latest remaining complaint is the different/confusing Pro tool navigation, described in the completion blueprint.

The earlier report:
- Pro uses an unnecessary New / Open media → Back to Options / New canvas / Open photo as new document hierarchy. The photo command must say **New Photo**.
- Add layer → Shape layer produces an object they cannot immediately move.
- The blend presentation appears to offer many separate effects while its opacity control does not explain its selected-layer ownership.
- Shared controls and layouts must match across workspaces; Pro needs the complete professional feature set, particularly useful selection and masking.
- GIF Maker works in the supplied phone check. Do not ask for the same successful check again without a changed dependency or new failure.

The screenshots establish the menu wording and hierarchy. The written report establishes the attempted shape and blend workflows. They do not provide an app manifest, timings, touch trace, or a new performance benchmark. Source inspection confirms the shape routing problem and menu/opacity duplication; runtime regression reproductions remain Codex's implementation evidence. [Pinned findings](coordination/OWNER_PRO_FEEDBACK_2026-11-28.md#source-findings).

At November 28 blueprint intake, the reviewed main was **cf6d029f3e2c325a97909232db262e827ab6f939** and the qualified application was PR #64 **ed0f21af028090839135a39d5b502020d78d8b8f**. The v27 GIF phone artifact came from PR #62 **4114238397a2bb8c27a302082b68aec35eb0bdae**. The five relevant Pro/header/model files were byte-identical between the v27 source and the reviewed main. Those earlier results keep their scope. The v28 handset artifact is pinned in the [PRO-01 engineering receipt](coordination/PRO_01_ENGINEERING_RECEIPT_2026-11-28.md). The [stable-target receipt](coordination/PRO_02_STABLE_TARGET_RECEIPT_2026-11-28.md) pins the newer qualified engineering baseline.

### Authority classification at the original PRO-01 intake

The table below records the original intake. Its shape/source/duplicate-opacity defects were subsequently repaired and the supplied v28 functions passed. The [latest directive](coordination/OWNER_PRE_VIDEO_COMPLETION_DIRECTIVE_2026-11-28.md) and current completion blueprint control dispatch; no new device/performance evidence is inferred.

| Classification | What is settled |
| --- | --- |
| Direct owner requirements | Pro-first engineering; New Photo wording; common control locations; useful movable shapes and independent professional editing; full unfinished scope; GIF functional phone pass; less owner-mediated back-and-forth. |
| Source findings | Shape creation selects STYLE; movement handles only MOVE; new-shape bounds are not drawn in STYLE. Pro nests its photo source action. Layer opacity is duplicated in Transform and Blend. Sixteen blend enum values each select a rule on a layer. |
| Engineering decisions in this blueprint | Direct creation actions in one Options surface; selected-object manipulation contract; one canonical layer-properties editor; separate layer/effect instances for independent contributions; the finite PRO-01 slice followed by substantive Pro development. These are reasoned decisions, not fabricated owner quotations. |
| Unresolved facts | Exact installed build/device from the screenshots, any additional runtime failure beyond the supplied paths, measured new interaction performance, and wider media/device acceptance. Investigate without making them a blanket stop. |
| Owner-only decisions retained | Formal workspace locks, actual scope reduction or gate override, final release/legal/distribution decisions and publication. Codex investigates/implements/measures support tiers within required scope autonomously; this latest authority clarification supersedes any older blanket tier-approval reading. |

## 2. The same app shell, with distinct professional tools

Reuse the existing dark palette, type/spacing tokens, shared header, controllers and lower tool region. Correct the shared presentation and target routing. Do not rebuild the application shell or copy a desktop menu bar onto a phone.

| Shared location | Required behavior |
| --- | --- |
| Header row 1 | GZ Editor Pro leading; **Options** at the trailing top-right safe edge. |
| Header row 2 | Workspace selector at the same leading anchor; identical Undo then Redo arrows at the trailing anchor. An optional Back action may not shift the selector. Use the same reserved context slot/order in every workspace; no fake enabled Back action in a root context. |
| Canvas | Image/object first. Accurate target bounds and active editing guides remain visible when chrome is hidden. |
| Lower safe edge | **Tools** at the same leading anchor, active tool/target context centrally, common expand/collapse control trailing. Properties open in the same supporting region above it. |
| Context region | Child Done/Cancel, selection Apply/Cancel and GIF playback occupy their defined context region. They do not displace Options, the selector, history or Tools. |
| Empty / loaded / busy | Common anchors stay stable. Empty guidance is noninteractive, disabled commands explain the actual reason, busy state reflects the same mutation guard as the handler. |

**Historical PRO-01 correction specification, now qualified:** the former optional Back button was inserted before the selector only in some workspaces. Reserve its existing 48dp context slot consistently, including a noninteractive spacer when absent, so it cannot move shared controls. Regular also adds a 7dp horizontal / 3dp vertical outer header gutter that the other callers do not share. Use the existing Regular gutter as the common reference, apply it once in the shared presentation, and remove the caller duplication; verify screen-space positions against safe bounds. This is a bounded shared-layout correction; it does not change what Back does.

For the same device/window class, shared controls use the same coordinates within their anchors, names, ordering and visual states. Window adaptation may change panel geometry consistently across modes. It does not justify workspace-specific history styles, different Options placement, or a shifted selector. Compact screens use the shared lower panel; wider supported windows may use a consistent supporting pane without losing selection or changing command ownership.

Use at least 48dp non-overlapping control targets, safe system-bar/cutout insets, reachable 320dp layouts and 200% text. Custom canvas controls need descriptive target/value/state semantics and numeric or accessible actions for gestures. [Android touch guidance](https://developer.android.com/develop/ui/compose/accessibility/api-defaults) · [semantics](https://developer.android.com/develop/ui/compose/accessibility/semantics) · [supporting panes](https://developer.android.com/develop/ui/compose/layouts/adaptive/canonical-layouts).

### Tools and properties

Pro reuses Regular's actual inline presentation: Tools expands the same supporting region, a persistent peer strip selects one active deck, and Layers is an inline deck rather than a second dialog. Use **Layers · Select · Mask · Transform · Paint · Repair · Shapes · Adjustments · Effects · Subject · Canvas** as each real workflow becomes available. This supersedes any reading of the old Tools-home wording that allowed a Pro-only modal chooser/stack or large flat inspector.

**Blend mode and Layer opacity have one canonical home in Layers' selected-layer properties.** Show the layer name/type and explicit Content/Mask/effect target where relevant. Numeric/reset/subtool presentation follows Regular. Tools have distinct inventories, not distinct navigation systems. [Full presentation and target contract](PRE_VIDEO_COMPLETION_BLUEPRINT.md).

A property panel is not an unexplained change of canvas gesture ownership. Shape fill/stroke editing must not silently make a selected shape immovable. Explicit Paint or Select & mask tools can own strokes, with their target and gesture mode visible. Do not expose future tools as working or fill the interface with inactive promises.

## 3. One Options surface and plain command names

**New Photo** is the exact visible photo-document command in Regular and Pro, and the corresponding child-photo replacement command where available. It invokes the existing guarded New/Open transaction. There is no intermediate New / Open media wrapper or Back to Options pseudo-command for that action.

Keep the common command sequence: media creation/opening actions; Open project; Save project; Save project as; Export; Reset all edits; Delete; Help. Context-specific creation rows are allowed because the source operations differ. Common header/tool anchors and the relative order of common commands do not vary.

| Command | Ownership and effect |
| --- | --- |
| **New Photo** | Prepare a new photo document through the existing picker and dirty-departure rules. Cancel, unavailable source or stale result keeps current work. This replaces work only after the existing protected transaction succeeds. |
| **New Canvas** — Pro only | Create a deliberately configured blank composition, with its own canvas/background intent. It is a direct, distinct Options action, not a duplicate of Delete or a prerequisite submenu for New Photo. Current unsaveable zero-layer behavior is an interim limitation until R2 qualifies a true canvas-only document. |
| **Add Photo** under Add layer | Insert a photo layer into the current composition. It does not replace the document and therefore is not a duplicate of New Photo. Keep one insertion home in the layer workflow. |
| **Open project** | Select an existing named project or separately labeled recoverable Working draft. Preserve the qualified ownership, cancellation and stale-Open protections. |
| **Save project / Save project as** | Update the intended named identity / create an independent identity. Preserve exact-revision acknowledgement and newer dirty edits. |
| **Export image / Export GIF** | Render the active output using existing immutable-job/provider ownership. Export does not mark native edits saved. |
| **Reset all edits** | Existing retained-media, one-undoable-transaction contract. |
| **Delete** | Existing confirmed current-session clear, preserving originals, named saves and independent export retries. |
| **Help** | Brief current task/target instructions in this single major-action home; no old File/More routes. |

Regular already has a direct photo source action. Collage keeps its actual **Add photos** operation. For the completed PRO-01 slice, existing GIF routes kept their supported **Open video / Open GIF / Add photos** callbacks; that slice did not authorize a fake unsupported entry. The current completion program implements a real **New photo sequence** action and remaining G06/G07 behavior with their own tests. Protect passed playback/encoding while making those required additions.

A suitable small adapter replaces an OPEN_MEDIA wrapper with the already-declared media choices and invokes their existing handlers directly. Preserve unique semantic IDs, stable creation order, enabled/disabled reasons, protected busy allowances and menu Back dismissal. Validate the final displayed command list, not just its wrapper. Pro's photo action precedes New Canvas. Do not let an enum sort silently restore the old order.

Other tool-specific selectors, such as the sixteen blend choices, can remain dropdowns. The requirement removes unnecessary major-action nesting; it does not ban useful tool selectors.

## 4. Direct object manipulation: shapes must behave as objects

### Required immediate path

**Options → New Photo → Tools → Layers → Add layer → Shape layer → drag the shape.**

After insertion, the native shape is selected in the layer list and canvas, its bounds are visible, and a normal one-finger drag on its body moves it immediately. No discovery of a hidden Transform panel is required. Fill/stroke properties can remain available while object manipulation is active. The implementation may reuse the existing MOVE machinery or a shared object-interaction adapter; it must satisfy the observed path, not just change a default enum.

The first batch includes **move, uniform resize, rotation and precise values for the existing transform model**. Full nonuniform/perspective/warp/path editing remains required in the named later families. The first batch is a useful direct-manipulation workflow, not an assertion that all P04/P06/P07 geometry is finished.

### Target and gesture contract

1. Select an existing shape/image through its Layers entry or the explicitly active object-selection interaction. Show the same target name/type in the lower context and properties.
2. In object selection/Transform/shape-property contexts, the selected object has interactive transform bounds. A body drag translates it; a corner handle scales uniformly; a distinct rotation affordance rotates it. Provide numeric X/Y, scale and angle, with visible units and honest current limits.
3. Use the actual native object geometry projected through layer, canvas and viewport transforms. Test non-default zoom/pan, rotated objects, overlapping layers and source crop geometry. Do not use only the whole image viewport or a stale axis-aligned rectangle as the hit region.
4. Resolve target and gesture role on pointer down, including deterministic handle precedence. Capture the document revision, layer identity and pre-gesture transform once. A later selection/reorder/recomposition cannot redirect the held gesture.
5. A completed manipulation commits one content-history transaction. Pointer cancellation, an interrupting second pointer or canceled tool draft restores the captured state only while the gesture still owns that target/revision. If another authorized revision, reorder, replacement or ownership change invalidates the target, discard only this gesture's owned draft/preview and preserve the new authoritative document/history exactly. Never publish an old whole-document snapshot over newer or unrelated committed work. Cancellation creates no content-history entry.
6. Preserve the existing two-finger canvas navigation. If navigation begins during an object drag, cancel that draft before navigation; do not leave a partially moved object. A consumed object gesture cannot also toggle chrome.
7. Free unconsumed canvas taps keep the one-tap chrome contract. When object-selection mode consumes a tap to select an object, it must not also hide the controls. Preserve accessible reveal and active guides. Do not change Regular/Collage gesture semantics to implement Pro selection.
8. Layer selection is view/target state, not a content edit. Hidden, zero-opacity or locked states must be visible and recoverable through Layers/properties. Zero-opacity recovery remains reachable after removing the duplicate Transform opacity control.
9. Operate within existing validated ranges until a separate geometry change qualifies wider bounds. Do not silently clamp a gesture and imply unrestricted positioning. Tiny/overlapping handle targets need unambiguous hit resolution plus numeric alternatives; merely drawing handles is insufficient.
10. Undo/Redo, Save/Open, linked Regular↔Pro custody and decoded export preserve the geometry and leave unrelated layers unchanged.

Retain shape/vector data rather than baking a moved shape into an image. Do not reset a shape's fill, stroke, mask, blend, opacity or source relationships merely because it is selected or moved. Empty canvas and capacity errors leave existing work intact.

[Adobe's transform documentation](https://helpx.adobe.com/photoshop/desktop/crop-resize-transform/resize-adjust-resolution/transform-images-shapes-and-paths.html) supports explicit selected targets, bounds, interior movement and precise transforms. Immediate activation after shape insertion is GZ's mobile interaction decision.

## 5. Blend mode, opacity and independently editable contributions

### Correct semantics

A selected layer has **one blend mode and one layer opacity**. Its mode selects how its contribution combines with the backdrop. Changing Hard light to Lighten on that same layer retains its opacity. A mode choice is not a new effect instance.

Show these together:
- **Layer: Shape layer 1** (or the actual selected name/type).
- **Blend mode: Hard light**.
- **Layer opacity: 40%**.

Switching selected layers loads the newly selected layer's values. An edit to one layer must not change any other layer's mode/opacity. No per-blend-mode opacity cache is added. Preserve all sixteen current enum values, serialized compatibility and verified blend math. The owner's approximate count is not a new requirement to add modes.

Independent control works through independent contributions:

| Editable target | Example settings | What must remain independent |
| --- | --- | --- |
| Layer A | Hard light, 40% | Changing A's opacity/mode leaves B's properties intact. |
| Layer B | Lighten, 75% | Selecting B shows 75%; switching back to A restores A's actual values. |
| Future effect instance on A | Its own implemented parameters, enabled state and supported opacity/mode | This is a separately identified effect in an ordered stack, not another entry selected in A's layer-mode dropdown. |

Adding or duplicating a layer is a deliberate layer operation with an obvious target, one history step and independent editable state. Do not invent automatic duplicate layers when choosing a blend mode. The first batch must demonstrate the two-layer example through ordinary UI, history, named reopen and independently decoded pixels.

### One editing home and truthful feedback

- Keep **Layer opacity** only in the canonical layer-properties/Blend surface. Remove the duplicate slider in Transform; a navigation affordance can open the same canonical properties surface.
- Normal is a choice in the mode selector. A separate Restore Normal button that performs that identical mutation is unnecessary and should be consolidated into that selector.
- Do not label brush opacity, mask density or effect strength as Layer opacity. They affect different data and need explicit target descriptions when implemented.
- Keep a concise description of backdrop/scope and current target. Explain a neutral/no-overlap result inline rather than disabling valid modes or requiring a tutorial modal.
- Hidden, bottom, transparent, zero-opacity and empty paint layers can legitimately yield unchanged pixels. Ordinary valid mode choices remain selectable under the real mutation guard.
- Busy, stale target, pending departure and protected export states must behave consistently between presentation and callback. Preserve the qualified selected-layer/held-Save guards.
- Slider changes display live correct pixels, and the completed gesture forms one undoable change. A no-op property selection must not inflate history.

[Adobe layer opacity/blend](https://helpx.adobe.com/photoshop/desktop/create-manage-layers/apply-layer-effects/set-layer-opacity-and-blending-modes.html) and [GIMP modes](https://docs.gimp.org/3.0/en_GB/gimp-concepts-layer-modes.html) support these ownership semantics. [GIMP editable effects](https://docs.gimp.org/3.0/en/gimp-using-layer-effects.html) and [filter blending options](https://docs.gimp.org/3.0/en/gimp-filters-common.html) distinguish independent effect records. Do not add a Fill slider until content-versus-effect fill semantics are actually implemented and tested.

## 6. The substantive Pro program

The single ledger orders the batches. These names identify deliverable slices inside existing families; they are not new capability IDs, competing roadmaps or permission to defer required scope after launch.

| Slice | Existing scope | User-visible result and continuation |
| --- | --- | --- |
| **PRO-01 — coherent basic composition** | S04/S08, P01/P04/P07, targeted P06/P10 and S01/S03/S06 dependencies | Direct New Photo, consistent anchors, immediately movable/resizable/rotatable shapes, one clear independent-layer Blend/opacity workflow. Complete the exact first-batch exits below, then continue substantive Pro work without another routine owner relay. |
| **PRO-02 — editable composition foundation** | R2/P01–P04 plus necessary R1 | Versioned stable layer/target ownership, valid canvas-only documents, groups/clipping/locks/multiselect and bounded reference compositing. Preserve legacy flat projects and native bridge custody. Build the foundation needed for masks early; do not make all unrelated R1 work a prerequisite. |
| **PRO-03 — useful selections and editable masks** | R3/P05/P08 plus relevant P02/P03 | Deliberate content/mask/selection/channel targets; combine/revise selections; paint reveal/conceal/partial masks; overlay and mask-only inspection; refine, transform, save and export editable masks. Masking was the first R3 priority. Preserve its [qualified software paths](PRE_VIDEO_CHILD_EVIDENCE.md#current-pro-dispositions) and outstanding physical and owner checks. |
| **PRO-04 — precision and production tools** | Remaining R3/P06–P11, completing P07–P10 | Precise transforms/paths, full brush dynamics, source-safe retouch, ordered effects and native fidelity, followed by declared interchange/actions. Complete remaining R2 rendering/capacity exits as their dependent workloads require. |
| **PRO-05 — Subject & Background and deformation** | R4/P12–P16 | Isolate/refine a subject, replace a background, remove a bounded object and reshape/retexture a region with editable sources, masks and transforms. No runtime AI. |

R2–R4 are large packages: split their implementation into reviewed functional PRs with explicit prerequisites, file ownership and observable exits. A bounded mask slice may proceed once its actual R2 target/schema/render dependencies are qualified; it need not wait for unrelated capacity expansion or interchange work. This does not waive any R2 exit or justify unqualified group/filter masks.

After Pro's required engineering outcomes, continue all retained R1/R5–R8 work and the gated later phases. While one Pro outcome awaits an actual device/owner observation, continue independent authorized Pro work. Do not call PRO-01 completion an AAA product milestone or stop the entire program after three superficial UI changes.

### All sixteen existing Pro families and required children

| Family / status at intake | Required completion scope retained |
| --- | --- |
| **P01 PARTIAL** | Independent image, shape, paint and adjustment records; legacy Text render/read; complete layer editing, sixteen blends, source references, history, native reopen and decoded output. Current 12-layer baseline remains until capacity evidence changes it. |
| **P02 OPEN** | Stable layer tree; group/ungroup, isolated default and explicitly versioned pass-through semantics; group opacity/mask applied once; stable clipping base, names, visibility/locks, multiselect, align/distribute and ordering. |
| **P03 OPEN** | Deterministic bounded CPU reference/tile compositor; explicit working-space/alpha/effect order, halos and seams; caches/proxies, stale-render rejection, resource teardown, preview/final parity and measured physical device capacity. |
| **P04 PARTIAL** | Source/layer/canvas/viewport geometry; canvas resize distinct from image resampling; deliberate zero-layer size/background/alpha/save/reopen/export and disclosed output limits. |
| **P05 PARTIAL** | Rectangle/ellipse/freehand/polygon; contiguous/global color and luminance selections; add/subtract/intersect/invert/grow/shrink/feather; saved selections/channels; linked/unlinked layer/group/filter masks; grayscale mask painting and refinement. |
| **P06 OPEN** | Nonuniform scale, skew/perspective/pivots, numeric input, guides/rulers/snapping and correct inverse mapping through zoom/crop/reopen/export. PRO-01 basic handles do not complete these advanced operations. |
| **P07 PARTIAL** | Native vector objects and cubic/Bézier paths; path booleans, fills/gradients, stroke joins/caps/dashes. No new Pro Text authoring; existing legacy records stay readable/renderable. |
| **P08 PARTIAL** | Explicit paint-layer/mask targets; opacity/flow/hardness/dab spacing/stabilization; supported pressure/tilt with finger fallback; rights-cleared texture brushes; deterministic source-space replay, alpha erase and zoom consistency. |
| **P09 PARTIAL** | Fixed/aligned clone; current/current-and-below/visible sampling; immutable donor revision, explicit undoable resampling; editable spot/heal/patch/conventional inpaint and local dodge/burn/blur/sharpen/grain. Existing point stamps do not complete this workflow. |
| **P10 PARTIAL** | Ordered effects/styles with layer/filter/group scope and masks; shadows/strokes/bevel/displacement, conditional blending and defined alpha/effect order. Independent effect records retain their own editable settings. |
| **P11 OPEN** | Native fidelity first; named record-level OpenRaster/PSD subsets, loss reports, unsupported-record preservation and reusable document actions with preflight and atomic commit. No universal PSD claim or silent flattening. |
| **P12 OPEN** | Manual/assisted subject trace and keep/remove marks, conventional bounded segmentation, cancellation and deterministic fallback; original plus editable matte. |
| **P13 OPEN** | Background removal/replacement with photo/color/gradient, mask restore, linked subject transforms and correct alpha through reopen/export. |
| **P14 OPEN** | Hard/soft edges, holes, hair/fur, translucency and similar-color fixtures; feather/choke/expand and halo/fringe cleanup; manual correction and explicit difficult-edge limits. |
| **P15 OPEN** | Bounded conventional inpaint/clone/patch/seamless blend; immutable editable inputs and unchanged pixels outside declared processing support. No invented unseen-detail promise. |
| **P16 OPEN** | Reversible mesh/liquify push/pull/expand/shrink/freeze/thaw; chosen-region/face/body reshaping and material retexture; versioned coordinates, masks, transforms, cancel/reopen/export. |

No status is promoted by this document. Seven PARTIAL and nine OPEN is an inventory classification, not a completion percentage.

### What an acceptable mask workflow actually does

A user selects the content or mask thumbnail/target deliberately; the canvas and properties identify that choice. They create a selection, add/subtract/intersect it, revise its edge, and convert it to an editable mask. Painting white/reveal, black/conceal or intermediate coverage changes the mask while original pixels remain intact. They inspect overlay/mask-only/composite views and can return to a prior mask state without rebuilding the document.

Linked versus unlinked transforms are explicit. Transforming content must not accidentally move a mask intended to stay fixed; transforming a linked pair must not apply geometry twice. Saved channels are not confused with visible layers. Group/filter masks are enabled only when their scoped renderer exists.

Acceptance includes a hard-edged object with a hole, a soft edge, and representative hair/fur/translucency or similar-color cases as the refinement family is developed. Test against light, dark and image backgrounds, at different zoom levels, with independently decoded alpha. An honest difficult-edge limit must be recorded and manually correctable; a renamed Select & mask panel or a rectangle-only fixture is insufficient.

[Adobe mask targeting](https://helpx.adobe.com/photoshop/desktop/create-masks/layer-masks/edit-and-refine-layer-masks.html), [GIMP selection operations](https://docs.gimp.org/3.0/en/gimp-tools-selection.html) and [guided foreground refinement](https://docs.gimp.org/3.0/en/gimp-tool-foreground-select.html) inform this interaction design. They do not prove a GZ algorithm or authorize runtime inference.

## 7. Architecture and durability constraints

Retain Kotlin/Compose and existing native document codecs/controllers. Introduce versioned target/tree/mask/effect records when the selected family needs them. Reuse working raster/math and source custody. C++ or GPU work requires measured workload benefit, reference parity, memory/cancellation/maintenance and licensing evidence; it is not a remedy for a misrouted shape gesture.

| Dependency | Required engineering behavior |
| --- | --- |
| Target identity | Stable native layer/object/mask/effect identity and expected document revision; indices are presentation positions, not durable mutation authority. If existing identity is inadequate for a specific new operation, add the smallest versioned compatible representation. |
| History | One acknowledged completed gesture; bounded, logically correct Undo/Redo; no canceled drafts in committed history; rollback only while the gesture owns the target/revision, otherwise discard its draft without overwriting newer work; preserve source-bound reset and clean/entry baselines. |
| Source / record custody | Originals read-only, immutable shared assets reference-owned, new/failed/stale preparation cleans only its own resources; old healthy projects remain readable. |
| Save / recovery | Native object properties and supported history survive named reopen and the applicable real new-process lane. Acknowledge exact captured saves; keep newer edits dirty. Do not call Activity recreation process death. |
| Regular ↔ Pro | Existing single Discard / Save current work / Bring current work / Cancel surface, no named save for Bring, retained editable parents through repeated mixed edits and final Save from either mode. |
| Reset / Delete | Preserve the canonical distinct transactions, linked-session ownership, named saves, original hashes, unrelated drafts and independent export retries. |
| Render / export | Current revision output only; preview and final use the same declared geometry/mask/alpha semantics. Export fidelity checked independently, with honest limits and staged provider recovery. |
| Capacity | Retain 12-layer/4096-edge and established schema/heap/test budgets until reference/resource/physical-tier evidence supports a change. Large-image capacity is real later work, not a raised constant. |

Preserve the [documented software results](PRE_VIDEO_CHILD_EVIDENCE.md#shared-reliability-and-protected-repair-dispositions) for workspace and child recovery, RV5 retry and portable bundles. The Regular revoked-grant and changed-provider work and broader physical provider and second-device checks remain open. A separate provider or device check holds only its affected outcome. A concrete custody defect that prevents a selected Pro exit is repaired as its named dependency; independent Pro work proceeds.

## 8. PRO-01 engineering acceptance

Start with a reproducible baseline for the exact owner path. Keep source-supported diagnosis separate from runtime evidence. Do not spend another cycle establishing the already-known historical GIF or Regular parser repairs.

| Exit | Decisive evidence |
| --- | --- |
| **E01 — direct common commands** | Actual taps open New Photo directly in Regular/Pro and preserve the child-photo owner. Pro New Canvas is distinct. No wrapper/Back to Options or duplicate displayed command ID. Each existing GIF source callback and Collage Add photos still dispatch correctly. Dirty/cancel/failure/stale cases preserve their existing transaction. |
| **E02 — shape authoring to manipulation** | Real Add layer → Shape layer then immediate body drag without switching tools. Visible target/bounds; move, uniform resize, rotation and precise controls work. Compare actual pixels and native geometry; unrelated layers stay equal. Save/reopen/decoded PNG retains the same shape. |
| **E03 — gesture ownership** | Non-default zoom/pan, rotated object and overlap; handle versus body hit resolution; one history step per completed gesture; Undo/Redo exact restoration; second-pointer/cancel restores the owned baseline. Inject an independent authoritative revision during a held gesture: subsequent stale cancellation discards only its draft and preserves that new document/history. No consumed drag or selection tap also toggles chrome. |
| **E04 — independent layer properties** | Two overlapping layers with different visible contents: A Hard light/40%, B Lighten/75%. Alternate selection, change A, change A's mode while retaining A's opacity, then history/reopen/export. B stays unchanged. Normal remains reachable; zero-opacity recovery works; only one layer-opacity editing home exists. |
| **E05 — shared presentation** | Compare common-control bounds and real coordinate reachability across Regular, Pro, Collage parent/child and both GIF routes in empty/loaded/busy states. Include portrait/landscape, insets, 320dp and 200% text; confirm disabled/selected/value semantics and numeric/accessibility alternatives. |
| **E06 — custody integration** | Changed shapes/properties remain editable after named Save/Open and new-process recovery, including a linked Regular↔Pro sequence. Preserve both inherited linked and standalone Regular lanes, failed source replacement, Close/Delete and independent retry ownership. Report exactly which live-kill versus cold-reopen boundary was exercised. |
| **E07 — integrated qualification** | Preserve all 313 inherited Android identities and substantive safety/output/limit assertions, plus justified new regressions. Full JVM/build/signing/API29/API35 at final candidate, affected review, exact raw receipts and artifact identity. Verify relevant input identity at merge and rerun checks material changes invalidate. No weakening limits or unchanged retries until green. |

Tests that assert only shape existence are insufficient for E02. Semantics actions alone are insufficient for hit testing; actual pointer input and visible bounds/pixels are required. Independent raster tests remain essential for output correctness. If an inherited test names a deliberately removed duplicate/menu route, map it to the new route while retaining its identity and safety intent; document the reason.

Use targeted tests during implementation. Run broad qualification at coherent checkpoints and for the final signed candidate. Verify application, tests and relevant build inputs at merge and retain the tested signed artifact when they match. Preserve each meaningful failure and diagnose it; routine correction iterations do not require an owner relay. Documentation-only work does not trigger application rebuilds or suites.

### Performance evidence

Record input-to-feedback and input-to-correct-pixels separately, representative cold/warm interaction samples, memory/temp growth and sustained behavior for the selected workload. Establish any new workload-specific budgets prospectively before comparing a repair; report actual device/heap/input and uncertainties. Do not announce universal frame-rate or desktop parity from emulator timings.

Keep the existing Regular Open limits, GIF 6-second sampled-motion and 15-second Save fixture limits, pixel/fidelity assertions, schema limits and managed-heap tier unchanged. The latest generic GIF pass does not replace B2/F03 timing measurements.

## 9. Focused handset credit and current engineering autonomy

The owner has now reported that the supplied v28 functions work. Credit the script at that scope; do not request it again unchanged. Lance rejected the v28 tool presentation. The later inline controls have scoped engineering evidence and still need owner acceptance. During active engineering, continue the authorized internal batches toward one coherent integrated pre-Video candidate. For the original dispatch, see the [November 28 execution handoff](coordination/CODEX_PRE_VIDEO_COMPLETION_HANDOFF_2026-11-28.md). The original focused script below records what was supplied; it is not a new relay gate.

The [PRO-01 engineering receipt](coordination/PRO_01_ENGINEERING_RECEIPT_2026-11-28.md) pins the delivered v28 APK, exact source/runs, hash and signature. The focused owner check covers:
1. New Photo and consistent Options/Tools/history locations.
2. Add shape, immediately drag, resize and rotate; Undo/Redo.
3. Two independent layers with different blend/opacity settings.
4. Save/reopen, a short linked Regular↔Pro continuation and exported appearance.

Codex performs automated/source/output/recovery qualification; Lance should not be asked to discover basic gesture failures or repeat all earlier successful checks. Keep outstanding masking, device and family requirements visible alongside their scoped results.

During active engineering, continue the next unblocked authorized Pro slice under the ledger until the integrated package reaches its engineering gates. Do not stop for approval of routine implementation choices, harmless setup corrections or every diagnostic. Escalate only a genuine owner-only scope decision, essential missing access/input without an alternative, a higher-priority restriction, or a specific material limitation; keep independent work moving.

## 10. Research register and limits

Official sources were reviewed November 28, 2026. Their behavioral guidance informs the decisions above; GZ's enumerated scope and constraints govern implementation. Do not copy proprietary code/assets, claim competitor parity, or treat reference documentation as proof of GZ capability.

| Primary source | Design point used |
| --- | --- |
| [Adobe layer opacity and blending](https://helpx.adobe.com/photoshop/desktop/create-manage-layers/apply-layer-effects/set-layer-opacity-and-blending-modes.html) | Layer-owned mode/opacity; Fill has distinct content/effect semantics. |
| [Adobe transforms](https://helpx.adobe.com/photoshop/desktop/crop-resize-transform/resize-adjust-resolution/transform-images-shapes-and-paths.html) | Explicit target, visible bounds, drag/scale/rotate and precise values. |
| [Adobe adjustment layers](https://helpx.adobe.com/photoshop/desktop/create-manage-layers/color-adjustment-fill-layers/adjustment-and-fill-layers-overview.html) | Editable adjustment instructions remain separate from original pixels. |
| [Adobe layer masks](https://helpx.adobe.com/photoshop/desktop/create-masks/layer-masks/edit-and-refine-layer-masks.html) | Content versus mask target and partial-coverage editing. |
| [GIMP layer modes](https://docs.gimp.org/3.0/en_GB/gimp-concepts-layer-modes.html) | Independent layer blend choices; effect depends on backdrop. |
| [GIMP layer effects](https://docs.gimp.org/3.0/en/gimp-using-layer-effects.html) | Ordered, revisitable, native-saved effect instances. |
| [GIMP filter options](https://docs.gimp.org/3.0/en/gimp-filters-common.html) | Filter-specific blend/opacity and preview are distinct from layer mode selection. |
| [GIMP selections](https://docs.gimp.org/3.0/en/gimp-tools-selection.html) | Manual selection tools, combine modes and edge controls. |
| [GIMP foreground selection](https://docs.gimp.org/3.0/en/gimp-tool-foreground-select.html) | Guided keep/remove refinement with inspectable results; no universal edge-quality promise. |
| [Android target sizing](https://developer.android.com/develop/ui/compose/accessibility/api-defaults) | 48dp targets with enough layout space to avoid overlap. |
| [Android semantics](https://developer.android.com/develop/ui/compose/accessibility/semantics) | Target/value/state descriptions and alternatives for custom gestures. |
| [Android canonical layouts](https://developer.android.com/develop/ui/compose/layouts/adaptive/canonical-layouts) | Supporting tool panes with consistent adaptive behavior. |

## 11. Scope protected throughout

All 77 families and their required children remain. Regular photographic processing/RAW/color/catalog/batch/creative/stickers, complete Collage and GIF, remaining R1/RV5, device/accessibility qualification and later Video remain required. No Regular Masks/Histogram/Create collage UI; no new Pro Text authoring; preserve legacy content and authentic Pro paint/vectors/adjustments.

No runtime AI/ML, ads, subscriptions, IAP, watermark, account/cloud dependence or source overwrite. Fully offline, US $3.99 as a one-time purchase. Four explicit owner workspace locks precede Video. All-five editing acceptance precedes final English/Spanish onboarding. Finished app and Greenezone website precede Play Console. Public publication requires explicit owner approval. This blueprint grants no completion percentage, workspace lock or release acceptance.
