# P11 sibling Group visibility — completed; Pro paused

Completed 2026-12-11 02:41:42 UTC. This closes the assigned Group-visibility handoff only. The next Pro/GIF assignment is unassigned; Pro ends this turn under the [owner-directed break](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7607601984) and [standing turn rule](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7607871380).

## Integrated revision

[PR #349](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/349) is merged and independently verified on live main:

- Actual merge/main: `bde83ab235b947052661458f1c2b7d7228e092d4`
- Tree: `19203216ef4a7f385e2e4f744ce72c69b346bbd3`
- Ordered parents: `583ef6751e3e0a42a12be91fbb841bd0218cb97b`, then `ae7cf70a96139cbbbd953d9e84b5b6233d00b194`
- Qualified feature head: `ae7cf70a96139cbbbd953d9e84b5b6233d00b194`
- Full tree: 1,056 leaves, exactly six qualified Pro changes beyond actual #348. All path types, modes and blob identities match; all other leaves are unchanged.
- [Sol's exact integration receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7607870211)

Live-main verification time: 2026-12-11 02:39:49 UTC. Sol continues independent Regular/Catalog work; future main can advance after this immutable receipt.

## Delivered behavior

Saved Actions captures a Group's own Show/Hide flag, reviews named editable sibling Groups in another document, and applies it in one undoable content edit. Mixed isolated and Pass through Groups are supported. Every child's own visibility, including an independently hidden locked child, and each unselected sibling remain preserved.

The action codec uses a strict one-step v15 Boolean `setGroupVisibility` record. Existing action versions and the existing ownership, sibling/editability, stale-plan and atomic-refusal guards remain. Native and actual-output composition budgets are checked before Show; no renderer, project-store or memory-limit change was made.

## Tested source and results

Runtime credit remains attached to these original signed inputs:

- Application: `9fdc5e44c94fe8b358a6ecec8a45d76d7453e7d9`
- Application tree: `3dd8846e6188533d958dd9b80f23d3c925daf309`
- Check: `b04cdbcaa9cb711a83371bbbde338ebbd304ac3c`
- [Scoped run 48694818672](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48694818672), attempt 1

| Gate | Result |
|---|---|
| Source pin and selector preflight | PASS |
| JVM and both signed assemblies | PASS; 72 tasks, 6m 5s |
| Android 10 / API29, 256m | 5/5; 0 failures/errors/skips; 73.705 s |
| Android 15 / API35, 192m | 5/5; 0 failures/errors/skips; 82.857 s |
| [Standard 48698218547](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48698218547) | PASS, attempt 1; JVM, assemblies, signatures and app identity |

Standard verified synthetic `ea4a4e067d383590c26cf3ffc6fa19c7f6ee9394` with the same tree and ordered parents as the actual merge. Sol owns its exact raw-checkout/gate evidence; root directly verified the terminal run/head/attempt, synthetic Git binding and actual merged source. Standard's Android jobs were intentionally skipped; Android qualification is supplied by the signed scoped run above.

The five methods are the three new hidden/shown/stale Group workflows and the two existing isolated Group-opacity and shown-photo controls. They exercise mounted controls, named target review, mixed current visibility and Group modes, unchanged child flags/unselected sibling, actual Undo/Redo, named Save/full unmount/remount/Open, independently decoded PNG, original/action/old-project byte custody and retained Apply refusal without partial mutation.

Five new JVM cases cover native/codec/plan and native/output memory boundaries. An invalid-document capture expectation was corrected before dispatch; no failed CI run was discarded.

Root and independent audits verified exact five-method starts/completions/JUnit, fresh user-0 absence and installations, all archive digests, source/selector stamps, actual APK hashes and matching actual signer certificate/public-key bytes. Cryptographic signature validity comes from the CI apksigner reports. API35's durable guest/capture/exit/terminal proofs are zero; its stock-launcher recovery before instrumentation is preserved. Ordinary test logcat has no crash/ANR/failure marker.

- App SHA-256: `4d5404d743df7da0531a73534202c2576e134735d54ac0ce0e339b3165d8ad88`
- Test SHA-256: `32df7b0d2c71b6cd9cea0de7b307e459cb4780d82a5bd53fa8c7a7c9a7af8251`
- Signer certificate SHA-256: `db2efedc167ddb2ef48fa9c954015362f3f65271de2c7d7ed4dc6e2464e3610e`
- Selector CSV SHA-256: `205dd67bceb45161dfb4411a463d7a42c9b0e66a7ae97af504cf0277a5918e82`
- Artifact IDs: inputs `16479720768`; API29 `16479495916`; API35 `16478991251`

CONFIG, INPUTS, RECEIPTS, BUILD, INDEPENDENT_INPUTS, INDEPENDENT_RUNTIME, BINDING, SOURCE_REVIEW, FIXTURE_REVIEW, INTEGRATION, STANDARD and FINAL record exact inputs and proof.

## Retained evidence and limits

Photo visibility #344 retains its original app/check/run `48679677976`; the shown-photo control is rerun here. Group opacity #272 retains original run `48025375243`, including its pre-mount FileProvider fixture failure, and corrected Pass through run `48028564451`; the isolated-Group control is rerun here. The corrected Pass through fixture remains byte-identical. CARRIED.json preserves exact revisions; those counts are not added to the new five-method scope.

Actual #348 was reviewed and matched before preparing the integration head; the original signed source remains identified separately. The bounded incoming R12 TIFF8 applicability review is saved for Sol, with its eventual-merge condition. It is not R12 runtime qualification.

This is not broader P11, workspace, owner/device, recovery or handset closure. Deferred Ellipse work is not activated. The integrated handset APK remains held.

## Turn boundary

Pro helper work is finished. Pro retains no background polling, timer or automation after the closing reply. No next assignment is started. Lance relays the final reply to Astra and later supplies the next working prompt. A repository comment, workflow result, PR merge or scheduler tick does not restart the Pro interval.
