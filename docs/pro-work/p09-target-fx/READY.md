# READY — child repairs through Group effects

## Current handoff

**Scoped qualification complete.** Current-base Pro head is [`17c0238179f9133f92911d2e50031b2ec2845fc4`](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/17c0238179f9133f92911d2e50031b2ec2845fc4), tree `27553f24384a6e4cd49ead7d0d8576add83c6d48`, on `gpt/pro-target-effects`. Ordered parents are qualified application `08d7177b7bab570bc870558fdc27f578579c6095` and #326 main `bb4d4e4bc982a75ac40f366d1da892989215369c` (tree `de2bb9e20ec16bba83967466902868f83c7de2d7`).

| Gate | Observed result |
| --- | --- |
| Independent source, fixture and check binding | CLEAR |
| Signed scoped JVM/build/signing | PASS, 72/72 executed tasks, 6m11s |
| Android 10 / API29 | PASS, 8/8, 163.807s, 256m heap |
| Android 15 / API35 | PASS, 8/8, 269.366s, 192m heap |
| Downloaded raw and signed artifact verification | PASS, verifier exit 0 |
| Current-base reuse review and complete tree proof | CLEAR through #326; same 3 qualified Pro blobs |
| Required Standard PR gate | NOT STARTED — PR #327 occupies the slot |
| Sol integration / main merge | PENDING — Sol owns the merge |
| Handset APK | HELD |

[READY is posted in #251](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7573758931). This handoff follows [Astra's assignment7573009781](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7573009781) and [ACTIVE7573171464](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7573171464). Pro will post READY with this current-base head, preserve occupied #327 Standard, and take only the next available slot. If main advances first, carry forward the exact authorized incoming work and review relevant inputs before the PR. [Sol's current slot notice](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7573724723).

## User workflow and observable result

A user selects a native-grid child photo inside an otherwise eligible isolated Group whose supported pointwise effects remain enabled. Clone or Heal can sample **Current and below** or **Visible**, apply an editable repair, and retain the authored Group effects. Disabling the parent effect changes the live composition while preserving the complete stored donor. Clone changes that donor only through explicit resample; Heal retains the old repair and captures a fresh donor only when rearmed for a new stroke. Undo/Redo and named Save/Open preserve the repair, effects, target, siblings and original bytes. Four mounted methods cover both tools and both scopes with independent donor and full-output pixel witnesses.

The implementation removes only the target-ancestor membership refusal from Group point-effect eligibility. Every stored spatial or unsupported Group effect remains refused, including disabled and zero-strength instances. Native geometry, source ownership, opaque sampling, unsupported target treatments, Pass Through, clipping, unrelated nested branches and existing source/participant/patch/document/shared-mask/Group-scratch budgets retain their guards. The Group's live effect still processes the repaired child normally.

## Owned paths and exact qualified blobs

Only these three Pro paths differ from current main; all mode `100644`:

| Path | Qualified blob |
| --- | --- |
| `app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProContinuousCloneGestureTest.kt` | `b4c820e351d20755b8d3c3f03e5713755beeacab` |
| `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt` | `f1c8d1a5c5f8bb587db98d99b68447f71408d2ec` |
| `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt` | `f631e5f7a8545364d4ba0b8e227f8b64c4a7d881` |

No shared implementation, canonical document/CI, original asset, Gradle or signing input is part of the feature delta. All 1,056 current-main leaves are retained except the three above. The four prior target-mask methods/helper, existing point-effect Clone case and common harness are byte-identical. The two documented obsolete ancestor-effect refusal assertions now prove supported admission while retaining spatial, ownership, geometry and budget refusals.

## Actual signed run and methods

[Scoped run48460211222](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48460211222), attempt1, passed at `2026-12-10T03:08:16Z`. Actual qualified application is `08d7177b7bab570bc870558fdc27f578579c6095`, tree `7696cdaf73b54db789b22ffca6e112aaaa3b3517`. Check `b83006a5f11eb0a4b3549b81cfb672ef5dc056a2`, tree `377b60377987cdd33e4299392f97fe8a7dc4904c`, has that application as sole parent. Its wrapper changes only the five binding lines from the frozen wrapper and carries the six exact frozen `100644` runners. No CI files enter the feature PR.

- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxCloneBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxCloneVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxHealBelow`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#targetFxHealVisible`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#maskedGroupDonorIsFrozenUntilResampleAndReopens`
- `com.greenezone.gzphotoeditor.ProMaskedDonorTest#pointGroupCloneFreezesMaskedRangeOrderUntilResampleAndReopens`
- `com.greenezone.gzphotoeditor.AndroidProSampledHealGestureTest#pointGroupHealKeepsFrozenPixelsAfterFilterChangeAndReopens`
- `com.greenezone.gzphotoeditor.AndroidProContinuousCloneGestureTest#cloneSamplesBelowAndVisibleStacksAndResamplesTheStoredScopeAfterNamedReopen`

Inputs job `148858378499`; API29 job `148861485740`; API35 job `148861485753`. Both tiers have eight exact raw/JUnit starts and completions, zero failures/errors/skips, and all zero exit proofs. API35's guest terminal also returned zero. No failed attempts or methods exist for this batch.

## Artifact custody

| Artifact | ID | ZIP bytes | SHA-256 |
| --- | ---: | ---: | --- |
| Signed inputs | 16359714443 | 210935030 | `b20c17cf5631f8673e4bbaaeed4aa0ce273b5b29a3676c1f7655231e47eb37fd` |
| API29 receipts | 16359769837 | 455399 | `f2d7af37ed2e798fb76544b4deb13f81f77699d4d29fd12a68eb1a01ca93de3c` |
| API35 receipts | 16361108097 | 1785609 | `58a2f14232c05b6715689a76ccd915e48d48556ed49f7f127308e4995f332fba` |

Application APK: 69,427,648 bytes, SHA-256 `cfb52e709b40a05702ed6cf633f5c93d2550162b7030c200932421dc10c6ff59`. Instrumentation APK: 189,164,175 bytes, SHA-256 `765a6b653641d29c3b652849c0a6cbd892e3984105c077dc20b7cffc4fa41a24`. Matching single v2 signer fingerprint: `f24c18c79791f0c3fa6f64f843a98d47319fa42fd1708c5bce80de909bf65894`.

Root verified the downloaded ZIP lengths, hashes, CRC and unique entries, actual APK hashes, signature reports, application/check/tree/selectors, API/heap/install identities and complete terminal receipts. See [RECEIPTS.json](RECEIPTS.json), [STATE.json](STATE.json) and [REVIEW.md](REVIEW.md). These receipts describe the actual scoped application. The later combined application is not claimed to have identical APK bytes; current-base Standard remains required.

## Reuse, limits and Sol's next action

Independent reviews cover the original candidate and frozen check, all 14 #324 incoming paths and actual PNG decode/export boundaries, then the two #325/#326 instruction leaves and exact final head/parents. The five incoming #327 leaves are also conditionally CLEAR at head `0e221819ed6f84b465d992a0ab25bd8ec389e6a3`, tree `efd1e5266c850ee43869850aaffd29d23c93629c`: the eight ordinary PNG workflows do not enter the added PackBits TIFF branch. This incoming review requires the eventual exact Sol merge and preservation of the three qualified Pro blobs. The changes do not invalidate the eight selected P09 results. Preserve completed G01 #320 (10/10 each, scoped48446956633, Standard48449337087) and masked-target P09 #323 (8/8 each, scoped48453349451, Standard48455876595). The stale #323 READY rows were corrected separately at `6e8ceb64c158451929ceef29b79be02b969d2d3e`, preserving immutable `1fe341a098f9e5047fdbdee4f7466830f14c727f`; no rerun or PR was needed.

After the occupied slot completes, verify live main and the expected Pro head, prepare any authorized newer base, run required Standard, and verify its actual synthetic commit/tree/ordered parents. Sol alone integrates and verifies actual main, both parents, tree and qualified blobs. The next step is an integration gate, not an additional unchanged scoped Android sweep.

Wider P09, full integrated qualification, physical B2/F03/provider/RV5 and capacity/accessibility/usability/owner acceptance remain open. Handset APK held. Four owner locks precede Video; all-five acceptance precedes final bilingual onboarding; the app and website precede Play Console; publication remains Lance's decision.
