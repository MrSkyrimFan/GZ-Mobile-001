# P11 photo visibility — qualified and integrated

PR [#344](https://github.com/MrSkyrimFan/GZ-Mobile-001/pull/344) is merged and independently verified against its prepared tree. This completes the assigned reusable photo visibility slice; the broader P11 family remains open.

## Result

A user can save either Shown or Hidden from a photo through Saved Actions, then review and apply it to selected editable sibling photos in another Pro document. The review names actual targets and transitions. A changed selection creates one history step; a no-op creates none.

The implementation uses the existing native visibility command, preserves lock/owner/stale-target checks and checks native/export composition admission. Its strict version14 Boolean action record carries no source identity, pixels or geometry. Older action records and native project storage remain intact.

## Exact integration

| Identity | Revision |
| --- | --- |
| Verified live main / actual merge | `c53227a61d2606c68c63025bde6ecdfa87e0206b` |
| Actual merge / prepared tree | `df3425cb177e6c91b30dba6eb8f1236e4953b4e6` |
| First parent / base | `d07a918d8f7435becd8a333aa8fe65392b046403` |
| Second parent / PR head | `21d7a0ad78a1c9f08042958aa135ac5b5cc97ff7` |
| Standard synthetic checkout | `3eb1826fb2361f47cc9539e16322720be6ce1656` |
| Actual signed scoped app | `9c3d8f0e497b6ba5b4fde1c34a850922d346c487` |
| Signed app tree | `f04d6f1af6415dcdfb80ff5b6bffa4e95e3319d3` |
| Scoped check | `202fc767131f4e0cb38866bdb598694024eeb1e0` |

The complete untruncated 1,056-leaf prepared tree was reviewed by root and the independent helper. The actual merge has that exact tree and ordered parents, retaining exactly six qualified Pro changes over #343. Incoming #342 Draw and #343 Panorama changes were reviewed; their actual merges matched and left the scoped Pro inputs applicable. Runtime attribution stays with its actual signed app.

## Verification

[Signed scope48679677976](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48679677976), first attempt: JVM, both assemblies and signing PASS; **5/5 API29 and5/5 API35**, zero failures/errors/skips.

The three new mounted methods cover Hidden onto two visible sibling photos, Shown onto a mixed selection and stale/incompatible target refusal. Existing photo Blend and Appearance methods are the two affected controls. They verify actual review, one Undo, no-op, Undo/Redo, fresh-composition named reopen, decoded PNG, original source bytes and older action custody. JVM checks cover Boolean values, flat/single and tree ownership, locks, stale plans and native/export scratch admission.

Root and independent runtime audits verified real archive/APK hashes, paired v2 signer, installed input identities, exact raw/JUnit inventory, fresh installs and API35 durable completion. [Immutable READY and complete receipts](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/bdec9048454cb1832204fc201700df6d386c635e/docs/pro-work/p11-photo-vis/READY.md).

[Standard48683270285](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48683270285), attempt1: JVM, both assemblies and v2 signing PASS;72tasks,6m22s. Raw git checkout matches the synthetic revision above. Its Android jobs were not requested; device credit is the separate signed scope. See STANDARD.json and FINAL.json.

## Limits and carried evidence

Rendered fixtures are64×64. Large native/export scratch checks are metadata-only; named reopen is a fresh composition, not a new process. No physical-handset or whole-family completion is claimed. APK delivery remains held.

Earlier #328, #332, #334, #338 and #341 repair receipts remain separately credited, including retained failures and affected-only corrections. This P11 change does not replace their actual signed provenance.

## Next authorized work

[Astra's queued G01 assignment](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7605578015): cancel ordinary-video timestamp indexing after it starts, preserve the edited GIF and originals, release reader ownership, and open a second source. Verify then-current main and claim exact GIF-owned paths before editing. Reuse applicable #320 evidence; Sol retains serial integration.
