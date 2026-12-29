# Complete the four current workspaces — implementation blueprint

Original implementation blueprint of November 28, 2026 (America/Denver). See the [Daily Operation Policies](WORKFLOW.md) for current operating rules. Controlling implementation detail under PRODUCT_SPEC and GZ_ENGINEERING_ROADMAP. Follow Lance’s latest direction through [Astra’s operating role](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/main/docs/PARALLEL_HANDOFF.md#operating-roles) for authorization. See [issue #463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463) for the live queue and [main](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/main) for current repository source. The [work ledger](WORK_LEDGER.md#current-engineering-qualification) is the canonical qualification record. The December 3 pause is a [historical checkpoint](coordination/SAFE_HALT_2026-12-03.md).

## 1. Required outcome and current baseline

At the November 28, 2026 intake, Lance accepted the supplied v28 functional phone paths and rejected Pro's modal tool navigation. His directive established Regular's familiar interface pattern throughout Pro, the complete professional capability inventory, extensive verification and sustained engineering without routine owner-mediated relays. The v28 phone observations retain their tested scope. [Faithful owner record](coordination/OWNER_PRE_VIDEO_COMPLETION_DIRECTIVE_2026-11-28.md).

At that historical intake, documentation was pinned to `add7f9261c291e7189ecb1bf7797e10cba658b60` and the qualified application was PR #70 `a737086480f8f5188afb51492c28a1144ad3a3fc`. Its reviewed candidate and exact merge each passed 326/326 ordinary tests on API 29 and API 35, JVM/build/signing and three recovery paths at their recorded boundaries. Lance tested the older v28 artifact from PR #68, which has its own 319-case qualification. See the [ledger](WORK_LEDGER.md#current-engineering-qualification) for current qualification.

[Implementation audit](coordination/PROFESSIONAL_APP_AUDIT_2026-11-28.md) distinguishes functioning foundations, missing features, source-confirmed risks, and missing evidence. [Primary research](coordination/PROFESSIONAL_REFERENCE_RESEARCH_2026-11-28.md) supplies the external behavioral references. The [77-family inventory](CAPABILITY_MATRIX.md) and every R0–R11 child in the [single roadmap](GZ_ENGINEERING_ROADMAP.md) remain required. A feature's presence, engineering qualification, phone observation and formal acceptance are different facts.

The program covers all unfinished R1–R7 work and R8 engineering preparation for Regular, Pro, Collage and GIF. The initial sequence placed Pro presentation and usable masks first. Preserve the [qualified Pro foundations](PRE_VIDEO_CHILD_EVIDENCE.md#current-pro-dispositions) and completed R0 repairs. Four formal owner locks still gate Video. Later Video, all-five acceptance, bilingual onboarding, website/Console and release work retain their complete scope. Continuous dependency/asset rights checks apply now.

**Completion is finite:** use the retained family/child requirements and the observable contracts below, not a moving promise to implement every future competitor feature. Specialized prepress/CMYK/spot, books, tethering, plugins and vendor ecosystems remain later owner decisions, as the roadmap already states. No required existing child is demoted to optional, post-launch or an unexplained limitation.

## 2. Regular is the presentation reference

### What must change

Pro's modal tool directory, separate Stack window, long action row and different properties structure describe v28 at intake. P01 qualified the Regular-style persistent inline strip, one active deck and inline Layers in Pro. Preserve those interactions and verify changed paths against the retained checks and open handset scope. [P01 child dispositions](PRE_VIDEO_CHILD_EVIDENCE.md#current-pro-dispositions).

Use Regular's approved palette, type, spacing, DockChip/SingleAdjustment patterns, expansion and image-first layout. Share small presentation components where useful. Preserve Regular's tool behavior and the qualified Pro document, render, save, history and transfer controllers.

### Exact interaction contract

| Element | Required behavior |
| --- | --- |
| Header | Keep the shared title/Options row, selector and identical Undo/Redo arrows, reserved context Back space and safe insets. No new workspace-specific top toolbar. |
| Tools | Same lower leading anchor in every current context. A tap expands the inline dock, matching Regular's existing Tools action. The existing trailing expand/collapse control toggles it. Tools never opens a Pro-only tool-directory modal. |
| Peer tool strip | Remains visible while the dock is expanded. Selecting a visible peer tool changes the active deck in one tap. Horizontal overflow follows Regular's established pattern; retain strip position and reveal the active chip. Do not reorder tools by recent use. |
| Active deck | Exactly one task deck above the strip, using short subtool chips and focused controls. No giant scrolling list of every possible property, nested tool-directory pages, or a duplicate dock competing for the same task. |
| Target context | Fixed location for actual layer/object name and type; content/mask/channel/effect target when applicable. A target change is explicit. Opening a panel cannot silently retarget a stroke or commit content. |
| Layers | Inline list in the same dock, with selected state, name/type/thumbnail, visibility and implemented lock/mask indicators. Select a layer directly in this list. Use bounded scroll or expansion within the deck for long trees. |
| Layer properties | Blend mode and Layer opacity have one editing home inside Layers. Layer opacity is not brush opacity, mask density or effect strength. Normal remains in the selector. Preserve independent values and zero-opacity recovery. |
| Context actions | Apply/Cancel, child Done/Cancel and playback retain their existing adjacent context region. They do not move common controls or become extra Save/Export homes. |
| Options | Retain one flat ordered menu: supported source actions, Open project/Working drafts, Save, Save as, Export, Reset all edits, Delete, Help. Preserve New Photo, distinct New Canvas/Add Photo/Replace image and child-specific ownership. |
| Chrome | One unconsumed canvas tap hides/restores chrome. Active guides and accessible reveal survive. Gestures owned by a tool never also hide chrome. |
| Empty/busy/unavailable | Fixed anchors and clear truthful reason. Keep valid supported choices available when their pixels legitimately make no visible difference. Do not ship fake enabled future tools. |
| Adaptation | Same interaction pattern for the same window class, with safe insets, landscape, narrow 320dp windows, 200% fonts, TalkBack and numeric alternatives. Entire active decks, including busy states, must be tested—not only the header fixture. |

Use at least 48dp non-overlapping effective touch targets. Retaining Regular's appearance does not require copying an inaccessible constraint; any necessary shared sizing correction must preserve its approved behavior and be checked in both modes. Source component dimensions alone are not proof of actual hit regions.

### Pro tool homes

This taxonomy implements the owner's tool navigation requirement. The canonical strip order is **Layers · Select · Mask · Transform · Paint · Repair · Shapes · Adjustments · Effects · Subject · Canvas**. Keep supported tools reachable and add an entry when its workflow exists.

| Home | Contents and target |
| --- | --- |
| Layers | Add Photo/paint/shape/adjustment, inline tree, select/name/order/duplicate/remove, groups/clipping/locks/multiselect as implemented, one Blend/Layer opacity editor. Add layer choices remain here; shortcut code may navigate here but must not expose another duplicate mutation home. |
| Select | Selection tools and combine mode; color/luminance range, polygon, grow/shrink/invert/feather, saved selections/channels. Creating a mask from the active selection navigates into Mask with explicit ownership. |
| Mask | Selected content/mask distinction; the single home for mask Reveal/Conceal, partial coverage and mask-brush parameters; density/edge controls, linked/unlinked behavior, overlay/mask-only/composite views, disable/restore/remove mask. |
| Transform | Object movement/scale/rotation and precise values; nonuniform/skew/perspective/pivot/guides/snapping; the later Warp/Liquify subtools. Preserve immediate shape manipulation while its style deck is active. |
| Paint | Paint-layer content only: brush properties, eraser, dynamics, stabilization and texture choices. Mask painting uses Mask's canonical controls; share the brush engine/components, not a second editable mask-property home. No ambiguous generic Draw mode. |
| Repair | Clone, heal, patch, conventional removal and local retouch, with donor/sampling policy and target shown. |
| Shapes | Edit the selected vector layer's shape/path geometry, nodes, fills/gradients/stroke/joins/caps/dashes/boolean operations. Creating a new layer routes to the single Layers → Add layer home; no duplicate layer-creation mutation. No new Pro Text authoring. |
| Adjustments | Named adjustment operations and their focused parameters. Show selected image versus adjustment-object scope. Reuse math and control styling, not the whole untargeted Regular development deck or a flat Property dropdown of all controls. |
| Effects | Ordered filter/style instances, their settings, masks, enable state and conditional blending. Layer mode/opacity remain in Layers; effect strength belongs to its named instance. |
| Subject | Guided selection/extraction, background replacement and edge refinement using the same real selection/mask/transform records. It is a task workflow over existing engines, not an incompatible second mask system. |
| Canvas | Document size/background/alpha and canvas boundaries, distinct from resampling source pixels or transforming a selected object. |

Do not expose two independently editable controls for the same property. A task may navigate to another canonical deck without copying its controls. Use ordinary language such as Reveal, Conceal, Background, Add layer and Replace image; preserve precise target descriptions. Help documents the current route and a short task example. A tutorial cannot compensate for confusing primary controls.

### Navigation exits

From an expanded dock: one tap changes to any visible peer tool; one tap selects a visible layer; one deliberate target action selects content or mask. Tool selection and panel expansion create no content history. The first shape still moves immediately. A beginner must be able to find masking, know which image it affects, undo it and save without opening a directory of other directories.

Record before/after rendered screens and actual pointer routes for Regular and Pro at the same window and insets. Check original Regular controls, layer selection during held Save, linked-finish native entry, keyboard and Back precedence, landscape busy states and full large-text decks. Require rendered screens and physical pointer evidence in both modes. Integrated handset usability and accessibility remain open for full panels, portrait and landscape, larger text, reachable targets, keyboard and Back precedence, and TalkBack. [P01 child dispositions](PRE_VIDEO_CHILD_EVIDENCE.md#current-pro-dispositions) · [Release gates](RELEASE_GATE.md).

## 3. Native foundations shared by all completion work

Maintain stable working-session/document/source/revision/layer/tile/mask/effect/selection identities. Array positions and URI/name equality are not durable authority. PR #70's layer IDs and exact legacy handling are the baseline; retain its refusal of missing or ambiguous Replace Image targets.

Every interactive draft captures its target, source geometry and expected revision. Intermediate pointer samples remain draft/preview state. A completed gesture commits once; no-op changes do not inflate history. Cancel discards only that draft. If newer authoritative work invalidates ownership, never restore an old whole document over it.

New tree, coverage, effect, warp, profile and precision records are versioned native data. Decode of a legacy record is not permission to rewrite its identity or canonical bytes. Preserve v5–v7 writer fixtures, v8 IDs, linked-parent digests, render semantics, healthy backups and old projects. Promote legacy data only through an explicit owned edit/migration whose compatibility is tested. Reader/writer limits agree before allocation or publication.

Source pixels remain immutable. Work generations, named saves, linked parents, export retries and custom assets have separate reference ownership. Stale/failed/canceled work releases only acquired resources. Save acknowledges its captured revision; newer edits stay dirty. Export never marks native work saved. Save as creates independent mutable lineage.

Extend acknowledged recovery to all four workspace roots and Collage child state, including entry/clean/reset baselines, selection/tool/viewport/playhead and bounded logical Undo/Redo. Restore only completed acknowledged edits; never auto-Apply a child or confirm an interrupted departure. Media/history do not belong in saved-instance bundles. Qualify actual new processes, distinguishing completed-work cold recovery from interruption during publication.

Retain the four-choice Regular↔Pro transaction, unsaved Bring with no named Save, native layered parents, repeated mixed edits and final Save from either workspace. Carry new alpha/profile/precision semantics truthfully through that bridge; do not flatten the master, reapply an unchanged finish, or silently convert high-bit work to eight-bit.

The original RV5 defect put the old staged GIF at risk after an unchecked rename. Preserve the [qualified transactional retry](PRE_VIDEO_CHILD_EVIDENCE.md#shared-reliability-and-protected-repair-dispositions) and keep the last usable stage through failed rename, missing source grant, low storage, aliases, partial writes and process loss. Wider physical provider and storage checks remain open. A new destination retry must not blindly overwrite an uncertain previous destination. Lance’s earlier GIF observation keeps its original scope.

Portable embedded/link-only native bundles require safe import, checksums, explicit missing-media relink, source/profile/asset custody and same-ID migration tests. Side-by-side phone packages do not prove production upgrades.

## 4. Complete Pro as native workflows

The complete P01–P16 child list in PRO_WORKSPACE_BLUEPRINT and R2–R4 remains normative. The following contracts make the implementation exits concrete.

### Composition and rendering — P01–P04

Implement a stable layer tree with group/ungroup, isolated groups by default, explicitly versioned pass-through contribution, stable clipping base, naming/visibility/locks, multiselect, align/distribute and reorder. Group mask and group opacity apply once to the group's contribution. Lock state must affect both visible controls and callback authority. Legacy flat composition retains its original rendering until deliberately edited.

Support a real zero-layer document with explicit canvas dimensions/background/alpha, history, named save, cold recovery and export. It is distinct from Delete's no-document state. Canvas resize changes the document extent; resampling changes pixel sampling; object transform changes the selected contribution. These must not be aliases.

Introduce the bounded CPU reference/tile compositor with explicit sample/alpha/working-space conventions, effect support radii/halos, cache ownership, proxy/final relationship and stale result rejection. Check seams, group isolation, clipping, transparent edges and overlapping partially transparent content independently. An 8MiB source cache around a full output bitmap is not a tiled compositor.

Keep currently qualified 12-layer/4096-edge limits until resource/reference and physical-tier evidence supports their replacement. The roadmap requires capacity work; retaining current caps is an interim safety boundary, not permission to omit professional capacity. Benchmark declared 12/24MP and larger supported workloads, 20-tile combinations and representative layered documents; record actual heap, native/GPU/temp memory and cancellation behavior.

### Selections and editable masks — P05/P08/P12–P14

The first engine extension follows the qualified stable-layer slice: a versioned editable grayscale coverage record attached to an identified image and verified source geometry. Distinguish content target from mask target. Preserve old analytic masks and exact linked parents until an owned edit explicitly converts them.

Before exposing Reveal/Conceal, prove coverage values zero, intermediate and one on opaque and partially transparent sources, including rotated/cropped/zoomed input. Apply coverage once inside isolated image composition, then the declared layer blend/opacity once. Compare preview, native reopen and independently decoded PNG alpha; do not double-premultiply or bake a temporary low-resolution mask into the master.

Complete rectangle/ellipse/freehand/polygon; contiguous/global color and luminance selection; add/subtract/intersect/invert; grow/shrink/feather; saved selections/channels; editable layer/group/filter masks; linked/unlinked content-mask transforms. Group/filter mask tools require their actual scoped renderer, not only a new label.

Mask painting supports reveal/conceal/intermediate coverage with independent brush flow/opacity/hardness as implemented, edited only through the Mask deck. Paint's deck edits paint-layer content; both may reuse the same underlying brush engine. Overlay, mask-only and normal composite views are deliberate inspection modes. Users can disable/restore a mask and refine it after reopen. Strokes cannot redirect to another layer or mask after reorder, target switch, Undo, delayed decode or source replacement.

Subject selection uses manual trace and conventional keep/remove guidance with editable output. Include holes, soft edges, hair/fur, glass/translucency, similar colors and difficult backgrounds. Provide manual correction and honest limits; no universal one-tap extraction or runtime inference. Replace the background with image/color/gradient without destroying the subject source. Refine edge expansion/contraction, feather and color fringe against light, dark and image backgrounds.

### Precision, paint, vectors, repair and effects — P06–P10/P15–P16

- **Precision:** implement independent axes, skew/perspective, pivots, precise units, guides/rulers/snapping and inverse coordinate mapping through crop/zoom/rotation. Numeric and touch routes modify the same native model. Deformation is separate from an ordinary affine transform.
- **Paint/erase:** deterministic source-space dab scheduling and replay, flow/hardness/spacing/stabilization, supported pressure/tilt with finger fallback, rights-cleared texture brushes, alpha erasure, zoom-independent size semantics and bounded complete strokes. Do not truncate a gesture silently or advertise stylus behavior from a finger-only fixture.
- **Vectors:** editable cubic paths and nodes/handles, boolean operations, solid/gradient fill, stroke width/caps/joins/dashes and independent geometry. Persistence retains paths rather than an exported bitmap. Existing simple shapes stay compatible and immediately manipulable.
- **Retouch:** fixed/aligned clone with current/current-and-below/visible sampling, immutable donor revisions and explicit undoable resampling; true conventional healing, spot repair, patch/inpaint and local dodge/burn/blur/sharpen/grain. The existing translucent copied patch is not complete healing. Keep marks/results editable and pixels outside the declared processing support unchanged.
- **Effects:** stable ordered instances with enable/settings/mask scope, layer/group/filter application, shadows/strokes/bevel/displacement and conditional blending. Demonstrate order-dependent reference results and persist each instance. One enum plus one amount does not satisfy an effect stack.
- **Warp/liquify/retexture:** versioned deformation mesh/source coordinates, push/pull/expand/shrink, freeze/thaw, chosen-region reshaping and material texture/shading with editable masks. Cancel and Undo restore exact prior work; replay/export agree. No reconstruction of unknowable hidden detail is promised.

### Native fidelity, interchange and actions — P11

Finish native fidelity before outward interchange. Define record-level OpenRaster and PSD import/export support, round-trip fixtures and explicit loss reports. Preserve opaque unsupported records when safe; reject incompatible essential content recoverably. Do not quietly flatten a layered file and call layered support complete. A first subset is an implementation step, not closure of every P11 requirement.

Actions operate on declared compatible targets with preflight, visible scope and atomic history. Record unsupported steps, preserve originals, and verify replay on independent documents. Interchange support tiers are prepared from evidence and escalated only for a genuine scope decision; development of unblocked supported records continues.

## 5. Complete Regular's photographic studio

R01–R18 remains required. Preserve the approved inline interface and existing tone/color/crop/creative/privacy behavior. New capabilities fit task decks and source/project/export contexts; they do not add a second global toolbar or a Pro-style layer system. No Regular Masks authoring, Histogram entry or Create collage returns.

### Precision, RAW and managed color — R01–R09/R18

1. Define high-precision sample range, linear/encoded processing, alpha premultiplication, clipping/negative/highlight policy and profile/render version. Use a float reference and a real high-bit path. Legacy 8-bit sRGB documents keep their appearance through an explicit adapter.
2. Develop DNG sensor data, including the declared mosaic/linear/compression/opcode variants, black/white/linearization, CFA phase, demosaic, white balance/calibration and camera profiles. A platform-decoded embedded JPEG is labeled Preview, not RAW development.
3. Broader RAW uses a rights-reviewed per-camera/format/variant support registry, actual negatives and independent expected values. Make unsupported variants precise and recoverable. A named decoder or DNG-only pilot does not close R06. Do not silently choose narrower shipping support just to mark the family complete.
4. Implement ICC assign versus convert, qualified SDR working/output spaces, wide-gamut preview, soft proof and gamut warnings in the photographic color workflow. Distinguish source, working, display and proof values. Separate HDR import, editing, display, tone-mapped SDR and HDR output claims and fixtures.
5. Implement real 16-bit PNG/TIFF output and independently inspect samples and profile tags. Ramps must retain distinctions beyond 256 levels; writing a 16-bit container around quantized 8-bit pixels fails. Preserve the seven existing encoders and their alpha/flattening rules. Do not display a HEIF or other format unless a real supported path and its existing scope/rights requirements are satisfied.
6. Complete tonal/color/HSL/curves/grading/preset numerical and user-workflow behavior, before/after and neutral resets. Camera/source-dependent edits carry compatibility metadata. Keep Auto tone, Auto white balance and Save my look in their single current homes.
7. Implement manual/profile lens distortion, lateral chromatic aberration, vignetting and upright/perspective; conventional luminance/chroma denoise, detail and output sharpening. Verify optical grids, color edges, textures and real rights-cleared photographs, not only sliders changing a value.
8. Finish deterministic exposure-bracket HDR, panorama and focus stacking after geometry/color foundations: alignment, deghost/seam/focus policy, contributing sources/transforms and editable correction. Preserve source lineage and report cases that cannot be merged safely.

Color/RAW choices are engineering decisions constrained by documented variants and rights. Compare primary specifications and reference images; do not integrate LibRaw, OpenCV, a profile pack or another dependency on reputation alone. Kotlin remains primary. A measured native or GPU implementation may be selected for a concrete bottleneck with parity, memory/cancellation, ABI/16KB-page and maintenance evidence; changing language is not a deliverable.

### Organization, presets and durable batch — R10–R12

A twelve-entry named-project menu is not a photographic catalog. Implement transactional local folders/collections, ratings/flags/favorites/labels, tags, EXIF/IPTC/XMP, search/rules/smart collections, stacks and byte-verified duplicate candidates. Source assets, catalog items, virtual copies and revisions have distinct identities.

Virtual copies share immutable sources but own edits. Sidecars/backup/relink preserve source-safe metadata and restore incomplete catalogs. Selective copy/paste/sync explicitly excludes incompatible source-anchored edits; it must not move a privacy region or crop onto an unrelated image without a declared compatible mapping.

Batch jobs freeze each item/revision/output, support naming/profile/metadata/privacy/multiple outputs, show per-item status, and resume idempotently. Completed outputs are not duplicated; uncertain provider writes are not blindly retried. Qualify at least the retained 100-file catalog scenario, interruption and low-storage recovery before closing the family.

Expose photo/project selection and batch actions in their appropriate browser context. This does not duplicate the active editor's Save/Export commands; batch output is a distinctly labeled selection-scoped operation. Catalog/library navigation cannot silently replace a dirty editor.

### Everyday creation and Collage inheritance — R13–R17

Complete Unicode shaping and licensed fonts, editable typography, independent draw/shape/decoration objects, frames/borders, source-anchored privacy and later full transforms. Preserve existing 32-text/160-stroke/64-shape safety limits until evidence supports changes; limits cannot justify silently cutting content.

Deliver at least 500 actual finished distinct original/licensed offline stickers with asset manifests and visual review. The existing 648 concepts/27 categories are not delivered art. Trivial flips/recolors/format copies do not inflate the count. Implement categories/search/favorites/recents, transparent custom PNG/WebP imports, transform/flip/opacity/order/duplicate/delete, persistence and retired/custom asset custody.

Selected Collage tiles inherit compatible Regular development and creative tools through stable tile ownership. Keep parent/child entry versus named-save baselines, Done/Cancel/Back and sibling isolation. Do not add a Pro sticker browser or Pro Text.

## 6. Finish GIF and Collage without restarting their passed workflows

Preserve qualified behavior and complete the remaining requirements identified in the child tables. At the November 28 intake, Lance regarded the current GIF workflow as working. Preserve the earlier v27 GIF observations at their recorded scope. Use the [GIF](PRE_VIDEO_CHILD_EVIDENCE.md#gif-child-dispositions) and [Collage](PRE_VIDEO_CHILD_EVIDENCE.md#collage-child-dispositions) child tables for open implementation, qualification and device evidence.

| Workspace | Enduring contract |
| --- | --- |
| GIF sources | Preserve supported video, existing GIF and photo-sequence routes, accurate rotation, VFR, non-square-pixel and HDR handling, grants, relinking, recoverable drafts and unchanged source bytes. |
| GIF timeline | Preserve stable frame and segment IDs, split, remove, duplicate, reorder, per-frame holds, trim, reverse, speed, single-endpoint ping-pong and cumulative delay rounding. |
| GIF overlays/output | Preserve timed captions and overlays with editable ranges and keyed appearance, palette and dither choices, and preview decoded from actual staged bytes. Keep disposal, transparency, loop and hold checks with independent full-animation validation. GIF remains silent. |
| GIF migration/performance | Preserve reversible adopted-copy upgrades for legacy v4 anamorphic framing and the earlier framing intent. Measure open, edit, still, scrub, first motion, cadence and Save at their applicable boundaries. Preserve requested image quality, dimensions, frame schedule and budgets. |
| Collage | Preserve all seven layouts, 1–20 independently edited tiles including duplicate URIs, gaps, margins, borders, rounding, background, Fit, Fill, aspect and compatible inherited Regular tools. Keep relink and reset-on-Replace distinct, native recovery, alpha and orientation, and interrupted export recovery. |

The qualified **New photo sequence** action takes the empty workspace through the real source picker to a fresh editable sequence. Opening an existing sequence remains a separate action. Preserve qualified per-frame holds through stable frame and segment identity, timeline edits, named reopen and independently decoded timing. Keep global delay and per-frame holds distinct. The earlier PRO-01 restriction on new source routes applied to that historical repair. [G06 evidence](PRE_VIDEO_CHILD_EVIDENCE.md#gif-child-dispositions).

The qualified emulator Save results cover their measured fixture boundaries. Retain those results and the earlier misses. Preserve the 6-second sampled-motion and 15-second Save fixture gates, and independently decode the output to verify dimensions, complete frame schedule, delays and color. Preserve staged and provider byte checks and the existing cancellation and worker-stop checks. Keep the requested image quality, dimensions and frame schedule intact. Reuse the successful prior GIF script as evidence for unchanged behavior, and run the affected checks when the work changes or a required gate calls for them. [G08 emulator evidence](PRE_VIDEO_CHILD_EVIDENCE.md#gif-child-dispositions).

The reported 120–300 seconds before the picker remains open physical B2/F03 evidence. Use an actual or justified equivalent rights-cleared source, device and provider. Record the recipe, output, thermal conditions and workload targets. Measure Save-to-acknowledgement and the app stages to the picker request, observed picker visibility separately, and provider copy from destination acceptance to completion. Time cancellation acknowledgement and actual worker stop separately. Use the measured bottleneck to guide any correction with output fidelity and the existing resource limits intact. [Physical workload contract](WORK_LEDGER.md#b2--measured-gif-correction-independent-work-may-overlap-b1).

## 7. Continuous execution inside the single ledger

The workstreams describe engineering dependencies for the existing required children. Start from verified main or an approved exact dependency under the [operating roles](PARALLEL_HANDOFF.md#operating-roles) and [branch and file rules](PARALLEL_HANDOFF.md#branch-and-file-rules). Use [#463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463) for the live queue and the [work ledger](WORK_LEDGER.md#active-batch) for current evidence.

| Workstream | Result | Dependencies and parallel boundary |
| --- | --- | --- |
| A — familiar Pro presentation | Regular-style inline tool usage with all current Pro functions and guards preserved | Use the qualified inline baseline. Astra 1 coordinates shared dock, header and screen changes. Activated supporting leads take disjoint assignments under the [current staffing rules](PARALLEL_HANDOFF.md#standard-staffing). |
| B — useful image masks | Explicit content/mask target, versioned coverage, correct alpha and usable mask editing | PR #70 records the historical stable-ID and source-geometry provenance. Work from the verified current base or approved dependency. Preserve the qualified image, group and filter mask paths. Verify the corresponding renderer before extending a brush or mask route. Physical capacity remains separate. Catalog and interchange can advance independently. |
| C — full Pro foundation and tools | Tree/compositor/canvas, full P01–P11, then P12–P16 subject/deformation | Share one schema/render contract; parallelize disjoint algorithm/test modules. Complete required capacity/reference work, not just menus. |
| D — photographic studio | R5 high precision/RAW/color/optics/merges and R6 catalog/batch/creativity/stickers | Start shared color/source/geometry contracts alongside Pro where file ownership permits. High-bit bridge/export requires the common precision contract. |
| E — all-workspace reliability and media completion | Remaining R1 and R7 work, including wider RV5 provider evidence | Interleave dependencies with A–D; independent existing gaps can proceed concurrently. Preserve earlier passes and actual owner scope. |
| F — integrated readiness | Full pre-Video engineering inventory, regression/output/device evidence, additions list and one handset package | Every required current-workspace child implemented/qualified or accurately blocked by named essential external evidence. Four explicit locks follow owner testing, then Video. |

Choose bounded internal PRs with functional exits for schema, renderer and UI work. Continue through the authorized workstreams as their dependencies qualify. Routine diagnosis, repair, testing, review, integration and continuation are already authorized.

Raise a concrete conflict with Lance's intent, the code, observed results or remaining child evidence in [#463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463). Astra documents the reason, revised approach, affected checks and confirming evidence. Astra 1 owns shared work and integrates the correction. Authorized contributors return disjoint changes and evidence to Astra 1 under the [current roles](PARALLEL_HANDOFF.md#operating-roles) and [single Standard queue](PARALLEL_HANDOFF.md#single-standard-slot). Main coordinates Pro contributions and verifies research before engineering uses it. Preserve independent review after author end. Preserve original observations, valid passes, agreed outcomes, resource and safety limits, required tests, owner locks and release decisions. Bring changes to those commitments or unresolved product intent to Lance. [Standing blueprint direction](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7663148720) · [Current operating roles](PARALLEL_HANDOFF.md#operating-roles).

When a decision, input or access issue blocks work, record the exact affected exit, evidence, alternatives and recommended decision. Continue independent authorized work and keep the repository checkpoint current so a successor resumes the remaining work.

### File ownership

- UI work covers dock primitives, the Pro presentation adapter, target context and command bindings. Use the ownership rules and claims for `ProWorkspaceScreen`, `EditorDock`, `PhotoEditorScreen` and `MainActivity`.
- Native work covers versioned document, tree, coverage, effect, deformation and color records, codecs, sources, recovery, history and rendering contracts.
- Algorithm work covers disjoint compositor, RAW/color, selection/retouch, media scheduling and batch modules against agreed native interfaces.
- Independent verification covers known-answer fixtures, pointer and task tests, compatibility, output, process and provider evidence, and case inventories.
- Follow the [Standard staffing rules](PARALLEL_HANDOFF.md#standard-staffing) for exact path ownership, interface coordination, qualification review and canonical integration. Preserve independent review of the work and its evidence.

Apply the [branch and file rules](PARALLEL_HANDOFF.md#branch-and-file-rules) to assign one writer per path. The work labels above describe responsibilities. Reconcile active GZ instructions with exact repository references and preserve historical sections. Keep global agent settings, unrelated projects, access controls and higher-priority rules outside these changes. Cite only local instructions that were inspected.

## 8. Extensive verification without repetitive qualification

Systematic test coverage applies to the finite declared states and workloads in either staffing mode. It does not mean retrying failures until green, blindly enumerating an unbounded Cartesian product, adding tests that mirror code, or running the full suite after a Markdown edit.

For every required child, maintain a row in the canonical ledger's linked evidence table: family/child name, real UI entry, target, native representation, expected visible result, failure/cancel behavior, independent oracle, compatibility, resource budget, test/run, phone evidence if needed, and remaining limitation. Derive it from the complete existing children; do not reduce a family to one favorable demo.

### Five engineering checkpoints

1. **Contract and baseline:** define the actual user task, native/pixel/time/resource invariants and exact baseline. For a reported regression, reproduce it; for a genuinely missing feature, record an absent-workflow/source baseline and independent expected result rather than inventing a failure.
2. **Implementation and targeted checks:** verify kernels, ownership, bounds and compatibility while integrating the real UI. Keep ordinary failures and reasoned corrections. No arbitrary one-attempt cap; each experiment must resolve a concrete hypothesis.
3. **Proportionate review:** cover changed interactions and ownership, numerical/native/output behavior, and affected recovery/performance. Use the [staffing rule for the assigned role](PARALLEL_HANDOFF.md#operating-roles) for independent checks. Reuse verified findings.
4. **Integrated qualification:** run complete JVM/build/signing and API29/API35 with applicable recovery on the final signed candidate. Retain inherited identities, assertions and limits. Verify application, test and relevant build inputs at merge and promote the same immutable signed artifact when they match. Rerun the checks justified by material differences.
5. **Delivery and owner acceptance:** one verified exercised APK, coherent additions/limitations report and organized handset tasks; retain actual failed attempts. Owner observations and formal locks are recorded distinctly. No production publication or Video unlock by inference.

Assess exact changes to application code, tests, dependencies, build settings and packaging. Rerun the gates those changes invalidate. Record the actual build source, signed bytes and their evidence. Documentation-only changes require neither a build nor an Android sweep.

### Minimum evidence dimensions

| Risk | Decisive evidence |
| --- | --- |
| UI discovery and targets | Actual pointer routes, screenshots/semantics, fixed common anchors, one active deck, no duplicated properties; portrait/landscape/empty/loaded/busy, 320dp/200%, keyboard/Back and accessible alternatives. |
| Pixel/math correctness | Independent formulas or a separately implemented oracle, transparent/partial/opaque cases, ramps and optical grids, full-resolution decoded outputs, meaningful tolerance specified before comparing. Same production helper is not an independent reference. |
| Native editability | Edit → Undo/Redo → Save/Open → actual new PID → revise the same layer/mask/path/effect; repeated Regular↔Pro and final Save from both modes. |
| Target safety | Held gesture plus reorder/replacement/Undo/selection/source change; no stale publication or rollback over newer work; exact unaffected object/source hashes. |
| Storage/export | Fault injection before/after publication, provider aliases/read-only/partial close, low storage, revoked grants and uncertain writes; retain healthy save/stage/draft and independent retries. |
| Compatibility | Legacy corpus byte/read/render contracts, v5–v7 exact fixtures, v8 IDs, linked-parent digest, malformed/oversized new formats, same-ID install/upgrade and portable import. |
| Performance | Cold/warm input-to-feedback and correct pixels, sustained cadence, median/p95, heap/native/temp bounds and thermal behavior on declared workloads. Retain current R1.1/GIF gates; set new workload budgets prospectively and report actual devices. |
| Assets/dependencies | Shipped dependency/transitive/profile/font/sticker manifests, exact license/notice evidence and offline operation; no restricted research code or unlicensed bundled assets. |
| Scope | All 77 IDs and required children accounted for; no claim of total professional completion from test count, helper presence, screenshots or renaming. |

Preserve the observed recovery boundary: completed acknowledged work is not proof of an interrupted unacknowledged gesture or every external-provider lifecycle. Extend evidence where the new feature needs it. Do not re-audit settled historic GIF seek/parser/shape defects without a new concrete risk.

## 9. One coherent owner handoff after implementation

The final report must say what was added, what remains genuinely unverified, and whether the delivered source includes every listed change. Use a unique test build identity; never reuse v28 to imply later code was the same previously tested APK. Deliver the exact emulator-exercised APK with manifest, package, size, SHA-256 and signature checked from bytes. One download link; no stale sandbox path or competing candidate list.

Prepare a small set of rights-cleared fixtures and task cards, not a long list of individual sliders:
- Pro composition: add/reorder/group/clip layers, make and revise a mask, transform and apply an effect; save/reopen/export.
- Pro production: paint/erase, retouch a blemish, edit a vector path, refine a subject/background and revise a warp; demonstrate original preservation.
- Regular studio: develop a supported RAW, adjust color/optics, compare a high-bit export, then create a virtual copy and process a small batch.
- Regular creativity/Collage: use a finished sticker/font/privacy edit on distinct tiles, including repeated source, and save/export independently.
- GIF additions: create a photo sequence, edit a hold/segment/timed overlay and compare encoded output; only changed/risk-bearing playback tests.
- Shared usability and durability: move between Regular and Pro, save at the end, dismiss/reopen, use landscape/large text and check tool discovery. Engineers automate machine-checkable data/failure cases.

The owner need not know technical terminology. Provide expected visible outcomes and ask for the task number, action, expected/actual result and screenshot or short recording when useful. Offer brief optional device/build/export-setting capture within existing Help/diagnostics, offline and without telemetry, rather than making him reconstruct internals.

Credit each observation to its actual scope and avoid demanding repetition of the now-passed v28 script. Present four separate acceptance dossiers when all their required work is ready. Only explicit locks authorize Video. No unilateral completion percentages, AAA certification or universal Photoshop/Lightroom superiority claims.

## 10. Continuous boundaries

All original media and named work remain protected. No runtime AI/ML, ads, subscription, IAP, watermark, cloud/account requirement or unrelated website/repository work. No Pro Text or Regular Masks/Histogram/Create collage authoring. Maintain authentic Pro paint/vectors/adjustments and all prior functional credits.

The [research register](coordination/PROFESSIONAL_REFERENCE_RESEARCH_2026-11-28.md) is evidence for behavior and candidate engineering methods, not authority to copy software, assets, presets or trade dress. Codex may investigate, implement, measure and declare supported camera/interchange/device tiers within the required scope without a routine approval relay. Reducing an already-required capability, weakening an established gate, or making a genuine unresolved product/distribution choice requires an explicit owner disposition with evidence. Formal workspace locks remain later owner decisions; routine algorithm and defined-layout choices proceed autonomously.

The December 4 resume is historical. Follow Lance’s latest direction through [Astra’s operating role](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/main/docs/PARALLEL_HANDOFF.md#operating-roles) for authorization. See [issue #463](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/463) for the live queue and [main](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/main) for current repository source. The [work ledger](WORK_LEDGER.md#active-batch) retains integration and qualification evidence, and the [December 3 checkpoint](coordination/SAFE_HALT_2026-12-03.md) preserves its exact prior source and evidence.
