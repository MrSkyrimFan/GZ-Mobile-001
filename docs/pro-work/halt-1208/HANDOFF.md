# GPT-6 Pro / Codex coordinated halt handoff

**Status: BOTH SYSTEMS HALTED — WORK UNFINISHED.**

Prepared on December 8, 2026 for Lance's explicit stop instruction. This is a durable recovery checkpoint, not a release, lane-complete notice, acceptance claim, or request to continue engineering automatically.

Lance requested: “checkpoint all of your work, and then put it into a handoff in your work folder and then stop and give me a prompt to give to codex.” He confirmed that Codex is already halted and wants Codex to return a continue prompt for this ChatGPT lane after reading the handoff.

That owner stop supersedes the earlier continuous-work direction and the ACTIVE/source-combination notices in issue #251. The latest halt notice is [7516173529](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7516173529). All feature authoring, reviews, test dispatches, integration and monitoring stop after this checkpoint is written and verified. The only halt-time source operation preserved already-prepared draft bytes; no unfinished feature was completed during checkpointing.

## 1. Required two-system handoff

1. Lance sends the accompanying [Codex intake prompt](CODEX_PROMPT.md) to the already-halted Codex conversation.
2. Codex reads this handoff, [STATE.json](STATE.json), the latest relevant entries in [issue #251](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251), and its own saved checkpoint. It reconciles the exact refs with read-only inspection.
3. Codex returns a **copyable continue prompt for GPT-6 Pro**. It must include the handoff commit/path, its own current checkpoint, verified main, lane ownership, pending shared dependency, unfinished P04 issues, and all holds. It must clearly state whether its own lane remains halted. It must not silently start engineering during intake or assume that old requests are active.
4. Lance decides when to relay that continue prompt to ChatGPT. Receipt of the user-relayed continue prompt is the resume signal for this lane. Codex's own engineering requires the owner's corresponding resume direction; neither lane invents permission for the other.

Do not make ChatGPT perform more work before returning the continue prompt. Do not claim the project is finished. Do not convert this pause into an owner acceptance or scope reduction. No temporary transfer of a shared path has been agreed.

## 2. Durable work folder and saved files

The repository remains the source workspace, under the explicit project contract. This new lane work folder is `docs/pro-work/halt-1208/` on `gpt/pro-halt-1208`; it does not replace Codex's canonical ledger or roadmap. No local checkout or local handoff copy was created.

| File | Purpose |
| --- | --- |
| [HANDOFF.md](HANDOFF.md) | Owner halt, exact active work, unresolved issues and resume order. |
| [STATE.json](STATE.json) | Machine-readable commits, trees, blobs, selectors, frozen runners and statuses. |
| [RECEIPTS.md](RECEIPTS.md) | Recent merged results, preserved failures, raw artifact identities and historical links. |
| [PSD_CHECK.yml.txt](PSD_CHECK.yml.txt) | Exact reviewed, unbound P11 scoped workflow draft. It is deliberately outside `.github/workflows` and is not active. |
| [PSD_CHECK.old.txt](PSD_CHECK.old.txt) | Preserved earlier review draft with the installer pipefail finding; do not dispatch this version. |
| [psd-oracle.py](psd-oracle.py) | Exact independent-reader verifier source; not installed or executed. |
| [CODEX_PROMPT.md](CODEX_PROMPT.md) | Intake instructions and the required continue-prompt exchange. |
| [ProOraInterop.shared.kt.txt](ProOraInterop.shared.kt.txt) | Exact received Codex adapter snapshot, retained for custody only; shared ownership is unchanged. |

Application work is separately anchored on its feature branches. The handoff branch changes only this new work folder. No PR is opened for the halt checkpoint, no workflow is dispatched, and `main` is unchanged.

## 3. Exact repository checkpoint

Last verified `main`, observed at 11:56:15 UTC on December 8:

- Commit: [`bcdb179355fac3d54f3b49e6b129cbe02634e117`](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/bcdb179355fac3d54f3b49e6b129cbe02634e117).
- Tree: `82b0edde9c7fabe155275fcf50a97dc5b913dc36`.
- Parents: `103cfd0599cdb8813080ea9a3c2f2e2d462988c5` and `fa87904b0860b7c1847aacb7d651dd791d745422`.
- This is the merged [P09 PR #280](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/280), after Codex's R12 integration.

Read the original [parallel ownership handoff](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/37b663df946cf36c31463470061be7349a7a8580/docs/PARALLEL_HANDOFF.md), applicable repository `AGENTS.md`, and the current ledger on eventual resume. GPT owns Pro/GIF private paths. Codex owns Regular/Collage, shared paths, canonical docs/CI, integration and merging. The user-authorized GitHub-only source workspace remains in force.

Branch creation for this checkpoint cannot start the canonical CI: the exact retained `.github/workflows/android-ci.yml` blob is `82c3788c5248ace8419e2e143f344586e0931b76`, with only `pull_request` to main and explicit `workflow_dispatch`. The checkpoint does neither. No new active workflow file is installed.

## 4. P11: fractional-opacity PSD Pass Through — reviewed source, not run

### Authoritative owned candidate

- Branch: `gpt/pro-psd-pass-alpha`.
- Head: [`dc11fa58a4683d153ec60d20542e40411db177b7`](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/dc11fa58a4683d153ec60d20542e40411db177b7).
- Tree: `0ded2ff0dd4a5cbb755b5c796a6b9e2a25f9db7c`.
- Preserved forward chain: `505a1c9` → `b0e04db` → `b96819d` → `dc11fa5`. Full identities are in STATE.json.
- Exactly five owned changed files relative to original verified main `505a1c932cf2f9106f6f61b38f381f0b4370b80c`; root verified complete recursive trees.

| Owned path, relative to app/src | Exact final blob |
| --- | --- |
| main/java/com/greenezone/gzphotoeditor/editor/ProPsdModel.kt | `ba852e2e078768600ade09653572d966c218bf22` |
| main/java/com/greenezone/gzphotoeditor/editor/ProPsdCodec.kt | `e94a8a6428609e5a9fd54feccf8119cc3278ff32` |
| main/java/com/greenezone/gzphotoeditor/editor/ProPsdNativeBridge.kt | `71a422bac185bfa279a1131346536a4b22eb0a76` |
| androidTest/java/com/greenezone/gzphotoeditor/AndroidProPsdRouteTest.kt | `4225428e08cd8f8d52a8f7b9e7672e2ff418487c` |
| test/java/com/greenezone/gzphotoeditor/editor/ProPsdPassOpacityTest.kt | `482c625052ccd45303b4b1422862dbb6883f07d1` |

**This branch alone is intentionally not a runtime-ready combined candidate.** Its PSD import call needs Codex's new shared overload. It has no PR and no scoped run. Source approval must not be reported as compilation, device, or external-reader success.

### Shared dependency owned by Codex

Codex supplied and retained ownership of `app/src/main/java/com/greenezone/gzphotoeditor/editor/ProOraInterop.kt`, exact reviewed blob **`57771506da7690df300c86fec0bd4970f0f807e1`**. Its offer is in [comment 7514950135](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7514950135); the agreed contract is in [7514754238](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7514754238). GPT has not written this application path. The exact received blob is archived as `ProOraInterop.shared.kt.txt` in this handoff so it remains reachable; this is an unchanged evidence snapshot, not application integration or a shared-file ownership transfer.

The existing `prepareImport(project, checkActive)` continues to mean OpenRaster. The new `prepareImport(project, format, checkActive)` permits the PSD bridge to retain fractional Pass Through semantics. Actual ORA 0.0.4/0.0.5 implicit isolation and ORA 0.0.6 fractional-auto refusal remain unchanged. The format-specific export branch likewise preserves the actual ORA refusal.

The final source-combination request is [7515985980](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7515985980). **It is now suspended by the owner halt.** No combined commit has been received. On an explicit future resume, Codex should combine the five final owned blobs with its one shared blob on current verified main, preserving newer unrelated work. Do not use the superseded model/JVM pair from the earlier b968 candidate.

### Exact feature boundary

Admit standard RGB8 PSD folders with a Normal layer record, `lsct=pass`, no user mask, no group protection/lock, and opacity byte 0–255. Preserve existing unsupported records, clipping, geometry, source, decoded-size, nesting and identity limits. Group-boundary records still require opacity255. No native version, renderer or UI model change was introduced.

Two old tests encoded the explicitly superseded partial-PSD refusal; only those assertions were replaced by positive admission. All unrelated parser controls and the existing full-opacity mounted workflow remain. The new mounted method uses opaque, alpha128 and transparent red backdrops, green Multiply and overlapping blue Normal children. It imports byte128, edits the actual Group opacity to native `.25f` (PSD byte64), checks exact once-per-Group pixels, one history checkpoint/full prior prefix, Undo/Redo, named Save/Open, Cancel, destination sentinel, source bytes, raw folder headers/leaf planes, and white-matted merged-preview RGB with separate alpha.

### Pre-dispatch clipping-budget correction

Review caught one new-input admission gap before any run. `ProPsdDocument.validateClipping` previously counted only isolated ancestors. A fractional Pass Through ancestor also retains a full-canvas backdrop, so it must count in that existing structural budget.

The final model counts an ancestor when `compositing == ISOLATED || opacity != 255`; the enum has only ISOLATED and PASS_THROUGH. It keeps the same recursive 32 MiB limit, cancellation, error attribution, member-mask rule and no-clipping early return. Hidden and zero-opacity folders are counted structurally; a disabled member mask still requires its third plane. Full-opacity unmasked Pass Through adds no plane.

The native renderer already used the same retained-copy predicate for its allocation estimate and allocation and refused excessive scratch before rendering. This correction addresses earlier PSD clipping admission; it does not claim a new general native-capacity preflight for documents without clipping.

The new JVM boundary witness uses a 2048×1024 canvas: 8 MiB per native ARGB plane, 9 MiB actual decoded PSD data. Two clipping planes plus two retained ancestors admit at32 MiB; a third rejects at40 MiB. Full-depth full255, mixed isolated/fractional, hidden/zero, and enabled/disabled member-mask cases are included. Rejections require clipped member ID2 and the specific scratch-budget message. Independent source review approved the final model and witness pair.

### Prepared independent reader gate

The reviewed draft is saved verbatim as PSD_CHECK.yml.txt, Git blob **`ee77e717b5739a052f23aee9421714d442b1bf98`**. It has two intentionally unbound placeholders: `__P11_APP_COMMIT__` and `__P11_APP_TREE__`. The planned `gpt/check-psd-pass-alpha` branch does not exist and must not be created during this halt.

The checker is saved verbatim as psd-oracle.py, blob **`7eb67ac134c8d9d8cb01ff8bc79b59073ef51984`**, 22,699 UTF-8 bytes, SHA256 **`bd2a25b20e64c7427a2c241e03cbc8e88fa57d9b1a698d64847d4404b48f7a60`**. It is byte-identical to the heredoc embedded in the workflow.

The proposed CI-only reader is `psd-tools[composite]==1.27.0`, upstream [commit 1135d3d878aea5f409ff3caa869d5d93c90ee466](https://github.com/psd-tools/psd-tools/tree/1135d3d878aea5f409ff3caa869d5d93c90ee466). The primary source and MIT license were reviewed. The pinned setup-python action is `ece7cb06caefa5fff74198d8649806c4678c61a1`, Python3.13 in an isolated environment. No application dependency is added. The reader has not been installed or executed.

The JVM test has 768 tiny round trips (all256 Group bytes × three backdrop alphas). Only an explicit absolute `GZ_PSD_ORACLE_DIR` emits manifest.json and18 production-writer PSDs: Group bytes0/1/127/128/254/255 × backdrop alpha0/128/255. Their saved composite is deliberately wrong opaque magenta. No corpus files have been generated yet.

The checker validates hashes, exact case inventory, topology, raw independent planes, identifiers, selected leaf40, Group opacity and standard folder records. It proves that the default preview shortcut returns the wrong preview, then reconstructs layers using the low-level compositor and `ignore_preview=True`. Its primary comparison is premultiplied encoded-sRGB float RGBA at fixed atol1e-6/rtol0. PIL output uses the independently declared truncate oracle and fixed one-byte allowance; round-half-up is recorded separately. Undefined transparent RGB is handled explicitly. Do not widen these tolerances after a failure.

Python/package/source/license/checker/manifest/fixture identities and per-case failures/counts are written to a JSON receipt. Imports occur after report initialization. Installer logs/report/freeze/status and JVM/reader evidence are retained on failure. Review found and fixed missing pipefail in the new pip|tee step with explicit `shell: bash`. PSD_CHECK.old.txt preserves that earlier draft and must not be dispatched.

Both Android jobs depend on successful build and external-reader input gates. The template retains exact APK/signature/source checks, API29/256m and API35/192m, durable API35 terminal zero, zero launcher/capture/guest exits, and exact passing method inventory with no skips. The six frozen runners and the five selectors are in STATE.json. The full build template is at `f33990e8069c55fb5ed2c91a84d5995a3ab92ed6`; do not use the later P09 recovery-only wrapper for a new feature build.

### P11 next steps — only after explicit resume

1. Reconcile Codex's actual checkpoint and verify whether a combined app commit has since been supplied; do not assume it exists.
2. Codex supplies the combined app with the five final owned blobs and its exact shared adapter. Verify current-base preservation and all six file identities.
3. Bind the reviewed wrapper to that app and tree. Create a new check commit with the combined app as its sole parent and only the seven expected `.github` changes: wrapper plus six frozen runners. Verify the exact tree and identities before dispatch.
4. Run the one scoped batch: all JVM tests, signed pair,18-case reader gate, then the five exact Android selectors on both APIs. Preserve every failure and correct related issues together. No unchanged app retries until green.
5. Independently verify raw artifacts, byte hashes, signatures, source stamps, heaps, exits, method identities and reader provenance. Only then open a ready PR for Codex. Codex remains the sole integrator.

## 5. P04: hard projected Freehand enlargement — unfinished WIP

### Exact pre-halt drafts

- Branch: `gpt/pro-size-freehand`, newly anchored only to preserve the already-prepared bytes.
- Commit: [`1a26563827c170ef10613121ef0802eda8983a95`](https://github.com/MrSkyrimFan/GZ-Mobile-001/commit/1a26563827c170ef10613121ef0802eda8983a95).
- Tree: `09aef77f56796aaac56aaa28711f17f2177ca7a7`.
- Sole parent: verified main `bcdb179355fac3d54f3b49e6b129cbe02634e117`.
- Only `ProImageSize.kt`, blob `6c06a1fb6d7fc21d88acc579196a91015e08b421` (+5/−1), and `AndroidProAdvancedTransformTest.kt`, blob `b27c7e5a38283d7c6628df89a38534992a81f82f` (+97/−1), changed. Root verified the complete tree delta.

**UNFINISHED, UNREVIEWED, UNCOMPILED, UNTESTED.** No feature PR, check ref or run exists. The subagent stopped immediately and preserved the exact draft; it did not repair known problems during halt checkpointing.

### Intended bounded change

The current P04 child remains open. `ProImageSize.supportsEnlargement` explicitly refuses projected Lasso even when the existing precision guard and hard closed-path renderer support the owned contour. The draft permits hard projected Freehand only with no tree or a matching direct root leaf. Group descendants remain refused. Canvas extent, Feather, reduction, renderer, native schema and shared paths are outside this change.

The proposed mounted selector is `com.greenezone.gzphotoeditor.AndroidProAdvancedTransformTest#imageSizeEnlargesARootProjectedFreehandAndKeepsItsConcaveMask`. Proposed retained controls are `imageSizeEnlargesAProjectedRectangleAndRetainsItsEditableMask` and `imageSizeEnlargesAGroupedProjectedEllipseAndEditableVector` in the same class. These are a proposed future scope, not a dispatched run.

The fixture uses a 256² red/blue source, canvas64²→128², photo x=.375/scale=.75 and perspective(.25,-.125). Its concave authored contour is (.25,.25),(.75,.25),(.75,.75),(.5,.55),(.25,.75). Independently calculated enlarged witnesses are (40,64)=red, (64,48)=blue, (64,84)=transparent inside the concave notch, and (85,34)=transparent outside the projected contour although an unprojected contour would cover it. The planned decode target is178²; named/source/history/Cancel/canvas-only document invariants remain required.

### Known unfinished issues — do these before any review or dispatch

1. **Invalid Rectangle Feather refusal fixture:** it inherits the Lasso selection's default width/height .6. That rectangle extends outside the admitted photo aperture, so its validity assertion is not a legitimate Feather-only control. Correct the fixture while preserving the original refusal and validity intent.
2. **Missing Conceal proof:** `supportsPhotoPerspective` permits inverted hard Lasso, so the root-only exception also admits Conceal. An independent enlargement/output witness for this admitted form was requested but not implemented. Covered red/blue samples should become transparent while the concave notch/projected-outside-contour samples reveal the photo. Do not silently add an arbitrary inversion restriction just to simplify testing.
3. Complete source review of the actual two-file draft after those related fixture corrections. Verify unchanged existing helper branches, real decode sampling, ratio refusal, valid-draft Cancel, one full-prefix history entry, Undo/Redo, exact mask/anchor/pose/IDs, named reopen/output and originals. The source has not been compiled.

Projected analytic Feather is a separate future gap: Image Size currently inherits the advanced-pose zero-feather guard from `ProCanvasExtent.supportsLayers`. Do not relax that shared admission globally while finishing Freehand. Its canvas-versus-image blur semantics and scratch/pixel proof need separate work.

## 6. Completed work retained at this halt

The following recent work is already integrated and should not be restarted. [RECEIPTS.md](RECEIPTS.md) records the evidence and original failures; each PR remains the fuller immutable discussion.

| Work | Integrated source | Evidence status |
| --- | --- | --- |
| [PR277](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/277): painted perspective Image Size | `3cd95e22eda9904b35118423124aa972f8e5570b` | Five scoped methods passed both APIs; standard gate passed; both owned blobs verified at merge. |
| [PR278](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/278): Group Inset Bevel effect masks, native139 | `505a1c932cf2f9106f6f61b38f381f0b4370b80c` | Original five controls retained on both APIs; corrected codec method passed both; standard gate and all eight merged blobs verified. |
| [PR280](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/280): point-filtered donor Groups for Clone/Heal | `bcdb179355fac3d54f3b49e6b129cbe02634e117` | Retained donor control plus corrected mounted workflows qualify both APIs, using preserved-input API35 infrastructure recovery; standard gate and three merged blobs verified. |

Earlier integrated Pro/GIF work remains credited: masked Clone/Heal, editable clipping-base PSD masks, perspective/hard-analytic enlargement, linked/refined Group effect masks, stale preview ownership, Pass Through Saved Actions, and GIF HDR/grade-cache work. The relevant PR/run map is in RECEIPTS.md. Do not reopen a completed child merely because an old row or pasted chat is stale.

## 7. Integrity, limitations and holds

- No force push, reset, branch deletion, source overwrite on main, self-merge, APK delivery or publication occurred. Existing app/check branches and original failed receipts remain.
- All authored current source and check drafts are now represented by repository refs/files. The P04 WIP preserves its faults visibly rather than claiming readiness. The current main was not changed by the halt checkpoint.
- No new P11 or P04 check was dispatched. This statement is lane-specific; the checkpoint does not claim a fresh census of every historical or other-lane GitHub job.
- Native139 is the integrated Group bevel-mask format. Saved Actions library13 is independent. P11/P04 introduce no new native format reservation.
- Reuse a prior pass only when relevant inputs match. New runs require a material change, diagnosed infrastructure failure or an existing required gate. Never weaken limits, invent an app verdict from infrastructure loss, or overwrite a failed artifact.
- The integrated APK remains held. Full exact integration, physical B2/F03 and provider/RV5 evidence, representative capacity, usability/accessibility, owner acceptance and four workspace locks remain open.
- Video remains gated by four explicit workspace locks; final bilingual onboarding follows all-five acceptance; the finished app and website precede Play Console. Publication remains Lance's decision.

## 8. Agent stop state

`recover_geometry`, `recover_masks` and `recover_psd` have ended their work. Geometry's only post-stop task was integrity checkpointing of the exact pre-stop P04 drafts; its final receipt says it is halted. The other two agents were already complete and were explicitly interrupted. Root will stop after verifying this handoff and delivering the Codex intake prompt. No background polling or automation is scheduled.

On the next conversation, start with the user-relayed Codex continue prompt and this handoff. Preserve the exact saved state; do not restart the program from the original handoff or treat this pause as completion.
