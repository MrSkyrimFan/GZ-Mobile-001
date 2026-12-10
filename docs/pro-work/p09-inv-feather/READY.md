# P09 inverted Rectangle Feather donor

Status: **SCOPED_CI_RUNNING**. No compilation or Android result is claimed.

- Actual prepared base: `dd24998aac1896dfe90863c7aab6973956d19ef9`, tree `f955f7df014f04d6bdb1c674c0c8f3820c8536f7` (#339).
- Application object: `c32265a19184344d821f5b532138065dc0eb2ade`, tree `0529247739026960431d44af3f8a4651f523214f`, ordered parents [`84c401dd18ebb9331da0ee75d49bfe6df6c46c27`, `dd24998aac1896dfe90863c7aab6973956d19ef9`].
- Feature branch `gpt/pro-inv-feather` now points to the reviewed current-main application c32265a19184344d821f5b532138065dc0eb2ade.
- Sampler blob `31f570db14a2e8a468d37e472d96b8c7861955bf`; test blob `3a374e4cb7cba6eb8c721a4779d3530210230cdf`, SHA256 `23a8e16947e70ec51399353eccecbfd92be8b44f01f448f1a2fd5405b14b2b6f`.
- Prepared check: `f0b5dd37fca8ed4882fe0d006cb435e5b32c92a4`, tree `60df448cbdd71d42c0bb136a0080f640d6eafe7f`, sole parent application. Branch `gpt/check-inv-feather` was created once at the reviewed check.
- Root full-tree proof:1056 application leaves,1062 check leaves; exactly two Pro paths above actual main and seven established CI paths above application. Wrapper differs the previous qualified version only at lines1,5,12,13,100; six runners unchanged.
- Source and complete binding reviews are clear from root and the bounded independent helper.

## Exact affected selection

- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#invertedFeatherCloneBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#invertedFeatherCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#invertedFeatherHealBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#invertedFeatherHealVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherCloneBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherHealBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherHealVisible`

The four positive methods change only their explicitly superseded inversion-refusal control. The hard-mask bodies are byte-identical and their four passes per API carry from #338 scope48662957247. Older #334/#332/#328 receipts remain credited to their own inputs. Any correction retry must identify changed method inputs and carried passes before selecting its scope.

DESIGN.md records the actual Invert workflow, independent soft-edge and mode witnesses with fixed bounds, exact frozen repair, distinct Clone replacement/Heal rearm, source custody and unchanged budgets. STATE.json and BINDING.json record identities and reviews. CONFIG.json pins the exact first run; artifact identities will be added when available. Sol owns Standard/integration; handset APK held.

## Current run

[Run 48670534872](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48670534872), attempt1, push, exact head `f0b5dd37fca8ed4882fe0d006cb435e5b32c92a4`. Source-pin and selector-mode preflight passed. Input job149595080534 is running JVM and both APK assemblies. No Android result is claimed. The source is fixed.

## Incoming shared-dock review

Sol C03/R17 source6bd04c2678ccbb2dde53f2a0c06074aef065c94b (treef85c34367b1b5ccbda31c74b92a1f66be339c9d3) has root and independent conditional source clearance. Exactly three paths differ from the identical #339 base tree. EditorDock changes only the Regular STICKERS call; shared DockChip and SingleAdjustment bodies are byte-identical, and the direct Pro fixture never calls top-level EditorDock. RegularStickerDeck routes discrete changes through its existing selected-sticker callback. The new fixture is outside the eight Pro methods. Actual future PR/merge matching is still required; no result for either lane is inferred from this source review.
