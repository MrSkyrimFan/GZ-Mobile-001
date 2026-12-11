# P09 feathered Ellipse donor — READY

Status: **READY for Sol's serial Standard and integration gate.** This is a bounded P09 workflow qualification. The integrated handset APK remains held.

## Exact revisions

| Role | Revision |
| --- | --- |
| Starting live main | `bde83ab235b947052661458f1c2b7d7228e092d4` (#349) |
| Signed application | `8365ff56b5092b077af6cd1e4c9b776359f92d31` |
| Signed application tree | `a3774d0b5879847740cb6329c159bc3f3175c96d` |
| Private check | `69f16d966db1d984fb14df4af615408922abce68` |
| Signed scope | [48704932771](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48704932771), attempt 1 |
| Current integration base | `456ced26e8a1095675bf877f3697f40f516a8a3b` (#355) |
| Current-base READY head | `93f63dedfe793801fe2fbe8eeeaabaadf282e000` |
| READY tree | `62f02f3230b1a6b59100d94910466ce781ec976d` |
| READY branch | `gpt/pro-ellipse-ready` |

The runtime receipt belongs to the signed application above. The READY head contains reviewed incoming changes; it is not represented as an identical APK or as having run this scoped batch itself.

## Result and implementation

An eligible unmasked, unrotated photo can use Clone or Heal to sample another photo through its feathered Ellipse mask within an eligible isolated Group. Both **Current and below** and **Visible**, and both **normal and inverted** polarity, passed the mounted workflows.

Only two application/test paths change:

- `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt` — blob `a6c597dc3bb1d816f35625ebc1f0773341a6b70c`.
- `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt` — blob `b5794ce1367118c2bec2c05bfa80dd87b7cf27d3`.

Production changes only the comment and existing positive-feather Group shape predicate from Rectangle to Rectangle-or-Ellipse. Rendering, stored formats, placement, source ownership, precision and memory guards are unchanged. The feature delta contains no workflows, runner scripts or evidence files.

## Pixel and mounted-workflow witnesses

The 64 × 64 document has a 64 × 32 striped donor. Its literal ellipse bounds are `(7.5, 2.5, 57.5, 22.5)`, with center `(32.5,12.5)`, radii `(25,10)` and feather `1/64` (native radius 1). An independent ARGB8888 software Canvas uses those literal bounds and the platform blur/inversion operation, without production path, transform or raster helpers to calculate expected alpha.

- `(47,19)` is wholly inside the hard ellipse; `(47,21)` is wholly outside. Their softened counterparts and the on-curve `(47,20)` have partial coverage with the expected polarity ordering.
- `(54,20)` is inside the bounding rectangle but outside the ellipse. The ellipse equation at its center is 1.4144; hard coverage differs from the rectangle control, and the soft donor predictions have disjoint tolerance intervals.
- Native column 55 independently distinguishes the sampling modes. The lower fallback is gray 50 on stripe rows 19–21 and 200 elsewhere; the masked donor is 200 on those rows and 100 elsewhere. Visible adds gray 140 at opacity .4 above the target. Thus Below is `fallback + (texture - fallback) × alpha`, and Visible is `.6 × Below + 56`. Heal uses `80 + donor center - donor 5×5 mean`. Every stored donor pixel is checked with the predeclared Clone3/Heal6 rounding bounds; the mode alternatives must have disjoint intervals.
- Actual captured radius .04, hardness1, strength255 and half-pixel coordinates are asserted. The donor and Heal neighborhoods stay within the photo, and the second Heal target neighborhood avoids the first repair.
- The actual enabled Ellipse Mask/Feather/Invert controls are used. Invert retires the old armed graph while preserving the frozen repair through Undo/Redo and a named reopen before explicit donor refresh.
- Clone retains same-point refusal, then previews/applies a distinct adjacent-row donor. Heal rearms and adds a second repair with a new donor while keeping the first exact.
- PNG is exported through the mounted Options route and independently decoded. Final named reopen, repair arrays, owner IDs, history and all four original source byte arrays are checked. Source-byte mutation also cancels a stroke atomically; the test restores the source in `finally`.

## Qualification

| Tier | Selected / passed | Failures / errors / skips | Raw runner time | Heap |
| --- | --- | --- | --- | --- |
| Android 10 / API29 | 20 / 20 | 0 / 0 / 0 | 501.847 s | 256m |
| Android 15 / API35 | 20 / 20 | 0 / 0 / 0 | 874.687 s | 192m |

The single batch includes eight new Ellipse methods and all twelve inherited methods affected by three explicitly superseded metadata assertions. A valid feathered Lasso replaces the old Ellipse refusal in the hard-mask helper; the two Rectangle helpers move Ellipse from refused to admitted. Reversing those three sites and removing the new insertion reconstructs the entire original test file exactly.

Source/selector checks, JVM, both assemblies and v2 signing passed. Root and an independent reviewer verified exact raw starts/completions, 20 unique JUnit methods, zero failures/errors/skips, source stamps, installer-input APK hashes, fresh user-0 installation, and all completion/capture proofs. API35 has one start/exit pair and exact durable terminal `0\n`. Installation linkage uses the verified runner input/hash/install flow; no independently pulled device-APK hash is claimed.

Actual APK SHA-256:
- app: `6f306195a501955e60cd0e6bf1eabc1586415f3274f050bc4306a2370bcc5f69`
- test: `624b54d54b9084f04b9d38f8a13336f7d232c31b07d4fb9806bdfbd6915bb413`

Actual v2 certificates match signer `94099cc27389aafc8cf37859e19e83be533429e0027058d21fa7f1447b31a9e5`. The independent audit verified each signed-data signature; full chunked APK content-digest verification remains the matching CI apksigner proof.

See [RECEIPTS.json](RECEIPTS.json), [RAW_AUDIT.json](RAW_AUDIT.json), [SIGNERS.json](SIGNERS.json), [CONFIG.json](CONFIG.json), [SCOPE.json](SCOPE.json), the raw/JUnit files, and the compact host receipts.

## Memory and carried evidence

The existing 32 MiB Group scratch admission remains. The 1024/1700 boundary documents are **metadata-only admission controls**, not executed large-bitmap or peak-memory measurements. Existing native placement, grouped root-donor, rotation, precision, source/participant and patch/document limits remain unchanged.

[Carried receipts](CARRIED.json) retain the hard-mask #334 and Rectangle #338/#341 source/run attribution and historical failures. They are not counted as new Ellipse results. The twelve affected Rectangle/hard-mask methods also passed in this new run.

## Integration applicability

The exact #352 Frame, #353 documentation, #354 R12/R10 and #355 R11 changes were independently reviewed and bound to their actual merge trees and ordered parents. Applying those incoming changes to the signed P09 tree exactly reconstructs all 1,056 leaves of READY: 17 reviewed incoming app/test differences, 58 Markdown differences, and no build/workflow differences. The ordinary Pro PNG route and relevant Pro sampling, rendering, store, history and workspace inputs remain intact.

[REUSE.json](REUSE.json) records this source applicability. Sol retains the required serial Standard, synthetic checkout/tree verification, expected-head integration and actual merge verification. No broad P09 family closure or handset release is asserted.
