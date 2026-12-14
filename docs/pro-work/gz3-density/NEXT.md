# Pro 3 — P11 PSD density interval

Started at actual prompt delivery 2026-12-14 01:08:42 UTC (Astra7684314958); first root clock/read01:09 UTC under Astra [assignment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684226170). Stop new intake by 03:00 UTC December 14, 2026, or earlier hold. Base actual #426: e01cc0ae460d38067212be517e22278573232c97, tree 8d899ddc77bd88de035aeb6a964253474dd285f8.

## Active outcome

[Exact six-path claim](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684331954), [writer refinement](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684360704). Dedicated raster PSD mask density remains editable through the existing native model, native saved work and PSD output. Density stays independent of original mask samples and source color/alpha. Native strokes are baked only into the exported mask samples. Group masks remain outside this expansion.

Inactive clbl=0 and infx=0 receive exact source-only omission notices. Existing active independent clipping, unknown layer records and unsupported feather/vector/relative/inverted/real-mask semantics retain recoverable refusal. Generic native opaque-record transport is still open; this change does not close the P11 family.

## Evidence contract

Use a correctly formed independent density-only 20-byte layer mask: 16 bounds bytes, outside byte, flags 16 or18, parameter byte1, density byte. The existing flags16/parameter00 fixture remains a refusal. Adobe's table has an ambiguous padding description; the independently maintained psd-tools reader/writer confirms that a density-only block with no real-mask channel uses those20bytes. No third-party decoder is added to the app.

- Adobe file structure: https://www.adobe.com/devnet-apps/photoshop/fileformatashtml/ (layer mask / adjustment layer data).
- Independent parser/writer: https://psd-tools.readthedocs.io/en/latest/_modules/psd_tools/psd/layer_and_mask.html (MaskData and MaskParameters).
- Existing native density: ProModel.kt ProPaintedMask.coverageAtDensity; default255 retains legacy constructors and masks.

Compatible focused Android set: new dedicated record/refusal matrix and populated mounted journey; inherited raw/PackBits unknown-mask guard and affected provider retry/export journey. Verify one signed app/test pair, exact selectors, raw start/success/failure/terminal, JUnit and required exits on API29 and35. Preserve original failures before any correction. No physical-device, process-death or whole-app credit from these mounted checks.

## Ownership

Production component: interchange_review, four claimed PSD files only. New fixture: recovery_review, ProPsdDensityTest.kt only. Existing fixture adaptation, final composition, independent evidence and repo decisions: root Pro3. Independent assembled review: actions_review. Helpers have no CI authority. ProWorkspaceScreen.kt/P09 belong to Pro1, GIF to Pro2, shared/canonical files and integration to Sol. No Standard reservation before qualified current-base READY.

## Check tooling

Reuse exact six private script blobs from check82f8cfec58252486085f1b6a09d8957fd915e37a. The private android-test-with-receipts.sh supports --pilot-guest-only used by android-shard-runner.sh; current canonical wrapper has no such entry. Keep scripts/workflow only on the check ref, not in app/PR. Preserve existing35min input and25min per-tier budgets and emulator heaps256m/192m. Root is sole named evidence reader, requests at meaningful milestones/3–5min.

## Previous interval

[Stopped checkpoint](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7682912778), notes09f20f000d513dfb630a94358d537a26bb6753ec. Guidance#418, Cancel#421 and Apply#424 are integrated. Astra closed the original API35 Apply run as cancelled at checkout without method execution; original API29 failure and corrected two-tier proof remain separate.

## Current state

Implementation and fixture preparation in progress. No CI dispatch or pass claimed. At interruption, read this branch and #251, reconcile helper components once, complete assembled preflight before any dispatch. Device/APK, Video, release/publication and unrelated work are held.

## Production and check preparation checkpoint

Root production review: exact four-file component db9965b95e064c537601d7928d2523b5517132c3, tree7655ceb31f89dd9ef0d4eddd84ef0941f847ef8c, sole parent#426. Model fdc65df2949abd20281340d600368545fe6eed30; codec31c141dcf0218421e7eccedfdf216ade15406212; native bridgec61bd83ad058b00f6d3af667b3e3d2f5fdab9db8; editable exportc96a680e1c158eb4faeadbeba827852e404384dd. Folder reader unchanged. Root reviewed density-only0/2/16/18 flags and once-only native density, constructor defaults and per-record loss notes. This is source review, not runtime qualification.

Root existing AndroidProPsdPixelMaskTest adaptation blob0a82c0fdfb81ef502e099c1801480c86e5e203ec retains raw plane255/128/0 with separate density128, preserving the composite alpha oracle. Fixture author is creating ProPsdDensityTest; independent reviewer is inspecting exact production component and will review full assembled candidate before dispatch.

[Exact private runner claim](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684475689). One signed compatible batch, four methods per tier:
- com.greenezone.gzphotoeditor.ProPsdDensityTest#independentDensityRecordsKeepRawPlanesAndRejectUnknownMaskParameters
- com.greenezone.gzphotoeditor.ProPsdDensityTest#populatedPsdImportKeepsDensityEditableThroughHistoryNamedReopenAndOutputs
- com.greenezone.gzphotoeditor.AndroidProPsdPixelMaskTest#externalRawAndPackBitsKeepSeparateStraightChannelsAndRejectUnknownMaskSemantics
- com.greenezone.gzphotoeditor.AndroidProPsdPixelMaskTest#outboundKeepsUnmaskedStraightPixelsAndEditableMaskWithVerifiedProviderRetry

No run or Standard slot yet. Do not dispatch before full source preflight and exact source stamps. Pro3 remains the sole CI evidence owner. Actual app version is verified from source before signing evidence review.

## Assembled source checkpoint (2026-12-14 01:32:48 UTC)

Application branch gpt/gz3-density-app: d7592ab7a3f3ab1bbc9fd4c03f1b7f317238aa6c, tree2685638320d671ad120f8e3304c1091d2751962a, sole parente01cc0ae460d38067212be517e22278573232c97. Exact six claimed leaves. New fixture componentcd7fb0073527bace96c3cb448d9b64391c0065d7, blobcc61273398131756c70cd5ddf3761f8d1148a274; author and root full-source review complete. Final independent assembled review is pending.

Private check object a80d84a8293f75c8675e4369a1a654cdbf4a3b6a, treeb323d215770603318fce7779eb7dbb463c9927ee, immediate parent application, exact seven private .github leaves. Branch gpt/gz3-check-density is NOT published yet, so no run/discovery/status read exists. YAML and exact pins/tiers/budgets pass root preflight. Do not dispatch until final independent clearance and live holds read.

Board/main/open-PR check began01:32:21UTC, reconciled through7684641931 at01:32:18. Actual#426 remains current, no open PR or applicable hold. Carry the six-chat scope update7684516544 and our acknowledgment7684534201: Actions→Pro5, native compatibility→Pro6. Pro4's approved photo-bevel range is coordinated through Pro1 host and Pro6 store; no intersection in our six paths. Root46-path source/build binding list is available for current-base carry; relevant changes must be reviewed before reusing receipts.

First bounded resume: inspect actual app/check refs and final independent reviewer result; publish one exact check only after clearance; record discovery time before first request and keep≥3min default across discovery/status. Root sole reader. Cutoff03:00UTC.

## Accepted run (not yet qualified)

Run 49192633162: https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49192633162, attempt1/push, exact checka80d84a8293f75c8675e4369a1a654cdbf4a3b6a, branchgpt/gz3-check-density, appd7592ab7a3f3ab1bbc9fd4c03f1b7f317238aa6c, application tree2685638320d671ad120f8e3304c1091d2751962a. Published01:34:46–47UTC; sole-root discovery request01:34:52UTC returned queued with exact head/event/branch/attempt/workflow. This clock includes discovery: next default status request no earlier than01:37:52UTC. No Android pass at this checkpoint.

Final independent clearance recorded in PREFLIGHT.md, commit2a6807379453a6afdc3eaa5329729de3b6c44dd9. [Pre-dispatch scope](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684681231), [accepted run/reader](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684685175). Source helpers stopped after their exact handoffs. Interchange helper newly assigned only a bounded source map of the remaining original P11 custody requirement7684688661; no writes, schema reservation or CI. Root remains sole run owner. Intake ends03:00UTC.


## Outbound fixture correction prepared (2026-12-14 01:58:42 UTC)

See current PREFLIGHT.md. Exact corrected appf8447b1793a9a1ca1026d375ffb7eb6e3f082f14/tree6db9564c0b6fa2976bf531651b2dc3f9257007c3 on actual#427; private check6f7195a4f219b05dacf7bff32ed64c979e4d0e67/treebba10c8a0a27249e4efaa832c80dae6147ab1b4d, unpublished pending recorded clearance. Root + independent review source-clear. Original failed run49192633162 retains3/4 per tier, raw/JUnit/verified APK receipts, no aggregate pass; full failure evidence13a403a3. Only outbound method will be retried on both tiers. Pro1 successor's#428 occupies Standard. No READY/PR reservation. Intake cutoff03:00UTC unchanged.

**PRO 3 original P11 disposition / native dependency — for Pro1 successor and Sol.** Astra7684861395 reconciled against actual#427 blueprintP11 and child rows86–89. The original remaining interchange row stays open. Its finite exits are: (1) complete the record-level support/loss disposition for wider color, clipping, masks and effects; (2) safe inert opaque records survive actual native adoption/save/reopen/re-export; (3) independent interpretation/readback supports newly admitted or classified records, including retained essential-content refusals; and (4) the affected lifecycle preserves populated work, history, named target, archives and originals through success, refusal/cancel and recovery. Existing native fidelity, declared ORA/PSD and later clipping/mask receipts keep their exact credit; Actions remains Pro5. There is no mandate to claim universal PSD or to implement arbitrary further density permutations.

The current density input/retry remains separate and frozen at its stated scope. The specific confirmed missing implementation is native opaque custody: ProOraImportPlan.original and PSD resources are not carried into ProDocument/native persistence; direct raw archive roundtrips do not cross that boundary. [Source map](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/d9ad1af2360f67d1a5d64da6f846a86b4bef7859/docs/pro-work/gz3-density/OPAQUE_MAP.md) remains applicable; its former Pro6 reference now means Pro1 successor.

**Bounded dependency request, before any schema or shared write:** Pro1 successor owns the ProModel.kt / ProStore.kt native representation, validation, persistence and lifecycle contract; Sol owns any required NativeWorkCodec.kt / package-identity implications and integration. Please route that contract for the already admitted unreferenced ORA text payload `metadata/external.txt`: bounded identity/size admission, inert treatment, document/reset ownership and invalidation on replacement. Pro3 will own dedicated interchange adapters and their focused lifecycle proof after a supplied contract. This is no path/version reservation or workaround around the native owner, and does not displace P09/P10 current work.

Decisive first outcome: independently authored ORA→real native adoption/named Save→discard import plan and make its external source unavailable→fresh native Open→supported edit→ORA export→independent ZIP bytes plus independent image samples. Pair applicable refusal/cancel/limit cases with populated-state/history/save-target/named/original custody. Existing source fixture is AndroidProOraArchiveTest blob25e71ca0cbe9d2bea826671ed052f6df49a9b7d7. The remaining published support/loss reconciliation belongs in this existing handoff and Sol's applicable canonical carry; no separate documentation-only PR or extra runner.
