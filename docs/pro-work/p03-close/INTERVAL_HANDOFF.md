# GPT-6 PRO stopped interval handoff — 2026-12-13

## Controlling state: SAFE HALT

**Do not resume from this file alone.** Lance's owner safe halt, conveyed by Astra in [#251/7666908871](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666908871) at05:43:46UTC and clarified in [7666916388](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666916388), supersedes the planned06:45UTC intake cutoff and the proposed B retry in7666912729. Explicit Lance resume through Astra is required. No new assignment, repair, retry, check, PR or automatic restart.

Root observed the halt in its full-board read completed about05:49UTC and [acknowledged it](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666976981). That read found no open PR. All three helpers (p11_model, p11_mounted, p11_ui) had completed and received explicit stop/no-restart messages. A watch closed05:23:39UTC; B original watch closed05:43:20UTC. No Pro check or monitoring remains active. No B reservation, new PR, corrected check or corrected combined app exists. Handset APK remains HELD.

The bounded import-correction helper was already in progress when the owner post crossed the failure report. It saved its one-line commit at05:44:56UTC. Root subsequently verified it read-only and parked it; no assembly or dispatch followed. This timing is retained rather than implying the helper commit preceded the halt post.

## Outcome and exact current main

A/P03 is complete and integrated. B/P04 source and fixtures are preserved, but B is **NOT READY**: the only check failed while compiling the instrumentation APK, before any Android test began.

Current main, independently read through the GitHub connector:
- Actual PR404: `3c77e4c62f037dbe9f2cee6f8f88716407722b77`.
- Tree: `c092967e730ef0ec4dd99840eed7530a770c8c8b`.
- Ordered parents: `9a1763e4433919685ac03e54dd9e29e3c9503c0a` / `d5fd976cfa24a02a911246bd375c0c06cc713476`.
- Six incoming leaves match the reviewed prepared404 tree; the two production changes are Collage child reorder recovery and Resume control flow.
- AGENTS blob remains `6ff0427fca205498a872db9ab3f9ab2958d95cc6`; PARALLEL_HANDOFF `9b0f065c609e6f1180acb8b183ce434b91c56bdf`.
- [Sol's stopped handoff7666970996](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666970996) owns all Standard/merge and Regular/Collage evidence. Root did not read Sol CI.

Actual404 records P03's **Cache and proxy/final parity across active production stacks** engineering row as **Qualified**, preserving its distinct physical-capacity row as **External/device evidence remaining**. The canonical change is verified in PRE_VIDEO_CHILD_EVIDENCE blob`93bead38013e4b2bdc9eeb2c82c6c6e5dce1ca6d`; no Pro canonical writes occurred.

## Authority and source custody

Assignment [7666255460](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666255460), acknowledged7666283637. This fresh prompt arrived04:54:08.735UTC, Astra confirmation7666299435. Previous stopped handoff7666217046 and prior private notes`c8940af52898e8ee91b856f0b323eeb479e0640c` remain valid within their exact limits.

Application source was read and written only through the GitHub connector, never cloned or mirrored locally. Private source, private check and private notes refs are separate. Local verification artifacts contain only evidence and reusable inspectors. Sol owns shared/canonical files, Standard and merges; Lance acceptance; Astra coordination. Pro opens its own PR only after slot acknowledgment and final full-board/open-PR/main/head checks. No rejected/interrupted work was restarted.

## A — P03 production preview, cache and late-result disposition

The review compared current production and receipts for #257/#270, active Defringe and ordered shadow. It found one concrete evidence gap: #257's retained MaskStrokePreview uses PreparedImages(boundDecode=false), while the budgeted BrushPreview production path uses boundDecode=true. Existing proof was reused. A added one targeted instrumentation test, no production changes.

Exact A application:
- Branch `gpt/pro-brush-cache`, head`9d1da41b7a8dc32cee79dcfdfe4fdac8e4d9048d`, tree`e5cbfdda618dd706d140c811f537a4f1e0fdd2d9`.
- Sole parent actual400`f417416b48c0afd15815a611662f4deb048642d4`.
- Only `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProGroupCacheParityTest.kt`; blob`929ae0b335873090530d67b3bdb65673284e4bfe`, +214/−4.
- Old #257 method body and existing64² fixture default preserved exactly.
- Selector `com.greenezone.gzphotoeditor.ProGroupCacheParityTest#brushCacheBoundsDecodesAndRetainsIndependentPreviewFinalPixels`.

Exact A check:
- Branch`gpt/check-brush-cache`, head`b71dd98be9ddf4aa1b324fb274586849c9bef90b`, tree`2f9dcd0fb6dfb866e2f4ac599af6fc9eb39bef12`.
- Run[49070476841](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49070476841), attempt1, successful.
- Required JVM unit task, app and instrumentation assemblies, signing and published input all succeeded in input job150942631830.
- API29:1 raw start,1 success completion, JUnit1 test,0 errors/failures/skips; host/capture/guest exits0.
- API35:same1/1 and exits0, with durable guest terminal0.
- **No new A failure or retry.** Older failures remain separate.
- Root sole reader, last status request05:23:03UTC, watch closed05:23:39UTC.

### A signed input and receipt identities

| Artifact | ID | SHA256 |
| --- | --- | --- |
| Exact signed input |16657498151|`ea33b1801e0593408bb99c6c3c3ef52da5dd3d7f62cad79fdc4d85f49de91c0d`|
| API29 |16657617873|`fdb4c56ecc6cb9ac4f83014a064478f619cc2ac99c0254e3a6121da4df085d00`|
| API35 |16657289754|`8f3cb788057752c599953eaf552bf8014157464cb46164fc234bcde43daadabd`|

Input size212030148bytes; API29 size410317; API35 size987228. App SHA`b6132e0818a53419ef2af4c11e0801c7cdd04208d23550e856158c33b1dfa716`; test SHA`7131a12f1c64ab78518cb6b61c47e9d46315323c76f3ff1ce8622fee74042404`. Own-archive signer certificate`753abd44bfea2ad4ead9303e7f8bb223bbc19dcf70c4960ada08b3845ac561eb`; matching app/test public key`ceab5bc25cd6bf70b8ca0c8f4a04d083b9cf032cb4a5b747913bc48bf1270590`.

Root independently checked archive SHA/size/CRC/unique entries; exact checkout, application tree and selector CSV; binary package identities; APK v2 cryptographic signatures and full content digests; each certificate/public key against **its own** archived signature receipt; current app/test signer match. A prior run's signer was never used as a constant. INPUTS.json, API29.json, API35.json and BUILD.json retain exact records/raw critical witnesses and file hashes.

### A behavior actually proved

Eight visible opaque1024² PNGs plus one drawing (nine leaves) in an isolated Group:
- At output640, actual ordinary decode832² versus retained BrushPreview512² per source; retained total8,388,608bytes.
- At output320, actual decode416² and retained total5,537,792bytes.
- Warm retained bitmap identity and bytes, A/B/A renderer replay, cancellation on the eighth callback and reuse, explicit close/recycling, a new reordered owner.
- Independent literal red/yellow live stroke, magenta occlusion, blue background and changed cyan ordering.
- Production preview/proxy/native and independently decoded PNG pixel arrays; original URI bytes exact.

These measured retained allocations are not a physical peak-memory or cadence benchmark. No general textured resampling fidelity, every graph, every error class or forced fully completed stale decoded bitmap claim follows.

### A current-base integration

First preparation on401 preserved as `gpt/pro-cache-ready` head`f632101244cdafbd71fc76258154e32ad0287ec0`, tree`7e2d13748c4276c57788fe699eaae57db0df5b30`. Sol slot ACK7666721925 authorized the post402 slot. Final preparation `gpt/pro-cache-main` head`0a4dce34e551ea8c75020584b1d46cbcf7243fd0`, tree`f838f75b34384576e20022469914d751c33108fd`, parent actual402`29573d9305c9ea39fbda57ee991e5d0b5da66228`. Same single qualified blob.

Root checked the full board, open PRs, current main, exact head and tree before opening[PR403](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/403); opening receipt7666748747. Sol integrated actual`9a1763e4433919685ac03e54dd9e29e3c9503c0a`, tree`f838f75b34384576e20022469914d751c33108fd`, ordered parents`29573d9305c9ea39fbda57ee991e5d0b5da66228`/`0a4dce34e551ea8c75020584b1d46cbcf7243fd0`. Root independently verified actual parents, sole test blob and equality to the already verified1119-entry prepared tree.

Sol's receipt7666859011 reports Standard49071955776/job150947350726, synthetic`6eb1067c835132b1e96676671525c12f1ef71b52`, artifact16658835221 SHA`a2712661a779fd9ed3091ad178030ce876d2180590466e40d909128ed6be77c6`. This is attributed to Sol; Pro did not read that gate. Astra engineering disposition7666690316 was carried canonically by actual404. A is complete; do not reopen its gate.

## Reused P03 proof and boundaries

Full source reconciliation is in REVIEW.md.
- #257 / run48004887817: app`5767bf0cae018632a1145bb4c255fddcea4ce7ab`; one owned-mask cache method/API. Three separate mask owners, ordered expanding shadow, clipping, Group opacity, native128/proxy64, A/B/A, cancellation/reuse/close/newowner, literal pixels/PNG/originals. A/B/A here is renderer replay, **not mounted Undo**.
- #270 /48026451333: app`d7661dc4942865a68e798f5554dbae78bc78a870`; three methods/API. Real held prior-owner provider read, replacement by a distinct named owner, late bytes and late failure, exact current native/history/notices/pixels and descriptor/staging cleanup; current changed-source/Relink controls. The late-byte case reads once after cancellation then stops before EOF/decode; it does **not** force a fully decoded stale bitmap to complete. Original48016657597 fixture failure and48023127397 stale-notice failure remain.
- Defringe47732922114/app`6a7e6cbc97a7654780d472a5955890089f5887f2`: refreshed selected RGB during moving painted coverage in Group+clip with independent edge/transparent-neighbor pixels.
- Ordered-shadow47838768518/app`6c05595437e5843a0b982e25fc3e0749463aafc5`: saved range, Invert→shadow, mask+clip, preview128/PNG64, literal halo, mounted Undo/Redo/named custody.
- Current cache blocks and relevant preview/reportMissingSource/lifetime blocks were compared exactly. Later native changes for Group analytic Feather scratch are inactive for the retained painted fixtures. Later effectId/opacity defaults preserve old fixtures. Live opacity/Flow #381 proof remains separate: nine passes on49041086525 plus one failure, corrected affected pass49042515729.

Physical capacity, sustained use, true heap/native/GPU/temp peaks, thermal/cadence and cap admission remain separate. Retain12-layer/4096-edge limits, precise native rendering, originals and ownership.

## B — hard inverted zero-Feather Image size: parked source

Exact claim[7666684145](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666684145), after A disposition. Frozen component base actual401`7381248c882f029bcf3285661124586c8a1ce610`, tree`4039fb6c13ae197b089dedd0428226bcd8bf6296`.

Only claimed Pro paths:
| Path | Main preimage | Original B replacement |
| --- | --- | --- |
|app/src/main/java/com/greenezone/gzphotoeditor/editor/ProImageSize.kt|`3fdfcdf111a1f0b31573ef03ef2c086ee75d6f08`|`7ca217fd2ab33fd227758ef4822eb8b52b048005`|
|app/src/androidTest/java/com/greenezone/gzphotoeditor/editor/ProCanvasExtentTest.kt|`9e5fac1f66f2fe46d2e39f3b9f84d8b0bbe63f70`|`2b4446d416ccf70e55a76c184aaaad180b498855`|
|app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProAdvancedTransformTest.kt|`d07a7d990976408f0d2ba98712fb0825366c3d80`|`8108a0723e682396b6e7b85647fd35ab82e1f03f`|

No shared renderer, canonical document or shared UI write.

Combined original app on actual402:
- `gpt/pro-hard-size`, head`c2ecb02fdc2df565e089ecf84db0d28241806dee`, tree`3f3b76a607b9506f283a8e59fdb09dcfdb55bac3`.
- Sole parent`29573d9305c9ea39fbda57ee991e5d0b5da66228`.
- `gpt/check-hard-size`, head`c4d8fdfb73f8f693f878a92c2835067a7534e664`, tree`7284805d48bac465833c23bf6709e589017da17b`.
- Workflow blob`13e7344c7722c10a8f4f1f9aedcc54309325c8fc`; six runner scripts unchanged from A. App/check complete trees and pins reviewed before dispatch.
- Predispatch7666823398; one publication05:36:44UTC; initial unindexed discovery05:36:45UTC recorded7666826260; exact binding05:40:01UTC to49072482184 attempt1. No duplicate dispatch.

### B source behavior and intentional limits

The model stages hard-inverted zero-Feather Rectangle/Ellipse support only for one eligible ordinary root photo with the existing supported anchor, axis alignment, Normal blend, graph, source, ownership, precision and budget conditions. It first requires a strict actual metadata source-sample decrease.

A bounded native witness uses full-output path geometry and full-photo-cell bounds, at most four distinct corner cells per grid. A transparent1×1 destination and opaque1×1 source, integer Canvas translation, native clipOutPath, direct drawBitmap with actual rounded layer opacity and SRC_OVER measure visible alpha. Both old effective and requested grids must have a witness. Two ARGB pixel allocations total8explicitbytes; all recycled in finally. No source IO, whole-image raster or rowband. Existing positive-hard and Feather helpers stay byte-exact. Existing capped-menu bounded ceiling-halving fallback extends to this hard-inverse case; at most one additional full admission.

This metadata witness assumes opaque source support and does not inspect arbitrary encoded source alpha. Whole-cell and corner selection are conservative: an unproved case refuses, even if some fractional native coverage exists. Refusal is not successful resize. Resource and supported-composition exclusions remain.

Model component `gpt/pro-hard-model` head`e79c4d9e3ff76bd5811e6431265d416430434e48`, tree`30d0e2f3edc5277e4c08d402eab439d02f49fecf`; source preflight CLEAR, runtime unqualified.

### B prepared tests, all runtime-unreached

The new guard stages actual opaque256² PNG decoding, independent literal native Rect/Oval clipping and opacity, full target arrays,250²→125²decode, flat/rooted support,65536capped menu, byte1native-alpha agreement and rounded-zero refusal. It preserves negative cases for enclosed invisible masks, decode floor, precision/graph/geometry/source ownership and unsupported effects. A fractional-photo-cell case has actual native contribution but lacks a full-cell witness and must refuse.

Three inherited methods replace obsolete blanket hard-inverse refusals with scoped positive controls and independent native-empty refusals. Their prior signed receipts remain, but changed assertions require their own five-selector input. Positive Feather math is not weakened.

Guard component original`05a99a325ac270185731a9eaa2fb7f248399fbe9`, corrected pre-dispatch`9db9ef55cdc87ba87d77d426abbfdafa32f7ed6d`, tree`7fe44a87d7cdae36fb1e2fed5ea983e7b0d3b7a2`, branch`gpt/pro-hard-guards`. Preflight caught an IMAGE+legacy-effect fixture wrongly classified as valid. The correction explicitly asserts its invalidity and preserved refusal/state. This was **source preflight**, not a runtime failure; preserve PREFLIGHT_FINDINGS.json separately from the actual missing-import failure.

Mounted component original`2b996c5ee2d8603aeafb3e036fd1604410cdefd5`, tree`117c33f8fb05590c8f36ff7df800fc6cba6fe376`, branch`gpt/pro-hard-mounted`. It stages both shapes in one bounded fixture, ordinary256² red/blue PNG, authored4096², actual runtime-budget effective grid, ineffective midpoint decode and target128 actual125²decode. It uses literal native clipOutPath with opacity128, shape-distinguishing independent pixels, a recycled large baseline followed by sparse global-coordinate tiles, full128²alpha, native/picker PNG comparison and byte-exact originals.

Lifecycle stages actual enabled menu, Cancel, held stale Apply, one live history edit, unchanged source/layers/tree/anchor, Undo/Redo, two distinct named records per shape, blank remount/public Open, editable mask Invert then Undo, and unchanged siblings/records/originals. Names are25characters within current28limit. Sole cleanup owner and all bitmap finally blocks retained. **None of these staged B checks has executed on either API.**

### Actual B failure before any retry

Run[49072482184](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49072482184), attempt1. Input job150949009283. First failed boundary:
`:app:compileDebugAndroidTestKotlin`
at05:40:52UTC:
`AndroidProAdvancedTransformTest.kt:6731:29 Unresolved reference 'getOrNull'.`

The new SemanticsConfiguration assertion omitted `import androidx.compose.ui.semantics.getOrNull`. Root and the independent source preflight missed it. :app:assembleDebug and :app:testDebugUnitTest completed first; combined build exited1, BUILD FAILED in3m18s. No signed input artifact. Both dependent API jobs skipped, **zero method starts on API29 and API35**. Runner Reason and match count never emitted because instrumentation never began. Native rendering, decoding, history/reopen/output and adverse-control behavior are all unreached. Do not call this a native-mask failure or a five-method pass.

Original terminal status requested05:43:11UTC; watch closed05:43:20UTC. Failure receipt[7666912729](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666912729) retains the original inputs. Its proposed retry is explicitly superseded by the owner hold. Full original input-job log is `../p04-hard/FIRST_BUILD.log`; structured failure `../p04-hard/FAILURE.json`. No further CI read is needed to establish this outcome.

### Saved import correction — do not dispatch while held

`gpt/pro-hard-mounted` now points to `1a4f598380ee608612519e7b25740753224be7c5`, tree`0959f334ba58ced8b4c65e6f9f7ea1691f20ae8c`, sole parent`2b996c5ee2d8603aeafb3e036fd1604410cdefd5`. Mounted blob`ed7aea77b922c52cbc0a98050f68a1cfbd103582`. Exactly+1/−0: the missing semantics import. Root readback confirms removing it recreates the original component exactly.

This is a **component only**, unassembled, unbuilt, unsigned and unrun. It does not change the existing combined app/check refs. The saved source correction is not READY evidence. No corrected check branch exists. Existing current Catalog fixture imports this API too, but that source observation is not B runtime proof.

### Five exact B selectors, all pending

- `com.greenezone.gzphotoeditor.AndroidProAdvancedTransformTest#imageSizeMenuDownsamplesHardInvertedMasksFromA4096Canvas`
- `com.greenezone.gzphotoeditor.editor.ProCanvasExtentTest#hardInvertedRootReductionRequiresNativeExteriorAndARealDecodeReduction`
- `com.greenezone.gzphotoeditor.editor.ProCanvasExtentTest#featheredRootReductionRequiresNativeCoverageAndARealDecodeReduction`
- `com.greenezone.gzphotoeditor.editor.ProCanvasExtentTest#invertedFeatheredRootReductionRequiresNativeExteriorAndARealDecodeReduction`
- `com.greenezone.gzphotoeditor.editor.ProCanvasExtentTest#imageSizeAvailabilityFindsSourceAwareInverseReductionAtTheCap`

The last three are materially edited inherited methods, so their changed assertions remain within the pending scope. Unchanged earlier mounted methods are excluded. If explicitly resumed, all five are still unreached; no broader replay is justified solely by this compile error.

## P04 coverage map and remaining scope

See `../p04-hard/COVERAGE.md`. Its initial inference that every source exclusion creates a mandatory new resize workflow was corrected in7666875461; Astra confirmed original-outcome scope in7666890618. The original P04 contract requires source/layer/canvas/viewport geometry, distinct Canvas size and Image size behavior, deliberate zero-layer lifecycle and disclosed limits. Existing Move, handles/values, empty artboard/process recovery, sampling-preserving extent, enlargement, real decode decrease and capped-menu evidence remains credited.

Effects/paint/precision/graph exclusions are current protected boundaries, not automatic Cartesian-product assignments and not permission to shrink professional requirements. B is the concrete new required route in this assignment. After its eventual qualification and integration, Sol/Astra should reconcile the existing wider-sizing engineering row against original outcomes, retaining any named real gap. **This review established no additional mandatory implementation variant.** The wider row has not been silently closed. Physical resource tiers, other families and owner acceptance remain separate.

## Prior receipts and corrections to carry

Previous stopped notes`c8940af52898e8ee91b856f0b323eeb479e0640c` at docs/pro-work/menu-size/INTERVAL_HANDOFF.md remain the detailed prior authority.
- #397 inverse positive-Feather: original49061567148 retains three passes plus one fringe-fixture failure/API;49063323763 corrects only the affected guard/API.
- #399 source-aware capped menu:49065880021, two methods/API; authored4096/source256; effective3172/API29 and2590/API35; midpoints1586/1295; old/mid actual decoded256; requested128 decoded125. Old watch closed04:27:26UTC.
- Those prior six distinct methods/API are spread across three signed inputs, not one six-test run.
- **Correct #392 receipt pointer:7664786490.**7664701170 is historical opening. Preserve this correction in every next notes handoff.
- Original wrong-prior-signer local verification failure7664457886 remains; it was corrected against each archive's own certificate, without a CI retry.
- #389 P11, #377/#383/#385/#317 and G01#372/P09#368 retain only their actual scope. Interrupted7661842208 and rejected steps stay stopped.
- Preserve earlier #270 and #381 failures, original B compile failure and preflight predecessor separately.

## Parked Sol work and boundaries

[Sol's safe-halt handoff7666970996](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7666970996) is authoritative for its parked R12 Verify/CQ37 signed candidate, unbuilt C03 target-conflict witness and both compact-Back failures. Pro did not inspect those runs and must not take their queue, Standard or shared paths. Sol reports no further open PR. Its independently occupied404 was the allowed finish action. No new Pro reservation exists.

## First action only after explicit authorized resume

1. Read this stopped handoff, both owner-halt comments and any explicit Lance-through-Astra resume; reconcile the complete live #251 discussion including edits/overlap, current main, open PRs, role instructions, surviving branches and existing accepted checks. Do not dispatch from an old plan.
2. Read-only verify original B app/check/failure and the parked one-import component. Current404 source applicability was reviewed: the three preimages and relevant Pro/shared dependencies are unchanged, while A's extra test and404's six leaves alter the complete application identity. No current-base B carry has been created or qualified.
3. If B is explicitly reauthorized and no conflicting claim appears, preserve original failure and apply only the saved import to an exact combined input, with current-base provenance and normal exact claim/preflight. The five selectors above all remain pending on each API. Root alone owns any accepted run, with request timestamps, exact pins and each archive's own signing receipts.
4. Preserve every original failure before any retry. READY requires actual signed API29/35 evidence, current-base applicability and exact refs. No PR until Sol acknowledges a slot and final live board/open-PR/head/main checks clear it. Sol alone Standard/integrates.
5. After B's supported disposition, reconcile the original wider P04 row; do not invent extra variants or restart A. Continue only under the live assignment. Handset and acceptance remain held.

## Durable evidence layout

A: REVIEW.md, STATE.json, PREFLIGHT.json, INPUT_PREFLIGHT.json, INPUTS.json, API29.json, API35.json, BUILD.json, ACTUAL_MERGE.json, SAFE_HALT.json and this INTERVAL_HANDOFF.md.

B: COVERAGE.md, PREFLIGHT.md, PREFLIGHT.json, INPUT_PREFLIGHT.json, PREFLIGHT_FINDINGS.json, STATE.json, MODEL_REVIEW.json, FIRST_BUILD.log, FAILURE.json, PARKED_CORRECTION.json and CURRENT_BASE_REVIEW.json.

Private source branches and original check remain unchanged as listed. Notes-only branch`gpt/pro-p03-notes` contains no application feature assembly or CI trigger change. No source or check work should resume automatically after reading this handoff.
