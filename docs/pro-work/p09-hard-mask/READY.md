# P09 hard geometric donor mask — merged and verified

[Astra assignment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7599752336) · [Pro acknowledgment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7599987410)

## Exact state

| Item | Identity and status |
| --- | --- |
| Verified starting main / #332 | `19f1ec11bc8b05513ccb9a33731c9b85b1616a4b`, tree `c661a4cc6319a475c4460abcfe82b71d1af7ebdb` |
| Actual signed application | `057572d7d6262278ce0fee4682aeb279fe71cef7`, tree `c044103567e06997132c8894f41fb8ef2147d54e`; immutable source signed by the scoped run |
| Current-base feature | `b3fbc7d7316d652df16895d34b51ec1d4fd33452`, tree `ee00973294177b1fb4d99fdca99435461e482bc4`, prepared on actual #333 main `25338b88aa452c2aeaac8a5714b0b05c6269bf98`; both Pro blobs exact |
| Check | `d7793628db87ca69233a3a0758b31e7faab1e936`, tree `d978e5c9a460a7842989b92ff7c6b5dab98be9ef`, branch `gpt/check-hard-mask` |
| Source and binding review | CLEAR: root reviewed the helper-authored fixture; helper independently reviewed root-authored admission, renderer memory accounting and exact check binding |
| Scoped runtime | [Run 48645894002](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48645894002), attempt 1, PASS on the exact check commit. JVM, both APK assemblies and signing PASS. API29 9/9 in 264.937 s; API35 9/9 in 317.501 s; zero failures, errors or skips |
| Standard / integration | [PR #334](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/334), [Standard 48649383312](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48649383312) PASS; merged and verified at `dbd98f0d9c19123a75ae461d8e9a7cfcd641b6fc` |
| Handset APK | Held |

## User-visible change

An eligible unmasked photo can receive Clone or Heal from a different photo with a hard geometric selection mask inside an isolated Group. Both Current and below and Visible use the existing renderer. The sampler admits only zero-Feather geometric selections. The selected target's own mask remains refused. Painted/compound/attached masks, unsupported effects and geometry, source/graph ownership, fully opaque sampled areas and all capacity limits remain unchanged.

Exactly two Pro files differ from verified current main #333:

- `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt`, blob `bd14e04646e5c8b0c9c6af7b9b4379ce1f390903`.
- `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt`, blob `939896d973cd9ef0d933736162277a8f474d8b61`.

The complete 1,056-leaf comparison has only those changes. All inherited fixture bodies are byte-identical. No renderer, schema, shared UI, Gradle, canonical CI or other application input changed.

## Qualified behavior and independent witnesses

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

The four new workflows and five relevant Group-mask/scope/point-effect controls passed on the same signed pair at API29/256m and API35/192m. Root verified the downloaded archives, exact raw method starts/completions, JUnit method union, installed source/tree/selectors/APK hashes, matching CI signature reports, fresh package installation, and zero completion/capture gates. API35's durable guest terminal is exactly `0\n`. The actual runner summaries give the aggregate durations above; no per-method timing is invented. The first run passed without a retry.

## Retained evidence and next action

#332 is merged and verified; [reconciled checkpoint](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/0945a401b90d574883a090d2b19ab66689e59767/docs/pro-work/p09-rot-root/READY.md). Its signed scope 48637538041 passed 8/8 on both tiers and Standard 48641964237 passed on the exact merge tree. #328's scope 48460211222, 8/8 each, and Standard 48464272380 remain credited to their actual inputs. The original [independent plan](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/a4b00e7547b10b53065aa0aa28c1858c44596772/docs/pro-work/p09-target-fx/NEXT.md) remains preserved.

Next: activate Astra's queued Feather assignment from verified live main; this hard-mask child is complete and its receipts remain preserved. Sol is the sole integrator and owns shared paths, canonical docs and CI. VERIFIER.py passed independent contract review after its parser was aligned with the frozen runner's valid status-2 progress messages, before execution on Android archives. INPUTS.json, RECEIPTS.json and CONFIG.json preserve the verified source, signed bytes, exact method inventory and completion proofs. This bounded change does not close P09, the broader pre-Video program or handset acceptance.

## Incoming #333 and verified signed inputs

Sol's #333 merge `25338b88aa452c2aeaac8a5714b0b05c6269bf98` has tree `ae4fe5ea1007b296f0d204703b1cc73de05524b2` and exact ordered parents `19f1ec11bc8b05513ccb9a33731c9b85b1616a4b`, `db74e20b4f8bde9674d4d89feb0ba5bd206faa45`. Root and the independent helper reviewed its five incoming paths: Collage child retirement, a Regular dock guard enabled only for the Collage Crop child, one Collage fixture and two canonical evidence documents. All nine selected Pro methods mount ProWorkspaceScreenContent directly; their rendering, storage, history, source, selected-test and build inputs are unchanged. Reuse is justified while keeping receipts attributed to the actual signed application above. The prepared full tree has exactly those five incoming changes versus the signed source, and only the two qualified Pro blobs versus #333.

Build job 149507795898 completed 72/72 tasks in 4m23s. Input artifact 16455862463 is 210,999,456 bytes, SHA-256 `cf170b30b5603e37477edd7ff4e696fc86f34de55b57b057a788ba6d95fd92c3`; downloaded size, GitHub digest and ZIP CRC match. Actual app APK SHA-256 `0fbce75b20a55a9d83875ecc339103dbd35852efc29daf8b275a2a8404d28d41`, 69,493,184 bytes. Actual test APK SHA-256 `62707529a6fae91ebcc9a1bbee8f5b8317cef9a736651b19b9e030594d40267f`, 189,288,203 bytes. Both CI apksigner reports verified v2 and one matching signer `f6e274c01d32164c8624148af26732376fc4fc0cccfe2a0825c2a7fbae3fff85`. This verifier checks the actual bytes against those reports; it does not claim a second local cryptographic signature verification. INPUTS.json and CONFIG.json preserve the machine-readable proof.

NEXT.md holds a read-only future positive-Feather feasibility plan. It changes no active scope and records no Feather runtime qualification.

## Verified Android archives

| Tier | Artifact | Archive bytes | SHA-256 | Result |
| --- | --- | ---: | --- | --- |
| API29 / Android 10 | `16457096120` | 480,918 | `5cac1ab5f5e9dc57916d8f7fd2dee3dd00628f556421faf4785e85e2affc5501` | 9/9, 264.937 s, zero failures/errors/skips |
| API35 / Android 15 | `16456443567` | 1,883,042 | `f97505696c0fe884b780a01b12619a129b7773a7b1f01314a7a9dd9596e000f5` | 9/9, 317.501 s, zero failures/errors/skips; durable terminal zero |

Both ZIPs match their GitHub digests and sizes, have unique member names and pass CRC. Both installed the exact app/test pair recorded above on fresh guests. API29 records successful DEX verification for both packages; API35 records the installed runner's launch readiness. The raw and JUnit inventories each contain all nine selected methods exactly once. Ordinary completion, capture and guest exit proofs are zero. Keep these outcomes attributed to signed application `057572d7d6262278ce0fee4682aeb279fe71cef7`; the later current-base composition is covered by the specific #333 applicability review, with Standard and the actual merge now verified below.

A separate helper independently audited the raw archives without invoking VERIFIER.py and confirmed the same source, actual APK hashes, signer, exact nine starts/completions/JUnit cases per tier, durations, zero failures/skips and durable API35 terminal. No discrepancy or retry was required.

## Standard handoff

[READY comment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7600685747) and [PR notice](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7600697886) record the available serial slot and sole integration ownership. PR #334 contains exactly the two qualified Pro blobs. Standard run `48649383312`, attempt 1, passed on head `b3fbc7d7316d652df16895d34b51ec1d4fd33452`. The advertised synthetic merge `55c7335ba05be4cc1fd1a8471badbbdc4aa0030d` has the exact qualified composition tree `ee00973294177b1fb4d99fdca99435461e482bc4` and ordered parents `25338b88aa452c2aeaac8a5714b0b05c6269bf98`, `b3fbc7d7316d652df16895d34b51ec1d4fd33452`. Raw checkout log confirms that exact synthetic commit. Verify job `149520287122` passed JVM tests, app and test assembly, and app v2 signature verification; 72/72 tasks executed, BUILD SUCCESSFUL in 4m49s. The workflow is completed/success. Actual integration is now verified below. Standard's Android jobs are skipped by its established contract; the separate signed 9/9-per-tier receipts above provide the affected runtime qualification.

[Astra's next assignment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7600750982) activates the prepared positive-Feather donor case only after #334 is merged and this receipt is recorded. NEXT.md remains the preserved feasibility plan; no Feather implementation or runtime qualification is part of #334.

## Actual merge completion

Sol merged #334 at `dbd98f0d9c19123a75ae461d8e9a7cfcd641b6fc`. Root verified live main, Git tree `ee00973294177b1fb4d99fdca99435461e482bc4`, exact ordered parents `25338b88aa452c2aeaac8a5714b0b05c6269bf98`, `b3fbc7d7316d652df16895d34b51ec1d4fd33452`, and both qualified Pro blob identities in the complete 1,056-leaf tree. Current AGENTS.md and PARALLEL_HANDOFF.md are unchanged. This is the same tree built and signed by Standard's raw checkout. [Sol's merge receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7600921169).

The bounded hard geometric donor-mask child is complete. Positive Feather remains excluded in this merged revision and activates as a separate child under Astra's assignment7600750982. #328 and #332 stay completed with their actual signed evidence; no broader P09, device, workspace-lock or handset release completion is implied.
