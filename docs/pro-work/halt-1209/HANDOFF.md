# Pro safe-halt handoff — December 9, 2026

**OWNER SAFE HALT. Engineering is unfinished. Do not resume from CI completion, this file, or a prepared prompt.** Lance's explicit oversight instruction, relayed to the lane, is required.

Snapshot: **December 9, 2026, 6:44:06 a.m. MST / 13:44:06 UTC**. Lance directly requested: “safe halt and checkpoint your work. break time.” The matching [oversight halt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7552974857) freezes Sol/Codex, GPT Pro and Astra. [Codex's halt record](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7552996696) is preserved.

This checkpoint is documentation only on **gpt/pro-halt-1209**, in **docs/pro-work/halt-1209**. It is based on Pro's last fully verified main, #314 `054db56de4faca5194ede3ba088f880453779c85`, tree `ff4a4448cdd5d5b1e7dcf4590824e70d46b63160`. No application, test, shared path or canonical CI file is changed by the checkpoint.

## Halt state and custody

- All Pro helper tasks are completed; no helper is running. No monitoring timer was created.
- All authored application and fixture changes are already committed to GitHub. **There is no uncommitted source or source buffer that must be recovered.**
- The source workspace remains GitHub only. No repository clone, checkout or source mirror exists in the Pro scratch workspace.
- Existing submitted remote jobs may finish independently. No cancellation, retry, new dispatch, PR, merge or delivery is authorized under the halt.
- Main was observed at **#315 `88f6dfbbd80d7a541909b0d93732adf9dbd029ba`**. Codex verified tree `686fb14d787c18acdf70777a323d4c59f8c3fb53`, seven changed blobs and Standard **48312992026** at synthetic `a719168b843228fbc123b9a73f94a3407a120936`. Pro observed that ref during checkpoint intake but did not start another application-diff validation after the stop. Preserve those newer DNG changes.
- The previous **gpt/pro-halt-1208** at `ca44e5de7b8b4e7093eea7a3aa07fc899abc30f0` is untouched. Earlier completed #277, #278, #280, PSD Pass Through, GIF, mask and source receipts stay credited.
- Shared ownership is unchanged: Pro/GIF private paths belong to GPT Pro; Regular, Collage, shared application paths, canonical docs/CI, integration and merges belong to Codex. At most one active Pro helper when engineering is later authorized.

Machine-readable identities and exact selectors are in [STATE.json](STATE.json). Already verified raw receipt records are in [RECEIPTS.json](RECEIPTS.json). Read-only future findings are in [NEXT_AUDIT.md](NEXT_AUDIT.md).

## Completed and merged during this work period

### PR #312 — affine Feather Image Size

[PR #312](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/312) is merged and verified.

| Item | Identity |
| --- | --- |
| Preserved feature branch | gpt/pro-size-soft-affine |
| Final head | `2d18cc4991f336639f63eee16a7114ab2763e3b7` |
| Final head / exact merge tree | `dac0b4b8d81e620e9e98b5323507313fa3af8703` |
| Main merge | `47c63c1179610767e5a1abf8abaef042aa8a78ce` |
| Scoped application | `e8cd18d3bb9e40f724ac1041f3bf3ca3579941a8` |
| Scoped application tree | `a0980c62f1f8b0fa4d8888406c2fa42a862445a3` |
| Scoped check | `43437f88ae176228df6d2b2f796aae2b3009c69b` |
| Scoped check tree | `0df913e74a72bc816f5e1538e8eb9b8f60cbf5ff` |
| Scoped run | [48303348449](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48303348449) |
| Standard | [48306783068](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48306783068) |
| Standard actual synthetic checkout | `0edc808b08b5256120e30980edc0d18da0eecb49` |

Eligible affine Rectangle/Ellipse/Freehand Feather and supported Group owners retain proportional enlargement, editable pose/masks, native Reset, named history and original bytes. Scratch admission includes the two simultaneously live full-size surfaces for the affected Group Feather path; the 32 MiB limit is unchanged.

Independent source review cleared the corrected candidate. **19/19 methods passed each API**: Android 10, 383.080 s; Android 15, 450.388 s. Raw APK/signing, checkout/tree, method identities, starts/completions, zero skips/failures and exits were verified. Standard JVM/build success and its exact source were separately verified. Full merge tree comparison retained all other leaves. The PR body and [READY record](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7551723222) contain the receipts. Do not routinely rerun.

### PR #313 — GIF compressed-frame admission

[PR #313](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/313) is merged and verified.

| Item | Identity |
| --- | --- |
| Preserved feature branch | gpt/gif-lzw-guard |
| Final head | `d0816e108f93f5f5edfc183fe9e3fc30a2f34613` |
| Final head / exact merge tree | `8c7175563bc0fc10dfe8bbea981e855d2ddb8ded` |
| Main merge | `99cdd11e1490c195f62641dc0dc09bcd90a0c7bf` |
| First scoped application | `3c01e691cf87fe158b097e940edd25e4c8a984e0` |
| First application tree | `adb6028399fa77f65948c6ed5a6c40db7e7b05d1` |
| First check | `764e7999ba86b4705f00bcf9f0d2b5fcdedfbd70` |
| First run | [48300020444](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48300020444) |
| Focused corrected application | `5eefa59b6396bb83a490ddc8025d959de8e56616` |
| Focused application tree | `f53514592529093c5829d3cc264f445c0738c375` |
| Focused check / branch | `978ae7a504b108b0c4be64b1009501a1a0dd4cd1` / gpt/check-gif-remember |
| Focused run | [48305176599](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48305176599) |
| Standard | [48308804932](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48308804932) |
| Standard actual synthetic checkout | `6ba154fb7445714b68a5fa2827fdca425503f0b1` |

The bounded LZW scan validates compressed image structure before source adoption, keeps existing source bytes and renderer behavior, and honors cancellation through source intake/Remember callers. The dictionary is 4096 integer lengths (16 KiB); this is not a full-process heap claim. Seven JVM methods and focused Android controls cover valid boundaries, named output and current-owner refusal.

**Preserve the first failure:** API29 was **9/10**, API35 **10/10**. The existing Remember method timed out awaiting its second Export picker after named reopen. Final output/source assertions were not reached. Source review identified a generic command click without mounted/enabled readiness, but the old receipt does not prove whether the command was accepted or where preparation stopped. Do **not** relabel this failure as conclusively fixture-only or infrastructure.

The focused fixture correction uses the existing preview-ready and exact enabled Export command helpers and a sequence-bounded export-event witness. It preserves both 30-second deadlines and source, owner, history, named and exact output assertions. All other 24 test bodies/helpers were byte-exact. The focused method passed **1/1 each API**, 12.312 s / 27.113 s. Reuse the nine matching first-run passes on both APIs plus this focused result. All raw receipt custody was verified. [READY record](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7552023469).

## Active unfinished batch — P04 grouped projected Freehand v140

### Preserved source

| Source | Commit | Tree |
| --- | --- | --- |
| Pro feature gpt/pro-freehand-owners | `f3767cb9ca7ad09f1d7748d88da15380e7efc606` | `a3d2c58aaf9f37a4f7a738933d3548fa169b3858` |
| Separate fixture gpt/pro-freehand-tests | `7c01f533ce1324dbd61f6ce33d58ff7332a150fc` | `897dc9bd4e266b057f821f8faca48c74442c31ac` |
| Codex combined app codex/v140-shared | `5e8fc2b7cd91a71a31409b65aaa8bafc81d21979` | `8f4acdecaf23037dd590db03979f3aa9ab2a5648` |
| Published check gpt/check-freehand-v140 | `9d0d511f888c87f4f3bb7a43e1e1fd1a25dcddda` | `60f31733bc76e8c8f631223c0fcbca5e872f37d9` |

Four owned application/test blobs:

| Path suffix | Blob |
| --- | --- |
| editor/ProLayerPrecision.kt | `e4a7cb7ae9597c719e12837a1dd4dc77cdca1ecf` |
| editor/ProImageSize.kt | `635c8ad492d2f688c06feb9ca186104f3af3432c` |
| editor/ProStore.kt | `aef79bda0d8566a634919d184355fccea9bbc40a` |
| AndroidProAdvancedTransformTest.kt | `85fd552e2341033175b795d332ce732b4d6bed03` |

Codex reserved native **140** in [7551781778](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7551781778). The discriminator is a perspective IMAGE with its own analytic LASSO, at least one Group ancestor, and positive Feather or a masked ancestor. Writer precedence and both decoder fences are explicit: every old version rejects the new discriminator, and v140 requires it. Root and unmasked hard legacy forms retain canonical versions/bytes.

Admission extends anchored LASSO through the existing independently owned one/two-level Isolated hierarchy and Image Size owner restrictions. Clipping, deeper/Pass Through enlargement, linked precision/finishes, unrelated effects/retouch/paint and budget limits stay guarded. No ProRaster change or native field serialization rewrite occurred.

### Source and binding reviews

Independent source review **CLEAR**, no blocker found before compile. The fixture has **124 methods: 110 old test bodies unchanged, 14 added**. Only the two related helpers change beside the additions. Review checked:

- Independent literal hard homography/polygon/color oracle; the soft reference uses literal Android drawing, independent of Pro's geometry/renderer but not the platform rasterizer.
- Eight new Feather and six new hard Reveal/Conceal owner variants.
- Source sample 96²→119², concavity, parent masks, sibling survival and opacity once.
- Native v140/107/109 boundaries, exact old-wire rejection, all source identities and named seed preservation.
- Mounted .05→0→.05 Feather authoring with two real history changes.
- Actual Advanced Transform Reset with enabled rendered-frame Apply; retained mask/anchor/tree and exact Undo pixels.
- Scratch boundaries without boundary-sized allocations: direct hard 2896/2897, nested hard 2048/2049, direct Feather 1847/1848, nested Feather 1557/1558 at the unchanged 32 MiB cap.

Pro independently compared all **1,054 combined-app leaves/modes** to verified #314 plus exactly the four private blobs. All six shared pins match [Codex's combination](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7552587393). Frozen ProOraInterop is `57771506da7690df300c86fec0bd4970f0f807e1`.

The final scope is **20 Pro methods + 2 Codex shared methods = 22 per API**, superseding the earlier proposed 22-private set. The exact list is in STATE.json and wrapper line 100. Six affected Pro controls cover root v109, old direct hard Reveal/Conceal, nested Rectangle and direct Conceal Ellipse. Codex's controls retain ordinary nested precision Bring and explained precision refusal with editable Pro custody.

Independent binding review **CLEAR**: wrapper `d007f384f585d6893e6bf5127149e7db77925b23` differs from the established wrapper only at lines **1,5,12,13,100**. All six frozen runner hashes/modes and RAW provisioner remain exact. The entire check delta is wrapper + six runners; no application file changes. Build/JVM/signing, exact source/APK custody, 256m/192m heaps, starts/completions, zero skips/failures and exit/terminal gates remain intact. [Source review record](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7552718810) · [Dispatch](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7552778105).

### Last run observation — not a runtime verdict

[Run **48313947089**](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48313947089):

| Job | ID | Observed at halt |
| --- | --- | --- |
| inputs | 148338194712 | success |
| API35 exact-repair-precheck | 148342935987 | in progress |
| API29 exact-repair-precheck | 148342936062 | in progress |

The signed-input artifact is **16291720317**, 210,846,433 bytes, GitHub-reported digest **b38cddd914edafee90093a0915bbd4bd84e58d7b2ba6e2959a523a66a6a1cb95**. Its bytes/signers/manifests and the Android results have **not yet been downloaded or independently validated**. The input success is a job observation; do not substitute it for raw custody verification.

No v140 application PR exists. No test pass, integration readiness or merge is claimed. Do not restart this run just because the chat halted.

## Saved verification material

RECEIPTS.json contains already completed raw verification for #312, the #313 original failure/pass scope, and the focused Remember correction, including APK/signature and artifact hashes. Existing PRs/issue records preserve source and Standard receipts.

The receipt-only scratch folders were:
- aff-soft-run48303348449
- gif-codes-run48300020444
- gif-rem-run48305176599
- Earlier aff-fix-run48243420968, gif-head-run48242769793 and gif-fix-run48295526843 remain historical.

Scratch is not required for source recovery. If its ZIPs are gone after a break, retrieve the immutable GitHub artifacts, verify size/hash/CRC, and reuse verified receipts where relevant inputs match. Artifact metadata includes expiration; preserve any actual loss of access as a named evidence gap.

Two saved Python helpers reproduce the completed strict receipt checks:
- [download_receipts.py](download_receipts.py): receives a JSON list of temporary download URL, folder, file, id, size and sha values; verifies exclusive file creation, ZIP integrity and expected hashes. Do not commit temporary signed download URLs.
- [verify_receipts.py](verify_receipts.py): receives a JSON list of specs; verifies exact checkout/tree/selectors, APK/signing custody, heaps, raw/JUnit completion identities and exit proofs. STATE.json includes the pending v140 spec.

These are private checkpoint helpers, not new canonical CI. Keep failure receipts separate; do not overwrite or silently normalize the original API29 Remember failure.

## First actions after explicit resume

1. Read the current AGENTS.md, parallel handoff, this handoff/STATE, and issue #251. Observe the actual oversight resume and lane authority. Check live main and the two existing runs once: Pro **48313947089**, Codex **48313787539**. The latter is Codex's unfinished Catalog DNG/TIFF16 EXIF app `29b23a46bfa17a76942912120850b847770bce37`, tree `8c17cba263db96491e855c50af8078ce43431286`.
2. For v140, collect the final job logs/artifacts from the existing run, verify all raw custody and 22 method outcomes on both APIs. Preserve all failures and matching passes. Diagnose the complete related outcome set before any grouped correction; never retry an unchanged app failure until green.
3. If v140 qualifies, carry exactly its four reviewed blobs forward onto a later verified main, preserving newer Codex work and shared pins. Open the app/test-only PR and send exact receipts to Codex. Codex alone owns Standard/integration/merge; no self-merge.
4. If v140 fails, finish the bounded diagnosis and corrected source review before one focused affected rerun. A source review is not runtime evidence.
5. Continue the unblocked pre-Video queue after the current batch under the existing authority. NEXT_AUDIT.md records the G01 first-frame admission gap and a future P09 intake; neither has been implemented or reserved as an active batch.

### Codex / oversight handoff protocol

This file is a checkpoint, not a resume instruction. Codex is also halted per its linked record. A checkpoint-only read or prepared “continue” prompt must not start development, polling, tests, PRs, merges or delivery. When Lance explicitly resumes in oversight, Astra can relay a continue prompt to this Pro lane naming this immutable handoff, the actual current main, lane status and the existing runs. If Lance uses the earlier Codex-to-Pro relay, Codex should return the concrete continue prompt to Lance and remain within the separately authorized lane state. Do not treat the existence of that draft prompt as an automatic cross-lane restart.

## Gates unchanged

The integrated handset APK remains **held**. Full integrated qualification, physical B2/F03 and provider/RV5, capacity, usability/accessibility and owner acceptance remain open. Four explicit workspace locks precede Video. All-five acceptance precedes final bilingual onboarding. The working app and website precede Play Console; publication remains Lance's decision.
