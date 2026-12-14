# Pro interchange support and loss contract

## Basis and status

This table describes the bounded implementation at [actual #439][actual439], commit `6f8ac3597230901ceead4cf4c16532de85a897cf`, tree `08fb9fd9399b3d5383b3c369d9d6d00c15c37dd1`.
It reconciles the original [P11 interchange requirement][p11-contract] and [remaining interchange row][p11-row].
The row remains **Implementation remaining**. Publishing this table adds no format admission, runtime qualification or row closure.
Later components must pass applicability review against their actual integration base; earlier runtime evidence remains attached to its original signed input.

**Native retained** means a declared editable Pro record is serialized and validated.
**Rasterized** means the layer remains a separate raster, but its original editing recipe is absent from the exported layered file.
**Source-only** means bytes remain in the original external file, not in the adopted native document or a new export.
**Refused** means the unsupported record prevents adoption/export; the existing work must remain recoverable.
These outcomes are deliberately distinguished from a low-level codec read/write that retains a record before native adoption. [Native store][store] · [ORA adapter][ora] · [PSD bridge][psd-bridge]

## What each format carries

| Route | Carried state | Boundary |
| --- | --- | --- |
| Named native Pro project | Versioned editable document and its distinct Reset document; photo source references and identities; declared native layer/tree, masks, effects and saved-selection records. | The recipe file does not embed original image bytes. Source availability and matching identity remain required. A named record is not a portable copy of every session snapshot. [Store][store] |
| Embedded Pro package, `.gzpropack` | Standalone native Current/Reset, selected layer ID, exact verified originals and eligible custom sticker artwork. | Rejects linked native-work lineage and Regular finishes, separate managed HDR/Focus/Panorama or native derivative sources. It preserves the supported native recipe rather than converting it to ORA/PSD. [Package][embedded] |
| Linked Pro project, `.gzprolink` | Standalone native Current/Reset, selected layer ID and verified source references. | No original-media payload; matching originals must be chosen and persistently accessible. Custom artwork needing embedding is refused. [Package][embedded] · [Relinking][linked] |
| OpenRaster, `.ora` | Independent PNG leaves, stack structure, placements, supported compositing, merged image/thumbnail and explicit review notes. | Native geometry/recipes usually become leaf pixels. Only the fixed opaque member described below survives native adoption. [Adapter][ora] · [Archive][ora-archive] |
| PSD, `.psd` | PSD v1 independent 8-bit RGB/RGBA leaves, declared folders, supported clipping/user masks, selection and generated sRGB profile. | This is a record-level raster subset. It does not imply arbitrary Photoshop document compatibility or native retention of every image resource. [Codec][psd-codec] · [Bridge][psd-bridge] |

The native session model separately contains entry/reset baselines, save target and Undo/Redo history.
That model is not the payload contract of the portable Current/Reset formats.
S07 portable linked lineage and broader session-history work keep their own ownership and acceptance conditions; this P11 table does not create a universal Undo-history interchange requirement. [Session model][native-session] · [Portable dispatcher][format]

## Support and loss matrix

| Feature | Native Pro | OpenRaster import/export | PSD import/export |
| --- | --- | --- | --- |
| Layer order and hierarchy | Stable layer/tree records within native bounds. | Nested raster stacks retain paint order and admitted group behavior. | Separate raster leaves and section-divider folders retain paint order. Structural limits apply before adoption. [Tree][tree] · [ORA XML][ora-xml] · [PSD model][psd-model] |
| IDs and source custody | Retains recorded layer IDs (UUID when present), source-placement IDs and authenticated original references where carried by the admitted record; legacy ordinary URI records need not carry originalIdentity. [Model][model] | GZ namespace IDs are retained; absent IDs receive deterministic local IDs. Imported PNGs are independently staged and hashed. | Positive numeric IDs plus optional valid `GZid`; absent IDs receive deterministic local identities. Ambiguous IDs refuse. Source color planes become independently staged PNGs. [ORA adapter][ora] · [PSD codec][psd-codec] · [PSD bridge][psd-bridge] |
| Names | Nonblank layer/group names, at most 42 characters. | Archive names allow up to 512 characters; native adoption trims, truncates or supplies a default and reports the change. | PSD layer names allow 1–255 UTF-16 characters with validation; native adoption applies the same 42-character rule and review. Raw resource-name bytes are a different field. [Model][model] · [ORA adapter][ora] · [PSD limits][psd-model] |
| Selected layer | Portable formats carry an explicit selected layer ID; named document recipes and session selection are distinct. | Selected flags are read; multiple selections open the uppermost selected leaf with a notice. | Resource 1069 is parsed separately; IDs must name existing leaves. Native adoption keeps one selected leaf; new export regenerates the selection record. [Format][format] · [ORA adapter][ora] · [PSD codec][psd-codec] |
| Visibility, opacity and locks | Native controls remain editable. | Leaf/group visibility and opacity retained; supported leaf/group lock fields retained. | Leaf/group opacity uses one 8-bit value, with export rounding notices where needed. Leaf protection 0 or 7 maps to unlocked/locked; partial protection refuses. Group locks/protection refuse. [ORA adapter][ora] · [PSD bridge][psd-bridge] |
| Canvas background | Native background setting. | A verified marked bottom raster can be restored as the native background instead of a leaf. | Exported solid background is a separate raster leaf; PSD import does not use the ORA background marker. The native 12-leaf cap still applies. [ORA adapter][ora] · [PSD bridge][psd-bridge] |
| Ordinary photo pose | Source and editable native pose retained. | Rendered/cropped artboard pixels replace the source/pose in each exported leaf, with review. Imported whole-pixel offsets must map exactly into native geometry. | Same ordinary snapshot behavior except the separately verified mask/clipping source paths below. This does not promise reconstruction of the original native transform recipe. [ORA adapter][ora] · [PSD bridge][psd-bridge] |
| Shape, vector, text and drawing geometry | Declared native objects/recipes retained. | Exported as separate raster leaves with a geometry-loss notice. Unsupported essential XML nodes refuse. | Native objects export as raster leaves; foreign vector/text/smart-object layer records outside the allowlist refuse. [ORA adapter][ora] · [ORA XML][ora-xml] · [PSD codec][psd-codec] |
| Photo perspective | Native supported records retain their own geometry/precision limits. | Export refuses. | Export also refuses through the shared raster planner; it is not silently baked by this route. [ORA adapter][ora] |
| Photo edits/effects and ordinary masks | Declared recipes remain editable. | Eligible edits, retouching, effects and masks are rendered into the leaf pixels with a notice. | Same ordinary loss, except the compatible independent pixel-mask path below. Unsupported imported layer settings/effects refuse. [ORA adapter][ora] · [PSD codec][psd-codec] |
| Backdrop adjustment layers | Native adjustment layer. | Independent-layer export refuses because its pixels depend on the backdrop. | Shared planner also refuses. [ORA adapter][ora] |
| Group effects and linked Regular finishes | Existing native records/lineage retain their separate contracts. | Export refuses. | Export refuses. Rasterized leaf effects do not imply Group-effect or linked-finish support. [ORA adapter][ora] · [PSD bridge][psd-bridge] |
| Layer blend modes | Native `ProBlend` record. | Uses the ORA blend table below. Unsupported operators refuse. | Uses the PSD blend table below, including editable Exclusion `smud`. [ORA limits][ora-model] · [PSD limits][psd-model] |
| Groups | Native isolated or Pass Through, subject to native restrictions. | Normal isolated groups supported; Auto behavior depends on version/opacity as detailed below. | Normal isolated and Pass Through folders supported; Pass Through cannot carry a folder mask. Group effect/lock and unsupported section metadata refuse. [ORA adapter][ora] · [PSD codec][psd-codec] |
| Clipping | Declared adjacent native clipping relationships. | Export refuses; no inferred clipping from flattened pixels. | Visible Normal raster members and full-opacity base in the same folder, inside the canvas; partial base alpha and compatible separate base/member masks supported. Exact placement, source and scratch gates apply. [PSD model][psd-model] · [PSD bridge][psd-bridge] |
| Photo pixel masks | Native separate imported grayscale base, enabled state, density and eligible authored paint. | Ordinary export bakes masks into leaf pixels. | Compatible imported user mask remains separate/editable. Export preserves verified original color pixels and mask density; authored paint is baked into mask samples, with review. Transformed/edited incompatible sources refuse this path. [Mask export][mask-export] |
| Group masks | Native composition mask independent of Group effect masks. | Positioned/linked masks refuse. Active masks affecting pixels refuse; inactive masks remain native with a notice. | Supported absolute bitmap or pixel-aligned rectangle folder mask remains separate. Native paint/inversion/density may be baked into exported samples with a notice; placement, size and Pass Through restrictions remain. [ORA adapter][ora] · [PSD bridge][psd-bridge] |
| Saved selections and Color ranges | Declared native recipes retained. | Export reports that the recipes remain native. | Same omission; current selected-layer resource 1069 is not a saved selection/mask recipe. [ORA adapter][ora] · [PSD codec][psd-codec] |
| Wider color and bit depth | Verified native PNG16/TIFF16 references and their admitted records use the existing native codec; this does not widen layered exchange. | Native import refuses leaf PNG depth above 8 and encoded orientation. External-color PNGs receive an explicit sRGB-decoding notice; the staged original PNG retains its encoded profile. | Header must be PSD v1, 8-bit RGB with 3 or 4 composite channels. Wider depth, other color modes, extra alpha/spot channels and unrecognized profiles refuse. [Store][store] · [PNG inspection][ora-png] · [ORA adapter][ora] · [PSD codec][psd-codec] |
| Print resolution and incidental metadata | Only declared native records survive. | Print resolution, extension attributes and other opaque members remain original-archive-only after native adoption, except the fixed carrier below. | Handled structural/profile/selection records are distinct from source-only resources and layer metadata. No blanket metadata custody claim. [ORA adapter][ora] · [PSD bridge][psd-bridge] |

### Blend, group and pixel-mask details

ORA supports Normal, Multiply, Screen, Overlay, Darken, Lighten, Color Dodge, Color Burn, Hard Light, Soft Light, Difference, Hue, Saturation, Color and Luminosity.
PSD supports that named set plus Exclusion; its exact four-character keys are defined separately.
A blend supported by PSD is not automatically supported by ORA. [ORA limits][ora-model] · [PSD limits][psd-model]

The XML reader accepts ORA 0.0.1–0.0.6. Native OpenRaster export emits 0.0.6; the low-level XML writer emits the package's validated `version`.
Full-opacity Auto groups with an inactive non-Normal operator are admitted as native Pass Through only for 0.0.4–0.0.6, with that operator retained by the original archive.
Fractional Auto in 0.0.4/0.0.5 becomes isolated; fractional Auto in 0.0.6 refuses.
Active non-Normal isolated group blending refuses, and native fractional Pass Through cannot export to ORA. [XML][ora-xml] · [Adapter][ora]

PSD photo-mask preservation requires the original verified 8-bit, unoriented, unprofiled PNG color source, original dimensions, unrotated whole-pixel placement inside the canvas, and an exactly representable opacity byte.
Native photo edits, repairs, perspective, incompatible masks or effects do not enter that preservation path.
Compatible authored mask paint is replayed onto the separate grayscale plane; density remains separate.
PSD mask parsing admits the declared absolute user-mask form, outside coverage 0 or 255, enabled/disabled state and the supported layer density byte; unsupported positioning/blending flags, feather/other parameters or extra mask metadata refuse. [Mask export][mask-export] · [Mask parser][psd-codec]

PSD clipping additionally requires visible Normal participants, a full-opacity base and adjacent members in the same folder.
Partial-alpha base pixels are permitted; base/member masks retain their independent planes only when the mask rules also pass.
The native scratch calculation reserves ancestor folder canvases and two clipping planes, or three when a member mask requires one.
Hidden/zero-opacity folders and disabled masks do not evade this reservation. [Clipping validation][psd-model] · [Export source checks][psd-bridge]

PSD input supports bounded raw, PackBits RLE, ZIP and ZIP-with-prediction channel decoding; that compression support does not widen the admitted color/depth or layer-record subset. [Channel reader][psd-input]

## Metadata custody and explicit losses

| Record | Low-level external read/write | Native adoption and next export at the stated baseline |
| --- | --- | --- |
| ORA `metadata/external.txt` | Opaque bytes at one exact path, at most 262,144 bytes. | Native v144 retains exact bytes, including present-empty distinct from absent. ORA export includes them without interpretation; PSD export reports that they remain native and omits them. [Carrier][ora-carrier] · [Store][store] · [Adapter][ora] |
| Other ORA opaque members and extension attributes | Bounded archive model can retain these without interpretation. | Remain in the original archive; they are not general native carriers. New ORA export emits its own loss report, not arbitrary original metadata. [Archive][ora-archive] · [Adapter][ora] |
| PSD ICC 1039 and untagged 1041 | Bounded resource tuples. | Recognizes the app's canonical sRGB profile or the exact published sRGB2014 profile (3,024 bytes, SHA-256 `384b832de3412066743b52a75ee906b6fb9fb8d9e09e936fc2c43223815c6e0a`). An embedded profile plus 1041 requires exactly one zero byte. Untagged RGB is explicitly assumed sRGB. Export generates the app sRGB profile; 1041 itself remains source-only. [Bridge][psd-bridge] |
| PSD layer selection 1069 | Separate positive, unique selected leaf IDs. | Handled separately from additional image resources; current selection is regenerated on export. [Codec][psd-codec] |
| Other admitted PSD image resources, including 1034 at this baseline | Immutable ID/raw Pascal-name/payload tuples can round-trip through the low-level PSD model. | Each additional non-ICC resource gets its ordered, ID-specific source-only omission notice. Native Save/new PSD does not preserve its bytes. [Model][psd-model] · [Bridge][psd-bridge] |
| PSD incidental layer records | Explicitly allowed `lclr`, `lnsr`, `lyvr` and neutral/limited settings are validated and reviewed. | The documented metadata/settings stay in the source PSD. Unsupported essential layer keys, active unsupported settings and global layer records refuse. [Codec][psd-codec] |
| Copyright 1034 / native146 candidate | Agreed finite carrier: canonical one-byte false/true flag and exact raw name up to 255 bytes; absent is distinct from false. | **Pending joined runtime qualification and integration.** Source components/contract do not establish runtime custody. Required scope includes independent Current/Reset, strict malformed native refusal, malformed external source-only review, source-unavailable named reopen/export and empty-document/history guards. [Approved scope][copyright-scope] · [Owner agreement][copyright-owner] |

The only currently adopted inert opaque interchange-metadata payload is the fixed ORA member above.
Unknown PSD resource preservation in the codec is not proof that native Save retained it.
The copyright candidate does not authorize arbitrary PSD metadata, XML passthrough, active content or a new schema-allocation policy.

## Actual format and adoption budgets

These are ceilings, not promises that every combination fits. Source verification, representable geometry, native recipe limits, device memory and simultaneous scratch allocations can refuse a smaller file.

| Budget | Exact ceiling or rule | Source |
| --- | --- | --- |
| Native layer/tree | 12 editable leaves; 12 groups; group depth 4. | [Model][model], [Tree][tree] |
| Native serialized document | 3,000,000 encoded UTF-8 bytes per encoded document; Current/Reset envelope 6,000,512 bytes. Feature-selected native versions remain separately validated. | [Store][store] |
| Native names and placement | Names at most 42 characters; normalized centers in 0–1; scale 0.1–2. Layered adoption must reproduce exact integer placement, not merely fit these ranges. | [Model][model], [ORA adapter][ora] |
| Embedded native package | 120 MiB file; 112 MiB aggregate original/artwork assets; at most 24 distinct originals and 128 custom artwork entries; original edge at most 16,384 and 64,000,000 pixels. | [Package][embedded] |
| Linked native file | 6,010,000 bytes; no embedded originals. The native project payload still has its own 6,000,512-byte cap. | [Package][embedded], [Format][format] |
| ORA file/expanded ZIP | 32 MiB file and 32 MiB total expanded entries; at most 64 entries; 16 MiB per entry. Writer reserves 24,576 bytes below the archive cap for package overhead. | [ZIP][ora-zip], [Archive][ora-archive] |
| ORA XML/opaque members | 256 KiB stack XML; 256 KiB per opaque member; at most 12 retained extension attributes per record and 1,024 characters per value. | [ORA limits][ora-model], [Archive][ora-archive] |
| ORA image sizes | Edge at most 4,096; at most 4,194,304 pixels per canvas/image; summed leaf raster pixels at most 18,874,368. Thumbnail edge at most 256, non-interlaced and 8-bit. | [ORA limits][ora-model], [Archive][ora-archive] |
| ORA stack | Archive model permits 13 leaves (12 plus exported background), 12 groups, depth 4. Native adoption permits 12 leaves after removing a verified marked background. Offsets are bounded to ±32,768 before stricter native placement checks. | [ORA limits][ora-model], [ORA adapter][ora] |
| PSD file/decode/scratch | 32 MiB file; separate 32 MiB decoded pixel/mask budget; separate 32 MiB native Group/clipping scratch budget. Mask expansion scratch is counted during decoding. | [PSD limits][psd-model], [Codec][psd-codec] |
| PSD image/tree | Edge at most 4,096; 4,194,304 canvas pixels; codec 13 raster leaves and 37 layer records including folder markers; 12 groups/depth 4. **Native PSD import caps all leaves at 12**, including an exported background raster. Offsets are bounded to ±32,768 before native geometry checks. | [PSD model][psd-model], [Bridge][psd-bridge] |
| PSD resources/extra data | At most 80 ordinary image resources plus separately modeled selection 1069; 1 MiB aggregate payload including selection; unique resource IDs in 0–65,535; each raw name at most 255 bytes. Resource framing section at most 1 MiB + 24 KiB; layer extra-record data at most 64 KiB. | [PSD model][psd-model], [Codec][psd-codec] |
| Separate imported masks | 262,144 samples per mask; 1,048,576 per document including layer and folder mask samples. Edited bitmap Group masks that need a full-canvas plane must also fit the per-mask ceiling. | [Mask model][mask-model], [PSD model][psd-model], [Bridge][psd-bridge] |

Native export's optional background slot does not widen native import. In particular, a legal 12-leaf native PSD export plus its background produces 13 raster leaves and exceeds the native PSD importer.
Similarly, a low-level archive/model admitting high-depth PNGs, extra metadata or broad offsets does not mean native adoption accepts those records.

## Failure, review and recovery contract

- The import planner validates the complete supported structure before adoption. Unsupported essential ORA nodes and unknown PSD layer-record keys refuse with the relevant record context; malformed resources, duplicates, invalid identities and budget violations also refuse. [XML][ora-xml] · [Codec][psd-codec]
- External opaque data is not executed. Safe source-only retention is reported explicitly; incompatible essential content is not silently flattened or discarded to manufacture a successful import.
- Imported raster assets are staged independently. Materialization failure discards unadopted sources; the native document and Reset are adopted together only through the existing route. [Dispatcher][format]
- Loss review is specific to the operation: ORA keeps its fixed member, PSD omits that member with a notice, and PSD resource omission does not masquerade as native custody. Supported leaf rasterization is explained separately from refusal. [ORA adapter][ora] · [PSD bridge][psd-bridge]
- The scoped mounted receipts below exercise populated dirty-work Cancel/refusal, original/named/destination custody and supported edit/save/reopen/export recovery. They are ordinary fresh-composition checks unless a receipt explicitly says otherwise; they do not establish process-death recovery.
- A successful source-table review does not satisfy runtime gates. Qualified bytes, signed input, selector, independent decoder/oracle and failure records remain attached to each original evidence receipt.

## Qualification receipts and preserved failures

This is a scope index, not a new test run or a replacement for the canonical [ledger][ledger].
API29/API35 receipts remain bound to their original application/test inputs; actual integration and Standard are recorded separately.

| Scoped result | Original evidence and retained boundary |
| --- | --- |
| PSD Exclusion | Run 47610451093: [API29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47610451093/artifacts/15971940027), [API35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47610451093/artifacts/15971142357). Editable `smud`, named reopen and independent colors/overlap; no ORA Exclusion claim. Earlier run 47610246807 retains its initial Exclusion fixture failure and the separately passing protected-destination retry on [API29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47610246807/job/145959576987) and [API35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47610246807/job/145959576947). |
| ORA Auto/inactive group operator | Run 47718575013: [API29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47718575013/artifacts/16017390150), [API35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47718575013/artifacts/16017235815). Modern/legacy admission and retained active/fractional refusals. |
| PSD masked clipping member | Run 47732922114: [API29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47732922114/artifacts/16022574593), [API35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47732922114/artifacts/16022704015). Compatible separate mask/source planes and selection; wider clipping remains bounded. |
| PSD partial-alpha base | Run 47887740830: [API29](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47887740830/artifacts/16090942543), [API35](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47887740830/artifacts/16091053606). Editable planes, folder opacity, named reopen and independent overlap. |
| PSD editable clipping-base mask | [#266](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/266), corrected mounted [48016200980](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48016200980). Earlier unchanged-production controls and failing held-history fixture remain in the PR. |
| PSD density and Group-mask rasterization review | [#432](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/432): [49192633162](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49192633162) retains three passes plus the initial outbound failure per tier; [49195306467](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49195306467) is the corrected outbound method. [49197444809](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49197444809) retains the Group fixture compile failure; [49198876944](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49198876944) is the corrected Group method. Five distinct methods across three passing inputs, not one five-method run. [Standard 49201482289](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49201482289) · [Carry](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7686162742). |
| Existing native143 Group style masks | [#434](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/434), [49199910266](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49199910266): seven methods per tier, isolated Group Offset shadow/Outer stroke masks, named native reopen and PNG. This is native style evidence, not PSD/ORA Group-effect support. [Standard 49204141689](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49204141689) · [Carry](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7686535061). |
| Existing native144 fixed ORA custody | [#435](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/435), [49201051711](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49201051711): two methods per tier, absent/empty/exact bytes and native reopen/ORA export after original archive removal. [Standard 49205809725](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49205809725) · [Carry](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7686771800). |
| PSD source-only resource review | [49355105313/1](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49355105313), two affected methods per API, application `3a609650c1f35decaff69ff57b7e9e25a6e8b044`, tree `ea7853a4a24aa3219620ba1b898a00f358e8f65d`. Ordered resource/name/bounds checks, populated Cancel/refusal custody and supported named/history/export recovery. This establishes truthful loss reporting, not general native metadata custody. [Exact scope](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7709564754). Actual #439 is the stated source baseline; [Standard 49367287879/1](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49367287879) took 4m59s with Android skipped. [Integration](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7710990796). |
| Valid essential PSD vector-mask refusal | **Runtime qualified; fixture/current-base integration outstanding.** [49368360539/1](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49368360539), one method per API, original app `ed2fd97e57cd7f171960e35f67c96c5630a89b0c` (438-based), check `aca755ba6c96f8e90cb445068246fe6b60dd21ad`. Independent valid 190-byte `vmsk`/64-inside–192-outside coverage, record-specific refusal preserving dirty work, then supported edit/history/named fresh Open/export recovery. [Qualified receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7711159515) · [Immutable evidence](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/feab0ab3ae9c8a1f3363f57bba49b81c2157ba3c/docs/pro-work/gz3-density/essential). No vector-import, process-death, metadata-custody or full-P11 credit. |

The essential receipt also preserves the reader's corrected checksum-file path expectation; no application/test failure or CI retry is relabeled or erased.
The copyright1034/native146 components require their own joined proof and applicable integration; neither this table nor the essential result supplies that credit.
Reusable document actions retain their separate preflight, compatible-target, cancellation and atomic-history acceptance conditions under P11. [P11 contract][p11-contract]
Any original-row disposition belongs to the applicable integration decision after source and evidence review, not to this document's author.

## Immutable source index

All implementation links below are pinned to the stated baseline. Candidate scope/evidence links above remain independently versioned.

[actual439]: https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/6f8ac3597230901ceead4cf4c16532de85a897cf
[p11-contract]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/docs/PRE_VIDEO_COMPLETION_BLUEPRINT.md#native-fidelity-interchange-and-actions--p11
[p11-row]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/docs/PRE_VIDEO_CHILD_EVIDENCE.md
[ledger]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/docs/WORK_LEDGER.md
[model]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProModel.kt
[tree]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProLayerTree.kt
[store]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProStore.kt
[native-session]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/NativeWorkModel.kt
[embedded]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/EmbeddedProProjectFile.kt
[linked]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/LinkedProProjectFile.kt
[format]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProLayeredFormat.kt
[ora]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraInterop.kt
[ora-model]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraModel.kt
[ora-archive]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraArchive.kt
[ora-xml]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraStackXml.kt
[ora-png]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraPngCodec.kt
[ora-zip]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraZip.kt
[ora-carrier]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraExternalText.kt
[psd-model]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProPsdModel.kt
[psd-codec]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProPsdCodec.kt
[psd-input]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProPsdInput.kt
[psd-bridge]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProPsdNativeBridge.kt
[mask-export]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProPsdEditableMaskExport.kt
[mask-model]: https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/6f8ac3597230901ceead4cf4c16532de85a897cf/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProImportedPixelMask.kt
[copyright-scope]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7710467609
[copyright-owner]: https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7710910864
