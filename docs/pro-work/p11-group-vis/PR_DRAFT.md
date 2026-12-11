## Why

Groups support their own Show/Hide state, but Saved Actions could not capture that state and replay it across named sibling Groups in another document.

## Change

Add a Boolean Group-visibility action with mounted Save/review/Apply controls. Review names each eligible sibling and its visibility transition. Apply handles isolated and Pass through Groups, preserves every child's own flag and unselected siblings, and commits one undoable content edit.

The dedicated action codec writes one strict v15 `setGroupVisibility` step. Existing action versions retain their prior paths. Current selection ownership, sibling/editability checks, retained Apply identity, history tokens and stale-plan refusal remain in effect. Both native and actual output composition budgets are checked before applying Show.

This PR has exactly six Pro paths: four production files, the JVM action tests and the mounted Android action fixture.

## Qualification

- [Signed scoped run 48694818672](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48694818672), attempt 1: JVM tests, app/test assemblies and signing passed.
- Android 10 / API29, 256m: **5/5**, zero failures, errors or skips.
- Android 15 / API35, 192m: **5/5**, zero failures, errors or skips.
- Three new workflows cover hidden/shown Group capture, named sibling review, mixed current flags and Group modes, child visibility/unselected sibling preservation, actual Undo/Redo, named Save/full remount/Open, decoded PNG, source/action/old-project byte custody, and incompatible/stale retained Apply refusal.
- The existing isolated Group-opacity and shown-photo-visibility routes are the two affected controls.
- Five added JVM cases cover codec/native/plan guards and native/output memory boundaries.
- Independent raw start/completion and JUnit inventories, fresh user-0 installation, APK pair hashes, actual signer certificate/public-key bytes, and API35 durable guest completion are verified. The receipt retains stock Nexus Launcher recovery before instrumentation.

## Exact source and integration

| Revision | SHA |
|---|---|
| PR head | `ae7cf70a96139cbbbd953d9e84b5b6233d00b194` |
| PR tree | `19203216ef4a7f385e2e4f744ce72c69b346bbd3` |
| Actual #348 base | `583ef6751e3e0a42a12be91fbb841bd0218cb97b` |
| Signed application | `9fdc5e44c94fe8b358a6ecec8a45d76d7453e7d9` |
| Signed application tree | `3dd8846e6188533d958dd9b80f23d3c925daf309` |
| Scoped check | `b04cdbcaa9cb711a83371bbbde338ebbd304ac3c` |

The exact #348 incoming tree and ordered parents match the reviewed source. Its four Regular Develop source paths and two canonical documents leave the five tested Pro routes unchanged. Root and independent full-tree checks confirm the prepared head is actual #348 plus exactly the six qualified Pro blobs. The runtime results remain attributed to the signed application/check above.

[Complete immutable evidence](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/e32b5fd0ead8b4fcef3f71d74e6cd1e6bf115643/docs/pro-work/p11-group-vis/READY.md) · [All receipt/review files](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/e32b5fd0ead8b4fcef3f71d74e6cd1e6bf115643/docs/pro-work/p11-group-vis) · [READY in #251](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7607489482)

## Limits and carried evidence

This qualifies the assigned Group-visibility slice. #344 photo-visibility and #272 Group-opacity receipts remain separately attributed, including the original pre-mount FileProvider fixture failure and corrected Pass through result. The current run's count is five methods per tier.

No renderer/store/shared-path or memory-limit change is included. Deferred Ellipse work and broader P11/physical/recovery/owner gates remain open. APK held.

Sol owns the serial Standard gate and merge. Standard status and actual merge receipt will be appended when complete.
