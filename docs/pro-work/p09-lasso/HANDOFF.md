# P09 Freehand — final READY handoff

**Status: implementation and signed Android qualification complete; serial integration remains with Sol.** This closes the active Pro work interval. The original Ellipse assignment is already merged as [#356](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/356); Astra's follow-on Freehand assignment is now READY.

## Exact revisions

| Item | Revision |
| --- | --- |
| Tested application | `47bd3fe0c158dc7c653af6fedf64fcd1286a164d` |
| Tested application tree | `3b5e5e9dab8739bcd61cbfbc61202178bd66604e` |
| Check commit | `d4e6aa650973194ce21a68c2f96ed656cfd40df9` |
| Current READY branch | `gpt/pro-lasso-ready` |
| Current READY commit | `0d01cf6c0348ebd32dad49d81db389e59455b892` |
| Current READY tree | `591c7d8646a3fd03c59225b202e72c487b331453` |
| Sole parent / verified main | `d9b69cf08918b2a0ea2f612d5912d50044496cb3` |
| Parent tree | `c83c9cf3bdcb9271bfea1ba3869955840d5c6671` |

The current READY commit contains exactly these qualified changes beyond actual #359:

| Path | Blob |
| --- | --- |
| `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt` | `1d49e18ecdb8396e7458c79fda17dde1e0c08e55` |
| `app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt` | `8d4f90565b4397d25cc0655cb4c8cedbee70278f` |

The full 1,056-leaf tree, sole parent, branch ref and actual #359 ordered parents were independently verified. The current-base proof preserves the original runtime attribution; it does not claim Android execution or identical APKs for the refreshed READY commit.

## Qualification and behavior

[Run 48712496839](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48712496839) passed on the first workflow attempt:

| Tier | Passed / selected | Failures / errors / skips | Runner time | Heap |
| --- | --- | --- | --- | --- |
| Android 10 / API29 | 28 / 28 | 0 / 0 / 0 | 906.774 s | 256m |
| Android 15 / API35 | 28 / 28 | 0 / 0 / 0 | 974.722 s | 192m |

Eight new variants cover normal and inverted Freehand masks, Clone and Heal, and Current and below and Visible. Twenty affected inherited hard-mask, Rectangle and Ellipse methods also pass. The literal asymmetric polygon makes a bounding-box-only sample and a partially covered sloping edge distinguishable. The sampling modes have different expected colors. Mounted checks verify stored donor bytes, donor-mask editing, Undo/Redo, named reopen, explicit Clone resampling, Heal rearming, independently decoded PNG, and unchanged source bytes. Source mutation cancels the active stroke without document/history changes.

The production change is only explicit feathered-Lasso admission. Existing native placement, source/target ownership, precision, rotation restrictions and memory bounds remain. Renderer, storage and allocation behavior are unchanged.

[Immutable signed receipt packet](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/22b89df7ec3f2bbc5ed52803d1fbba61dbd281dd/docs/pro-work/p09-lasso/QUALIFIED.md) contains actual APK hashes, signer proof, source/check binding, raw receipts, JUnit and completion evidence. Both tiers have exactly 28 unique starts and successful completions. API35 has one permitted stock NexusLauncher ANR recovery before instrumentation, followed by stable readiness; each app method ran once. Installed-input linkage is through the audited APK hashes and frozen successful fresh user-0 install protocol, not independently pulled device APKs.

## Incoming changes and next serial step

The Vertical Upright native-basis gap found during this interval is corrected in [#359](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/359), actual merge `d9b69cf08918b2a0ea2f612d5912d50044496cb3`, tree `c83c9cf3bdcb9271bfea1ba3869955840d5c6671`. Ordered parents are `ccfda24888ebaaf37ca017cbe651983ef338744f` and `01198bf232c95e7854d08ee65653f23ecd058d05`. Its neutral and target/donor JVM coverage is distinguished from the retained-record consequence established by unchanged `belongsTo()` source delegation.

[#360](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/360) has the occupied Standard slot. Sol and Astra acknowledged the immediately following eligible slot for this READY in [Sol's queue receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7610324754) and [Astra's operating review](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7610367766). Preserve that occupied gate.

The actual #360 candidate was checked against the already reviewed Focus source: exactly three matching application/test blobs plus two evidence-only additions, with no Pro or build/runner change. Its head is `24cf52b4850514e1d276f53e586a8974762a9811` and tree `8a3c6a3f4f3b64af56ad70f8eec2b29b68c8bc62`. The fully verified prospective tree after applying the two Pro blobs is `eeee8bd55a155810a6cf2d1cf9b00734b20bd3d7`. This is preparation for the actual incoming merge, not a claim it has merged.

Sol's next finite action is to verify actual main and the #360 merge, reconcile all newer #251 comments and open PRs, then use the two qualified blobs and [prepared PR body](PR_BODY.md) for the next serial gate. If #360's actual tree matches the reviewed candidate, the combined source tree is already specified above. Any different incoming inputs or canonical evidence additions need their own delta review. Record the exact refreshed head, Standard checkout/result and actual merge tree/ordered parents through #251.

The subsequent Horizontal Upright guard is a separate Sol claim in [7610367380](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7610367380). It is not part of this Freehand READY. No new Pro assignment or Android rerun is required by this handoff.

## Completed and carried evidence

The original feathered Ellipse assignment is merged and closed: [#356](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/356), main `d0295e99320b021cc6e41916f228c692596462b4`, [run 48704932771](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48704932771), 20/20 on each API with zero failures/errors/skips. Its [immutable completion record](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/9c58b5eeebabc51aa7ce4b2c40f2cf1a121e9d69/docs/pro-work/p09-ellipse/COMPLETED.md) and [#251 receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7609552637) remain authoritative.

[CARRIED.json](CARRIED.json) preserves the qualified Rectangle results, original failure/retry history and earlier completed receipts at their original inputs. Freehand adds its own runtime evidence and reruns the twenty directly affected inherited methods; prior receipts are not relabeled as execution of this revision.

## Interval close

The same interval began at 2026-12-11 02:50:04 UTC, closed new-assignment intake at 04:38 UTC and is ending after the active qualification/READY handoff at 2026-12-11 05:00:50 UTC. All bounded helpers are complete. No monitoring, timers or further work continue after the final ChatGPT reply. A fresh Pro interval requires Lance's relay. The handset APK remains held.
