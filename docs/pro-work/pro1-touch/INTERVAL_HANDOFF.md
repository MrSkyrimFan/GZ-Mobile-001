# Pro 1 interval handoff — qualified and submitted as #422

## Status and authority

Task: Astra/Lance assignment [7681587543](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7681587543). This interval is still active only for actual merge verification and the final stopped handoff. New source engineering and all own CI monitoring are finished. Do not call this a stopped checkpoint yet. Intake closes at **00:15 UTC on December 14, 2026**, or earlier completion/owner stop. After the final stopped handoff, no autonomous restart.

The first priority is complete: saved-selection parent **#419 is integrated** and both successor lanes are unblocked. The independent physical-opacity method has **passed once on Android 10/API29 and Android 15/API35**, with complete signed, raw/JUnit, exit and actual geometry proof. [READY7682507995](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7682507995) is posted. Physical PR **#422 is open** in Sol's exact slot7682727032, following the actual #421 integration. Sol owns Standard and merge. The submission receipt is7682739016.

## Completed saved-selection parent

Only the already-claimed failed method in AndroidProSavedSelectionGestureTest.kt was corrected this interval. It now follows the actual production contract: Recall installs an active transient selection, so Export refuses visibly before opening a picker or writing. The refusal preserves the full document/session, saved channel/history, named record, original and output sentinel. Actual Discard clears only active shapes. Saved-channel/history custody remains exact, and a subsequent real PNG export independently decodes to all-blue64×64. Save/Replace no-op handling, Undo/Redo and cold named reopen/Recall remain covered.

| Identity | Exact value |
| --- | --- |
| Qualified application | 3efef2e9e1887f37faa573dd9723df8c468f18c0 |
| Application tree | 9d6680641e43f55015cc7a1476311fd0ce004d71 |
| Qualified fixture blob | c6573736baa0754872845fb6cfffb056a0958686 |
| Private check | 58a9b888ffd7c058171ad8d369740db585f85ee0 |
| Check tree | 6008e9aa2106292c24379a7232a8532e1e8d1571 |
| Signed run | 49173068120 attempt1 |
| Submission #419 | d6de157a83d8b949afa30809c912e554674f6ef8 |
| Actual merge | 015e1fe683c142be16ac9788f2be04218680800f |
| Actual merge tree | a9d9f07c13ce03a7a2429f473d024e88573acf67 |

Actual ordered parents are#418891761e18422cc9bad9c9b09fb2cf7a35ca7b8b3 then submissiond6de157a. Root independently matched commit, tree, parents and all29 qualified leaves. Sol's Standard/merge receipt is7682227723; root did not read Sol CI. Own submission followed exact slot7682044004 and final live checks. Full proof, individual artifact hashes and current-base review are in [../pro1-select/READY.md](../pro1-select/READY.md), STATE.json and its three receipt files.

The cumulative parent scope is **30 distinct passing methods per tier**, credited to each input:25 original passes +4 affected passes +1 final saved-selection pass. The two failed aggregates stay failed. The successful opacity control in that parent used SetProgress; it does not establish physical touch.

## Qualified physical opacity

Source claim7681815171, failure7682057469, diagnosis/renewed exact claim7682205798, corrected preflight7682254533. The only feature-file addition is:
`app/src/androidTest/java/com/greenezone/gzphotoeditor/ProOpacityTouchTest.kt`
with exact blob **5e67a5a794c27bbca293929350b1403acf2f215d**.

| Identity | Exact value |
| --- | --- |
| Qualified application | ac3d9bbf8966453c7305261527293291e929cbff |
| Application tree | 221b4b88a772f245a32f353b89fb43811c80141a |
| Source ref | gpt/pro-opacity-touch-r2 |
| Private check | 01805d601eb7a9f9317f1b3e559a3a8541d28233 |
| Check tree | 92a6aa254d10e78f0dcc00b1f5d3b9c1098420c6 |
| Private check ref | gpt/check-pro-touch-r2 |
| Run | 49176623075 attempt1 SUCCESS |
| Required input job | 151279504276; BUILD SUCCESSFUL5m24s |
| Android jobs | API29:151281936060; API35:151281936014 |

One exact selector per tier:
`com.greenezone.gzphotoeditor.ProOpacityTouchTest#measuredPhysicalOpacityDragCommitsOnlyItsSelectedLayerOnce`.

Both tiers directly measured inner x36–1044, semantics x8–1072, density2.75/440dpi. Interior DOWNx288 and distinct held movex540 produced progress0.4779338 (48%) with canonical opacity0/history0 and the entire document/session unchanged. The bounded, declared in-window endpointx1071 then committed exact opacity1 and one history entry. Selected layer, owner, work identity, source revision and sibling stayed protected. Actual Transform, physical Undo and Redo reached and asserted their exact states. All five15s waits, history and resource limits remain. This adds a regression fixture; it changes no production code.

| Receipt | Artifact | SHA256 |
| --- | ---: | --- |
| Signed input pair |16702702069|6b9573d4ad31977af993e0388d8d3a52e169cc883de87da6ccd99f653d2cac0d|
| API29, 1/1, 6.9s, heap256m |16702318465|9c7f37ae056c9967b6e14576f46c39cb612f2261e7cf81c07263aea899d4c912|
| API35, 1/1, 8.406s, heap192m |16702826807|da72c69b3f9205ce0f8ad8e201029cc8ef54f8e8fc68221361dfb708dd68b0ae|

Each tier has exactly one raw start/success; JUnit1test/0failure/0error/0skip. Own APK-v2 signatures, protected-content digests, binary package identities, each receipt's signer/key/input binding, published ZIP hashes/size/CRC and clean installations are independently verified. Required launcher/capture/guest/runner exits are0. API35 separate dispatch and durable terminal are0, and the capture witnesses are0. Full critical raw/JUnit/exit and geometry log witnesses are in **RETRY_API29.json / RETRY_API35.json**; signed proof and required build log are **RETRY_INPUT_PROOF.json / RETRY_INPUTS_LOG.txt**.

App APK SHA256: bde53f06c3567f2d84adc8047821202ebde892e8aa82ea345879c1f392a08542.
Test APK SHA256: abb7c9f9428fdc75e3eac82337e620818aa211afbef95e39aa79596c531b3767.
Own certificate: e48c29cf9fb06a93909aa2245c019e2232064331d882465de64f131fcfb62e7f.
Own public key: f6448fbc9893161633d618439233312d6ce36b47701c933939baf84b267329ba.
Do not substitute a prior run's signer.

## Failures retained without relabeling

| Run | Exact disposition per Android tier |
| --- | --- |
|49166508959|Original Android-test compilation failure; no Android method ran. Invalid explicit assertDoesNotExist import.|
|49167632756|25 passes and5 failures; includes the original immediate physical endpoint tap.|
|49170225349|4 affected passes and1 saved-selection failure. SetProgress opacity pass is scoped separately.|
|49173068120|Final affected saved-selection method1/1; completes30 parent method identities.|
|49174306101|First measured physical method failed once at the held intermediate15s wait. Endpoint/commit/recovery were unreached.|
|49176623075|Corrected measured physical method1/1 on its own new signed input.|

Failed physical app84e0c868dd8a9dc8e001da73196ec3ebb7838029/tree d86718fb2145b4ecf6c5262a98c56386dcf537cb; check718d09225a165d787d70d0bb9020e4930d467962/tree f58aece3820b9851886beb33d76c40b84d66a0c1. Source/check refs **gpt/pro-opacity-touch / gpt/check-pro-touch** remain unchanged. Full failure proofs remain in original INPUT_PROOF.json/API29_RECEIPTS.json/API35_RECEIPTS.json and immutable notesd75518c353d6f9b9dc8e9dda8f2910b7f0c55be9.

The failure was a fixture geometry error: DOWNx9 was inside expanded semantics but outside the now directly measured input beginningx36. Root's preflight wrongly treated unclipped semantics as pointer contents. The correction measured the actual inner layout; it did not weaken assertions or budgets. The original standalone endpoint tap has no recorded geometry/state and remains unqualified. Unrun first draft1c82eb7f5b4d6c6fbd4c75209e10e98ee6f884d3 is also preserved.

## Current base, submission and next safe action

Root independently verified actual#421 **cb5c4c84407251349a07f36a32e5996ed453908e**, tree **58208df8c86c4b230505f19cedba9dc6ba8ece34**, ordered parents#420c00c627e5858f4aa050293aadeea2c8366cf4b12 thenPro3head0e41f8940b2152186979a857394576c5aa0b7f28. All three qualified Cancel leaves matched; Sol receipt7682653919 retained without a CI read. AGENTS66bab1ff/PARALLELdd030b92 unchanged.

**Own PR#422**: branch **gpt/pro-touch-421**, head **1991a5baa51eed290f6d4c83bbff4fe2ce6bf0fd**, tree **357f21f86813b983f04f700bf5347cd772ee2094**, sole parent actual#421. Exactly one added physical test, qualified blob5e67a5a794c27bbca293929350b1403acf2f215d. The new Pro3 host53240fc1238b0d021373993a247faeb196657aa1 and dialogde6f3982fa625e97b91caaf5ba60c1dad48f87ff are preserved. No production/shared/canonical or private runner/evidence file enters the PR.

Sol acknowledged exact slot7682727032. Final complete new board/main/openPR/head/commit checks began23:37:42UTC, overlapping the previous34:33 read and all earlier holds. The queue was empty, actualbase and immutablehead/tree/parent matched, and no applicablehold was found. Created23:38:33UTC; canonical readback confirms non-draft,1commit/1file(+260/−0) and exactbody. Submissionreceipt7682739016; refreshedREADY7682704810 retains fullproof7682507995.

Current-base applicability is source-reviewed, not runtime on main. The tested physical inputs match through#419; reached Header/DockChip/history behavior is unchanged. #420's four GIF-only changes are not entered. Independent and rootreview matched#421's exact actual Cancel delta: only Saved-actions event/dialog/Back branches change; the fixture never opens that dialog. Opacity staging/finish/owner/Transform and directUndoRedo are unchanged. Carrying the test preserves successorhosts. No rerun was justified solely by these disjointchanges.

Preserve previous#420 preparation **gpt/pro-touch-ready /25709f98da43feef4eb1f84bec5d2c18fad68614 /tree6014ec4a6afc12d34c69c0d7c6c55db37c432d3c**. Parent source/check/submissionrefs **gpt/pro-ux-sweep**, **gpt/check-pro-select**, **gpt/pro-sweep-418** remain intact. All failed and qualified physical refs remain as listed above. Private notes remain **gpt/pro-p03-notes**.

**Next safe action:** Sol completes its owned Standard and actual merge. Pro1 reads only the #251 merge receipt and actual main/git metadata, matches commit/tree/orderedparents and this one qualifiedtest, then updates this handoff/state with the actualintegration or boundedpendingaction, closes coordination and ends the chat. Do not read Sol's CI or mutate the occupiedPR. If ownerstop/cutoff arrives first, finish the stoppedhandoff with #422pending and Sol asowner. No autonomousrestart after the finalreply.

## Ownership, limits and held work

ProWorkspaceScreen belongs toPro3's successor; GifMakerScreen and GifExportRecovery belong toPro2. #417 was preserved. Sol alone owns Standard, canonical/shared files and all merges. Lance retains acceptance. Physical evidence covers the measured captured drag in the mounted emulator fixture; it does not claim standalone right-edge taps, a physical handset, OEM/assistive-technology behavior or new named/output proof. Parent PNG/named/original evidence remains separately exact.

**P09 remains parked** under7680138861. Preserve app06322c5b47d133b8a4fae1a0ec9de4202d9b221c/tree7a8d90813991b7c4a30eaeba0f30062b5785cb5e, branchgpt/pro-heal-revise; check589877adbdfadf077a7d516d03886e7d9777f083/treee1757d9e631a34c2881f86ba0ca4015991eb07ac, branchgpt/check-heal-revise; failed run49161502175/inputjob151231242254. Its cause/log remain deliberately unread; no retry, merge or APK credit. Fresh Lance authorization through Astra and explicit release are required before inspecting that failed boundary and rebinding against successor host ownership. The earlier stopped handoff7681546600 retains all detached components, recovery checks and older programme receipts.

Handset APK, Video and publication remain held. No delivery artifact is offered.

## Monitoring and durable state

Root alone read each own run. Saved-selection watch closed22:45:26; first physical failure watch closed22:57:55; corrected physical watch **closed23:19:49**, last CI request **23:19:12UTC**. No CI reads remain necessary. All source helpers are completed/stopped, and no shell process or download remains. Only bounded #251 coordination for actual merge verification and final handoff is active. Durable notes branch is **gpt/pro-p03-notes**. At final completion/cutoff, update this document and RETRY_STATE.json with exact PR/merge or pending action, final board/time and stopped status, post the stopped receipt, end the user turn and do not restart autonomously.
