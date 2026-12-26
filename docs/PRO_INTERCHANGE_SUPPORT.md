# Pro interchange support and loss contract

This table describes the formats exposed in Pro and the state a person can recover after import, named Save and a new export. The current supported cases and signed results are recorded in the [pre-Video evidence](PRE_VIDEO_CHILD_EVIDENCE.md#current-pro-dispositions).

| Format | What remains editable | What changes or stays in the source |
| --- | --- | --- |
| Named native Pro project | The supported Pro layer tree, masks, effects, saved selections, Current and Reset remain native. Named reopen verifies the original references. | Named Save stores a recipe and verified source references. Portable transfer and session recovery have separate guarantees. |
| Embedded Pro package (`.gzpropack`) | The supported standalone Current and Reset, selected layer, verified originals and eligible custom sticker artwork travel in the package. | Linked native work and Regular finishes stay outside the admitted portable package. Exact media and asset limits apply. |
| Linked Pro project (`.gzprolink`) | The supported standalone Current and Reset, selected layer and original identities remain editable after verified relink. | Original media bytes remain outside the file. Custom artwork that requires embedding is refused. Linked work and Regular finishes in Current or Reset require native Save to retain their lineage. The [qualified S07 software scope](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/0f515fa006bf34c5b4ebf8cb5874fbb1bb741419/docs/PRE_VIDEO_CHILD_EVIDENCE.md#L292) covers standalone Pro packages. |
| OpenRaster (`.ora`) | Separate supported PNG layers, stacking, placement and supported group behavior remain editable in the adopted native layer tree. | Eligible geometry and edits can be rendered into separate raster layers with a review notice. The fixed opaque `metadata/external.txt` member retains its exact bytes through native custody and ORA re-export. Other opaque members remain in the original archive. Active unrepresentable group masks, clipping and essential unsupported records refuse. |
| Photoshop (`.psd`) | The admitted PSD v1 8-bit RGB/RGBA subset retains separate layers and folders, declared compositing, and compatible clipping and pixel masks. A Normal raster clipping base at 100% layer opacity can retain partial per-pixel alpha. The bounded folder mask retains absolute bounds, exact samples, exterior, enabled state and its separate density field. | Eligible ordinary edits and some native mask paint or inversion are rasterized with review. Wider color, unsupported essential settings and unsafe geometry refuse. New PSD export writes the app’s sRGB profile under the documented profile policy. |

## PSD mask and metadata behavior

- A compatible isolated folder mask keeps raw pixels, density and the disabled state separately. The admitted parameter form uses the bounded absolute mask header and the density byte only. Default density keeps the original canonical export bytes. Unsupported parameter flags, feather, relative bounds and unsupported Pass Through or group effects still refuse.
- PSD canonical copyright resource 1034 retains the one-byte flag and exact raw resource name through native146 Current and Reset and a new PSD export. An empty document cannot keep that carrier. Removing the last layer clears it and Undo restores it with the layer. Exporting to ORA reports the omission while retaining native custody.
- The fixed ORA opaque member and the typed PSD copyright carrier are the declared native metadata cases. The PSD export review reports `metadata/external.txt` as omitted and retained in the native project. Structurally readable PSD resources outside the admitted set remain in the original source with an explicit review notice. The supported selection resource 1069 and profile recognition have their own rules. An independently verified, well-formed essential vector mask refuses before adoption and leaves the current work intact.
- The native, embedded, linked, ORA and PSD size and memory ceilings still apply. The [immutable technical matrix](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/94b10c8c04d5befc5696b072042086f71b52afb4/docs/PRO_INTERCHANGE_SUPPORT.md) records the earlier exact budgets and scope. The folder density addition changes the bounded parameter support and leaves those limits intact.

## Verified workflows

| Result | Evidence |
| --- | --- |
| Essential PSD vector mask refuses before adoption. Supported recovery keeps the existing work, history, named state and bytes. | [Original signed refusal and recovery](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49368360539) |
| Canonical copyright 1034 and native146 preserve exact names and flags, reject malformed records and reopen even when the incoming archive is unavailable. | [Original copyright proof](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49376195499) · [Composed #453 proof](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49647634787) |
| Independent folder-mask density, raw samples, exterior and the disabled state survive real import, named reopen and PSD export. The existing painted and inverted raster path retains its loss review. | [Folder-mask proof](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49653839316) |
| Fixed ORA metadata retains exact native bytes with a separate absent and present-empty distinction. | [Signed native144 scope](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49201051711) |

The attached checks verify specific edited and refused cases. The broader interchange workflow, shared publication, physical devices and owner acceptance retain their [existing requirements](PRE_VIDEO_COMPLETION_BLUEPRINT.md#native-fidelity-interchange-and-actions--p11).
