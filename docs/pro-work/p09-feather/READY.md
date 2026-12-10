# P09 non-inverted Rectangle Feather donor

Status: **STANDARD_RUNNING**. The exact corrected source passed the eight selected methods on API29 and API35. Root and independent receipt audits are complete on both tiers. Current main and the prepared feature head were freshly verified. PR #338 occupies the serial Standard slot; completed Standard and actual merge verification remain pending.

## Exact identities

| Role | Commit | Tree |
| --- | --- | --- |
| Prepared feature on current main | `da60ecee6e1e3371877dd1bdce59df466165b5c9` | `c8fa46c59404c94293a057f3b78a6ae7b930ad25` |
| Verified actual #337 main | `f08320fc5cecaffa924eba4dfffe068b8910e02c` | `45f8bad76349f39c26fc8aa89507a47aaaba005f` |
| Actual signed application | `b9ae1585959621ab61ca382b720f546b684943ba` | `9283ecfc141d7b1baefd0d5b1fd60a666753f013` |
| Actual scoped check | `f0e9714800042323337b5a696dc9796e72d87496` | `6d663533964600c7dfe25f4617cba7ba08b18032` |

Prepared feature parents are [`b9ae1585959621ab61ca382b720f546b684943ba`, `f08320fc5cecaffa924eba4dfffe068b8910e02c`]. Actual #337 main parents are [`a60a1d514a9caf6f8e3b57e0c06af6dca12d38c4`, `f10f7e2e35d924fddd07dac9eef9b4add1fa44b7`].

The feature branch is `gpt/pro-feather-donor`. It contains exactly two Pro changes above current main:

- `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt`: `a22b839c6d49fa72acb750d44d3875b59a9ea819`.
- `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt`: `eacaa1a3d657b51e660c0b01b61c5dc11ab2fd3e`, file SHA256 `7683f25426a175dfe0690de87b1f30be200fdbe6cfc22d5860d37708ba791baf`.

The prepared application is not relabeled as the signed runtime source. Root and independent full-tree review verified all 1,056 application leaves, exact ordered parents, the two Pro blobs above main, and exactly six reviewed #337 changes above signed B9. There is no private CI or private-note leakage. INCOMING_337.json and PREPARED_337.json record exact incoming/combined identities and applicability.

## Qualified behavior

The Group-aware sampler now admits a positive-Feather, non-inverted Rectangle on an unrotated donor photo inside a participating isolated Group. Mask anchor rotation and precision remain excluded. Selected targets still cannot carry a mask. Painted/compound masks and effects retain their prior guard. Hard-mask and flat sampling behavior remain unchanged.

The renderer and its existing bounded accounting supply the image; this change only adjusts sampler admission. There is no renderer, repair storage, shared UI, codec, build, asset or canonical CI change in the feature PR.

Four new mounted workflows cover Clone and Heal with Below and Visible sampling. They:

- Use independent soft-edge relationships and alpha complement checks, with fixed pre-runtime tolerances and an opaque lower fallback.
- Change the actual Feather control from .05 to zero.
- Preserve exact captured repair arrays through the donor change, Undo/Redo and named reopen.
- Explicitly verify same-location Clone replacement refusal with no document/history/frozen-array mutation, then choose a distinct replacement donor at (31.5,15.5).
- Verify the new Clone offset (5,-33), 189-pixel patch and expected source-row mapping; Heal retains its separately verified explicit rearm path.
- Verify final named reopen, decoded PNG, target/history ownership, memory refusals and exact original source bytes.

The hard-mask Visible color oracle retains ideal colors with source-derived quantization bounds (Clone one level, Heal two); it does not use observed output as a golden value. Below hard samples stay exact.

## Scoped Android evidence

[Run 48662957247](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48662957247) completed successfully on attempt 1 of this corrected source, event `push`, exact head `f0e9714800042323337b5a696dc9796e72d87496`. JVM tests, both APK assemblies and signing passed: 72 tasks, 4m52s.

| Tier | Passed | Failures / errors / skips | Raw total seconds | Heap |
| --- | --- | --- | --- | --- |
| API29 | 8/8 | 0 / 0 / 0 | 211.095 | 256m |
| API35 | 8/8 | 0 / 0 / 0 | 287.133 | 192m |

The raw runner and JUnit method unions match exactly. No per-method duration is invented. Both tiers verify source/tree/selectors, actual input APK hashes, fresh installation, package/runner identity, API/heap, ordinary completion and capture/guest proof. API35 additionally has durable terminal bytes exactly `0\n` and launch readiness.

Exact selected methods:

- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherCloneBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherHealBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#featherHealVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskCloneBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskHealBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#leafMaskHealVisible`

The corrected Clone methods now complete all assertions, including same-position refusal, distinct replacement, final persistence and export. Existing hard-mask controls remain in this batch.

## Signed input and archive custody

- App SHA256: `8bc5702705336a028c10a761ac7a2756b93d6b20cad4c32f074dbb3e95bfdc90` (69509568 bytes).
- Test SHA256: `330644647249d56970cc75951f77e35856296983e82f9c414f3961df7b594313` (189358787 bytes).
- Single matching v2 signer certificate SHA256: `47f08fb0acbf65464239e8eba55c6507cad5ba976066963435b7c1ebab35ec72`.

CI apksigner reports verify both APKs. Local proof independently recomputes actual APK hashes and matches those reports and installed-input receipts; it does not rerun apksigner.

| Archive | Artifact ID | Bytes | SHA256 |
| --- | --- | --- | --- |
| inputs | 16464251686 | 211028014 | `ff4341009e7e0340c060cefa27b1ddfa2a031533809448f8e664933f0f7eac62` |
| api29 | 16464921019 | 448821 | `2a8a56a77068140fc81bd9f67be63bb6d81f6512eefabd83a6f109114742b82d` |
| api35 | 16465040777 | 1778460 | `85c2a639524ae5ad40ad94d350eeb76fcbb768f37f778b52698523031a4a0dae` |

All archive byte counts, GitHub digests and CRC checks pass. CONFIG.json, INPUTS.json, RECEIPTS.json and VERIFIER.py preserve the exact proof configuration and results.

## Retained failed attempts and corrections

| Run | Signed source | Result on each API | Diagnosed boundary |
| --- | --- | --- | --- |
| [48655096152](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48655096152) | `c88acf2b8c37dd3969dc298332df50fc61d4f19d` | 4/8 | New workflows stopped at an overly exact hard Visible pixel oracle. Source-derived 8-bit alpha quantization required bounded rounding. |
| [48658806193](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48658806193) | `681db3e15a82bf7013143a75ef40999e0f1f2963` | 6/8 | Both Clone workflows reached named reopen, then timed out because the fixture requested the original donor location. Existing production intentionally refuses that no-op. Both full Heal workflows and all four hard controls passed. |

FAILURE.json, FAILED_CONFIG.json and FAILED_INPUTS.json retain the first attempt. SECOND_FAILURE.json, SECOND_CONFIG.json and SECOND_INPUTS.json retain the second. CORRECTION.json and DISTINCT_DONOR.json record the independent diagnoses, source-only arithmetic, complete binding reviews and bounded fixture corrections.

The production sampler blob is unchanged across all three attempts. These were materially changed test inputs, not unchanged reruns. The final source preserves strict frozen-array, history, persistence, source and memory checks.

## Memory, retained credits and next step

The 32 MiB scratch budget is unchanged, including Feather ARGB, isolated photo and live ancestor Group surfaces. The fixture admits 1,024² × 3 × 4 = 12,582,912 bytes and refuses 1,700² × 3 × 4 = 34,680,000 bytes. The 3 MP source/artboard, 12 MP participants, 65,536 patch and 196,608 document limits remain.

Earlier qualification remains separate:

- #334 hard geometric masks: merge `dbd98f0d9c19123a75ae461d8e9a7cfcd641b6fc`; scoped run 48645894002, 9/9 each API; Standard 48649383312; completed notes `91057332cc9672ff3dc5781568981d2965e93774`.
- #332 rotated-root Visible donor: merge `19f1ec11bc8b05513ccb9a33731c9b85b1616a4b`; scoped run 48637538041, 8/8 each API; Standard 48641964237.
- #328 prior target-effect work: merge `a23f648afd4cd25401c2ac26db7b1c8d678639e5`; scoped run 48460211222, 8/8 each API; Standard 48464272380.

Post the exact READY/current-base pair in #251 and open the two-file feature PR in the available serial Standard slot. Sol owns integration and actual-merge verification. The handset APK hold remains. NEXT.md is a read-only inverted-Feather plan, not an active assignment. This scoped result does not complete the wider P09 capability family or owner acceptance.

Independent receipt verification is recorded in INDEPENDENT.json. It independently parsed raw method sequences and JUnit, checked logcat starts/finishes, verified archive metadata and actual APK/signature linkage, and inspected the API35 durable terminal bytes and launch-readiness records. No additional Android run is required by this result.

## Feature PR and current Standard gate

[PR #338](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/338) contains exactly the two Pro files at the prepared head above. [Standard run 48666069620](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48666069620), attempt 1, event pull_request, is running. Current synthetic commit716826f5c26d0c3307dbc059a3e5458b84ddd7f2 has treec8fa46c59404c94293a057f3b78a6ae7b930ad25 and ordered parents[f08320fc5cecaffa924eba4dfffe068b8910e02c,da60ecee6e1e3371877dd1bdce59df466165b5c9], verified at the object level. Raw checkout proof and completed verify job remain pending. The two standard Android jobs are skipped by this gate; scoped Android credit comes only from the separately verified signed run48662957247.

READY is recorded in #251 comment7603115401; PR/slot notice is comment7603127746. Sol remains sole integrator.
