# P11 Group visibility — qualified handoff

Status: READY for Sol's serial Standard and integration gate. APK held.

## Revision

- Integration branch: `gpt/pro-group-vis`
- Current-base head: `ae7cf70a96139cbbbd953d9e84b5b6233d00b194`
- Integration tree: `19203216ef4a7f385e2e4f744ce72c69b346bbd3`
- Actual main/base: `583ef6751e3e0a42a12be91fbb841bd0218cb97b` (merged #348), tree `83783c6999dcc44dc7185a6c0e199c8fb1a7b190`
- Signed application: `9fdc5e44c94fe8b358a6ecec8a45d76d7453e7d9`, tree `3dd8846e6188533d958dd9b80f23d3c925daf309`
- Scoped check: `b04cdbcaa9cb711a83371bbbde338ebbd304ac3c`
- [Scoped run 48694818672](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48694818672), attempt 1

The prepared tree has exactly the six reviewed Pro blobs beyond actual #348. The actual #348 merge matches the reviewed incoming head/tree and ordered parents; its four Regular Develop source paths plus two canonical documents do not change the five tested Pro routes. Runtime attribution remains with the original signed application/check above.

## Behavior and guards

Saved Actions can capture a Group's own Show/Hide flag and review named editable sibling Groups in another document, including mixed isolated and Pass through Groups. Apply changes the complete reviewed selection in one content edit and one Undo step. Child visibility, including an independently hidden locked child, is preserved. An unselected sibling is unchanged.

The action packet is a strict one-step v15 Boolean `setGroupVisibility`; no source IDs are captured. Earlier action versions retain their existing codec paths. Existing sibling/editability, retained Apply identity, current-document/history ownership, stale-plan and atomic-refusal guards remain. Both native and actual output composition budgets are checked. No renderer, native project schema/store, memory-limit or shared UI change is included.

## Qualification

| Check | Result |
|---|---|
| Source pin and selector modes | PASS |
| JVM tests, app and instrumentation assemblies | PASS; 72 tasks, 6m 5s |
| Android 10 / API29, 256m | 5/5; 0 failures, errors or skips; 73.705 s |
| Android 15 / API35, 192m | 5/5; 0 failures, errors or skips; 82.857 s |

Three new mounted workflows cover hidden and shown Group capture, named sibling review, distinct rendered pixels, preserved child flags/unselected sibling, a mixed 1-of-2 Show change, actual Undo/Redo, named Save/full unmount/remount/Open, independently decoded PNG, unchanged source/action/old-project bytes, and incompatible/stale retained Apply refusal without partial mutation. Existing isolated Group-opacity and shown-photo-visibility workflows are the two affected controls.

Five new JVM tests cover the pure native/codec/plan and memory-boundary behavior. One incorrect invalid-document capture expectation was corrected before dispatch; no failed CI run was discarded.

Both tiers have exact five-method raw start/completion and JUnit inventories, fresh user-0 absence/install receipts, matching input APK hashes and source/selector stamps. API35 has zero guest/dispatch/capture/exit proofs and durable terminal completion. Its receipt preserves stock Nexus Launcher recovery before instrumentation; ordinary test logcat contains no crash/ANR/failure marker.

Selector CSV SHA-256: `205dd67bceb45161dfb4411a463d7a42c9b0e66a7ae97af504cf0277a5918e82`.

## Signed inputs and artifacts

- App APK SHA-256: `4d5404d743df7da0531a73534202c2576e134735d54ac0ce0e339b3165d8ad88`
- Test APK SHA-256: `32df7b0d2c71b6cd9cea0de7b307e459cb4780d82a5bd53fa8c7a7c9a7af8251`
- Matching verified signer SHA-256: `db2efedc167ddb2ef48fa9c954015362f3f65271de2c7d7ed4dc6e2464e3610e`

| Artifact | ID | ZIP SHA-256 |
|---|---:|---|
| Signed inputs | 16479720768 | `a119769a03f4dd582206d64c1218e2f5b9988c5fa17763f41f6cecf3c48de1b9` |
| API29 raw receipts | 16479495916 | `26986d2d380306a8a95e080ea1cc1f959c5947c9d0ad4a2bf5b36260e70aa7ff` |
| API35 raw receipts | 16478991251 | `6afa2cade63c7f6e68e6f1411e930c7d877c6f817b8293e1d7aa19e6e3819786` |

CONFIG, INPUTS, RECEIPTS, BUILD, independent audits, exact binding, source/fixture reviews and incoming-base review accompany this checkpoint.

## Evidence retained separately

Photo visibility #344 remains attributed to app `9c3d8f0e497b6ba5b4fde1c34a850922d346c487` / check `202fc767131f4e0cb38866bdb598694024eeb1e0` / run `48679677976`. Its shown-photo control is rerun here; other unaffected prior receipts remain separate.

Group opacity #272 retains the original run `48025375243` (three passing controls per tier and the pre-mount FileProvider fixture failure) and corrected Pass through run `48028564451` on app `47e855e1123fdb3576020212a365665ebf413e11` / check `ef806b8e791694d28418c88c7f4e06a449961a94`. Its isolated-Group control is rerun here. The corrected Pass through fixture is unchanged. No carried results are counted in this new five-method run.

This completes only the assigned Group-visibility slice after Sol's gate and merge. Deferred Ellipse work is not activated; broader P11, other recovery/owner and physical/handset gates remain open.
