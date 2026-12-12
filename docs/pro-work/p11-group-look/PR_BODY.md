## Why this change is needed

An isolated Group's portable look includes its own opacity as well as its ordered effects. Saving and replaying them separately can leave a partial result and separate history operations.

## What changes

- Add **Save effects and opacity…** for an eligible isolated Group.
- Store the combined appearance in a strict v16 action using the existing isolated-opacity and ordered-effect step contracts.
- Review the exact selected sibling Groups, then apply opacity and effects together in one edit with one Undo/Redo.
- Preserve masked content, child ownership, original sources, native/configured-output memory budgets, precision, stale-plan protection and older v1–15 action formats.
- Add a mounted workflow through actual action Save, a different named document, atomic replay, Undo/Redo, named reopen and decoded PNG output.
- Correct the existing compatibility fixture to distinguish v14 wrong-step rejection from an actually future version.

## Qualification and preserved failures

Evidence is **seven distinct methods per API across three signed input pairs**, with each result attributed to its original source:

| Run | API29 | API35 |
|---|---|---|
| [49034615108](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49034615108) | Five controls passed; original Group fixture failed | Five controls passed; original Group fixture failed |
| [49035499516](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49035499516) | Wire compatibility1/1 | Wire compatibility1/1 |
| [49036556598](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49036556598) | Corrected Group workflow1/1,30.087s | Corrected Group workflow1/1,42.422s |

The original Group fixture requested saved-entry text before Save. Both assertions were retained and moved to their rendered state. All other assertions and deadlines remain; only that affected method was repeated. Original failures/raw/JUnit and five passing controls remain recorded. No production adjustment was made to address the fixture failure.

The mounted witness distinguishes the Group's own opacity from its child's, effect order, unchanged versus replaced effect IDs, target selection, masks and hidden/unselected content. Decoded PNG includes white/black alpha128, an unchanged opaque blue sibling and transparent protected witnesses. Original source/action bytes and named history are checked.

JVM/build/signing, actual input archive/APK hashes and v2 signer, fresh installation, unique raw starts/completions, JUnit and launcher/capture/guest completion were verified. Installed /data/app bytes were not independently pulled; full APK chunk-digest validation is CI apksigner evidence.

## Exact identities and integration

Corrected signed application: `ef31ea4cbb6d2061dfcbad2a62cef152de712066`, tree `307d6dea4bc4b5b6f45160e6ac2fb211f83dad93`.
Corrected qualification head: `60a0c7441c2eb5eee9271a55f304bf5371779681`.
Final seven blobs and incoming-base applicability are bound in the [READY receipt](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7661665811) and [complete proof checkpoint](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/8b4b53d64249b8f393a973b66cbcd25e9b788c83/docs/pro-work/p11-group-look).

Sol owns the required Standard gate and exact-head integration. Integrated handset APK remains **HELD**.
