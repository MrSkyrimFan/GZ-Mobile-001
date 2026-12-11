# P11 reusable photo visibility

## Authority and exact source

[Astra assignment 7604533136](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7604533136); [ACTIVE 7604831530](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7604831530). Start main `f38bd3dafd07e5d5acc4c7908f99b8de6c26881b`, tree `1e015b879f4b6e22952acd04d4b81931bdd90123`. #341 completed at notes `931db0ec2dd806f3633d57735f6fdddf4691d53f` before activation. AGENTS `b260c7a5e2311e9e2724d578a3e42995edde9498`; parallel handoff `139a225d062b72be36f7a9fe7889fd3cc89bf177`.

Application `9c3d8f0e497b6ba5b4fde1c34a850922d346c487`, tree `f04d6f1af6415dcdfb80ff5b6bffa4e95e3319d3`, branch `gpt/pro-photo-vis`. Exactly four Pro-private production files plus existing owned JVM and Android test files. SOURCE.json records every changed blob. No renderer, Pro project schema, native tree command, shared UI, build or storage changes. Feature PR excludes check infrastructure and these private notes.

## Behavior

A native photo's own visibility can be saved from Effect stack → Saved actions → Save photo visibility. The source can be Shown or Hidden. Action v14 holds one strict Boolean setPhotoVisibility step, with no source ID, locator, geometry or pixels. Existing encoders and record handlers retain versions1–13; new saves do not rewrite older records and unknown records remain preserved.

Replay reviews each actual selected photo and its Shown/Hidden transition. It requires exact native-photo membership, existing source metadata, editable leaves and ancestors, sibling ownership and Replace mode. All reviewed IDs feed the existing native multi-selection visibility command, including already-correct members. A guarded leaf-copy fallback handles flat/single selections without adding IDs or a hierarchy. Only selected visible fields change. Resulting native and configured export composition budgets are checked, so Show cannot silently awaken an over-budget graph. Existing ownership and exact displayed-plan checks precede one commit; no-op Apply stays disabled.

## Combined interaction preflight

Root and the bounded helper independently traced the new gestures against the existing passing photo Blend and Appearance workflows. Hidden capture is reachable because Effects/Saved actions depend on editability, not visibility. The capture object is added to the existing exact-identity StartSave allowlist. Actual capture buttons, name field, Save, selection entries, review and Apply use their current enabled/selected semantics and existing readiness/scroll helpers. No idle-chip Selected=false assertion is introduced. The retained Apply callback carries its old owner and plan; a new dialog owner refuses it before application.

The new 64×64 rendered fixtures use opaque independent colors: backdrop RGB(32,64,96), left(224,40,24), right(16,200,72). The source is yellow, so no source pixel may be substituted. The photos are24×24 at centers(16,32)/(48,32); interior output samples and(32,10)/four corners distinguish both photos from the untouched backdrop. Hidden changes two visible photos; Shown changes only the hidden member of a two-photo selection. Each checks review, exact whole document, source revision, one Undo entry, no-op, Undo/Redo, fresh composition remount and named reopen, actual PNG export and independent decoded samples, original named target and all source bytes.

A third mounted case retains an old Apply click across an incompatible Shape selection and a different valid selection, checking no mutation until the current Apply executes. Strict malformed records reject string/numeric/null/missing/extra Boolean fields, wrong step/sequence and unsupported versions. v1/v5/future-v15 file bytes remain exact. Five added JVM methods cover both Boolean captures, independent targets, existing effects/clipping/unselected identity, mixed/no-op/stale, flat/single, missing/non-photo/unbound/locked/cross-parent/Append refusals and Show budgets.

Budget evidence is **metadata accounting**, not large-image rendering or peak memory: a partial Pass-through parent plus photo Feather requires3 surfaces;1024²×3×4=12,582,912 bytes is admitted,1700²×3×4=34,680,000 is refused against33,554,432. Native and configured export checks are separate.

## Targeted batch and carried controls

Five Android methods, identical on API29/35, are in SELECTORS.txt: three new visibility routes plus existing photo Blend and photo Appearance routes, which exercise the affected photo capture/review surface and old v9/v10 records. All inherited Android method/helper bodies are byte-identical; new methods are appended only. Normal JVM/build/signing gates remain.

Unchanged effect-only/Append, isolated and Pass-through Group-opacity records remain credited to their own canonical evidence, including [P11 blocked/Append47699971756](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47699971756), [isolated opacity47004738527](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/47004738527) and [Pass-through Group replay48031828418](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48031828418). Their pattern handlers and review branches are unchanged; Group capture supplies no photo visibility object. This is evidence reuse, not a claim they ran in this five-method batch. Existing JVM controls still run through the required build gate.

Repair/mask receipts remain distinct: #341 inverted48673554936 (4methods perAPI) and positive48670534872 (4passing methods perAPI in its retained failed batch), #33848662957247, #33448645894002, #33248637538041 and #32848460211222. This candidate changes only Saved Actions paths inside the workspace; renderer, repair capture/storage, native save and those fixtures are unchanged. Original failures retain their recorded status. No broad rerun of unaffected methods is planned.

## Qualification and integration

Check `202fc767131f4e0cb38866bdb598694024eeb1e0`, tree `935b167bdd30ca4e5720fa4a8e625b06d070ed25`, sole parent application `9c3d8f0e497b6ba5b4fde1c34a850922d346c487`. Only the established wrapper's name, branch, app/tree pins and selector line change; all six runner blobs are reused. Exact source, raw receipts, actual APK bytes/signatures, fresh installation and API35 durable terminal will be verified before READY. Root and independent binding review precede dispatch.

No runtime pass is claimed by this design checkpoint. Pro opens the READY PR after current-base review, preserves Sol's occupied Standard slot, and Sol verifies Standard plus actual merge tree/parents. Handset APK remains held. P11's broader action/interchange family and physical device gates remain separate. Provisional Ellipse-mask work is deferred.
