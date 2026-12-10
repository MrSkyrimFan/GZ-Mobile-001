# P09 hard geometric donor mask — reviewed candidate

[Astra assignment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7599752336) · [Pro acknowledgment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7599987410)

## Exact state

| Item | Identity and status |
| --- | --- |
| Verified starting main / #332 | `19f1ec11bc8b05513ccb9a33731c9b85b1616a4b`, tree `c661a4cc6319a475c4460abcfe82b71d1af7ebdb` |
| Actual signed application | `057572d7d6262278ce0fee4682aeb279fe71cef7`, tree `c044103567e06997132c8894f41fb8ef2147d54e`, branch `gpt/pro-hard-mask` |
| Current-base feature | `b3fbc7d7316d652df16895d34b51ec1d4fd33452`, tree `ee00973294177b1fb4d99fdca99435461e482bc4`, prepared on actual #333 main `25338b88aa452c2aeaac8a5714b0b05c6269bf98`; both Pro blobs exact |
| Check | `d7793628db87ca69233a3a0758b31e7faab1e936`, tree `d978e5c9a460a7842989b92ff7c6b5dab98be9ef`, branch `gpt/check-hard-mask` |
| Source and binding review | CLEAR: root reviewed the helper-authored fixture; helper independently reviewed root-authored admission, renderer memory accounting and exact check binding |
| Scoped runtime | [Run 48645894002](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48645894002), attempt 1, running on the exact check commit. JVM, both APK assemblies and signing PASS; actual input archive and APK hashes verified. Android outcomes remain pending |
| Standard / integration | No PR or Standard slot requested yet; Sol owns the serial gate and merge |
| Handset APK | Held |

## User-visible change

An eligible unmasked photo can receive Clone or Heal from a different photo with a hard geometric selection mask inside an isolated Group. Both Current and below and Visible use the existing renderer. The sampler admits only zero-Feather geometric selections. The selected target's own mask remains refused. Painted/compound/attached masks, unsupported effects and geometry, source/graph ownership, fully opaque sampled areas and all capacity limits remain unchanged.

Exactly two Pro files differ from the starting main:

- `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt`, blob `bd14e04646e5c8b0c9c6af7b9b4379ce1f390903`.
- `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt`, blob `939896d973cd9ef0d933736162277a8f474d8b61`.

The complete 1,056-leaf comparison has only those changes. All inherited fixture bodies are byte-identical. No renderer, schema, shared UI, Gradle, canonical CI or other application input changed.

## Independent evidence prepared

Four mounted methods cover Clone/Heal × Below/Visible. The 64×64 scene uses an opaque fallback, half-height hard-masked donor, an eligible unmasked target and a 40% upper overlay. Original stripe values are 200 Below and 176 Visible; after mask inversion they are 50 and 86. The independently calculated Heal centers are 120/104 before and 20/44 after.

Each method checks actual Mask → Invert mask, same-tree armed graph retirement, complete frozen donor arrays, unchanged target pixels, and actual named save/reopen **before** explicit resample or rearm. Clone then replaces the selected stored donor; Heal adds a disjoint new stroke. Both preserve exact Undo/Redo, repeat named reopen, layer/mask/repair ownership, independently decoded PNG and original bytes. Transparent sampled-neighborhood and source-byte refusals preserve document/history/revisions/selection/save target.

Metadata controls admit Rectangle/Ellipse/Freehand hard masks in both inversion states, refuse a masked target and small positive Feather, and retain the exact scratch limit. Two full 1700² Group surfaces use 23,120,000 bytes; three use 34,680,000 bytes and exceed 32 MiB. A Group plus both Feather surfaces is also rejected at that latter size. The 3 MP source/artboard, 12 MP participants, 65,536 patch pixels and 196,608 document patch pixels remain unchanged. Positive Feather remains a separate feature boundary.

## Scoped check binding

The check has the application as its sole parent. Its 1,062 leaves differ from the 1,056-leaf application tree only in six runner scripts and the scoped wrapper. Six runner scripts are exactly the previously qualified blobs. Relative to the passing #332 wrapper, only name, trigger branch, application commit, application tree and method selectors differ. All nine selectors exist exactly once:

- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskCloneBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskHealBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskHealVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#maskedGroupDonorIsFrozenUntilResampleAndReopens`
- `com.greenezone.gzphotoeditor.AndroidProSampledHealGestureTest#maskedGroupHealKeepsFrozenPixelsAfterMaskEditAndReopens`
- `com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest#cloneSamplesBelowAndVisibleStacksAndResamplesTheStoredScopeAfterNamedReopen`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxCloneBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxHealVisible`

The new four workflows and five relevant Group-mask/scope/point-effect controls run on the same signed pair at API29/256m and API35/192m. The existing source/tree, signature, exact-method, completion/capture and API35 durable-terminal gates remain intact. No runtime pass is claimed by source review.

## Retained evidence and next action

#332 is merged and verified; [reconciled checkpoint](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/0945a401b90d574883a090d2b19ab66689e59767/docs/pro-work/p09-rot-root/READY.md). Its signed scope 48637538041 passed 8/8 on both tiers and Standard 48641964237 passed on the exact merge tree. #328's scope 48460211222, 8/8 each, and Standard 48464272380 remain credited to their actual inputs. The original [independent plan](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/a4b00e7547b10b53065aa0aa28c1858c44596772/docs/pro-work/p09-target-fx/NEXT.md) remains preserved.

Next: preserve the first scoped run's results, verify the signed archives and raw receipts, then post READY and current-base preparation in #251 for Sol. VERIFIER.py passed independent contract review after its parser was aligned with the frozen runner's valid status-2 progress messages. Actual input archive, APK hashes, matching single v2 signature reports, exact source/tree and all nine selectors are verified; Android archive verification remains pending. Sol owns C03 independently, shared paths, canonical docs/CI, the serial Standard queue and all merges. This bounded work does not close P09 or any broader acceptance gate.

## Incoming #333 and verified signed inputs

Sol's #333 merge `25338b88aa452c2aeaac8a5714b0b05c6269bf98` has tree `ae4fe5ea1007b296f0d204703b1cc73de05524b2` and exact ordered parents `19f1ec11bc8b05513ccb9a33731c9b85b1616a4b`, `db74e20b4f8bde9674d4d89feb0ba5bd206faa45`. Root and the independent helper reviewed its five incoming paths: Collage child retirement, a Regular dock guard enabled only for the Collage Crop child, one Collage fixture and two canonical evidence documents. All nine selected Pro methods mount ProWorkspaceScreenContent directly; their rendering, storage, history, source, selected-test and build inputs are unchanged. Reuse is justified while keeping receipts attributed to the actual signed application above. The prepared full tree has exactly those five incoming changes versus the signed source, and only the two qualified Pro blobs versus #333.

Build job149507795898 completed 72/72 tasks in4m23s. Input artifact16455862463 is210,999,456 bytes, SHA-256 `cf170b30b5603e37477edd7ff4e696fc86f34de55b57b057a788ba6d95fd92c3`; downloaded size, GitHub digest and ZIP CRC match. Actual app APK SHA-256 `0fbce75b20a55a9d83875ecc339103dbd35852efc29daf8b275a2a8404d28d41`,69,493,184 bytes. Actual test APK SHA-256 `62707529a6fae91ebcc9a1bbee8f5b8317cef9a736651b19b9e030594d40267f`,189,288,203 bytes. Both CI apksigner reports verified v2 and one matching signer `f6e274c01d32164c8624148af26732376fc4fc0cccfe2a0825c2a7fbae3fff85`. This verifier checks the actual bytes against those reports; it does not claim a second local cryptographic signature verification. INPUTS.json and CONFIG.json preserve the machine-readable proof.

NEXT.md holds a read-only future positive-Feather feasibility plan. It changes no active scope and records no Feather runtime qualification.
