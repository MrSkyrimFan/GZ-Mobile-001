# Pro 4 — P10 photo bevel input range

Updated: 2026-12-14 01:33:37 UTC.

## Authority and scope

- Fresh assignment: [7684516544](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684516544).
- Verified delivery: 2026-12-14 01:24:49.654 UTC ([7684553353](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684553353)); intake cutoff 03:15 UTC.
- Base: actual #426 `e01cc0ae460d38067212be517e22278573232c97`, tree `8d899ddc77bd88de035aeb6a964253474dd285f8`.
- [ACTIVE and dependency request](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684586821); [approved owner split](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7684603365).

## Concrete missing behavior

A selected source-owned photo Inset bevel lacks the incoming Brightness/RGB condition already available on point effects and Group bevel. This differs from its already-supported copied refined Color Range mask. The effect predicate, host callback and native store all explicitly reject the photo spatial condition at the starting revision. The existing bounded sampler already uses the preceding ordered straight RGB, multiplies range and independently owned mask/strength, and retains alpha.

The implementation admits photo Inset bevel only; displacement range support remains outside this slice. No renderer rewrite, new panel, new dependencies, shared codec or Actions change is needed. P10 family completion, physical capacity, handset, Video and release remain unclaimed.

## Source custody and owners

- Pro4 core: `gpt/gz4-bevel-core` at `1543f4f59f404f2fa4b374715ee0072bd1dd1197`, tree `f797b60564b18b5bca2e393fe073779130996f40`. Only `ProEffectStack.kt` changes from `122d9ba9f43fc2796efdce37a23681834c0c2a6d` to `8811080c7d5d8af649d319a28eb0ee94487cfb16`.
- Pro1 alone supplies the guarded host component while preserving its pending P09 host. No host edit by Pro4.
- Pro6 alone supplies the reserved native142 store component, preserving earlier wires and strict downgrade refusal. No store edit by Pro4.
- Pro4 helper `p10_gap_review` solely authors `ProBevelRangeTest.kt`; `p10_contract_check` solely authors `ProBevelRangeCodecTest.kt`.
- Independent `p10_review` reads source and final composed input, with no source or CI write authority.
- Pro4 root composes the approved components and alone owns the eventual signed run and retained receipts. No run has been dispatched at this checkpoint.

## Decisive checks being prepared

Existing range controls must apply to the same identified photo bevel, preserve independent paint and the other effect, Cancel without edit, reject stale Apply, recover by fresh Apply, record one Undo, survive Redo and named reopen, and produce independent PNG samples. An Invert-before/bevel-before comparison distinguishes incoming color from original color. A red-channel color fixture distinguishes channel range from luminance. Transparent and partial-alpha controls remain explicit; no whole-image pixel claim follows from sparse probes.

Native142 must be justified by the actual photo bevel/range feature, reject downgrades even alongside a valid141 Group effect mask, preserve independently authored older canonical bytes, and keep separate displacement coexistence without permitting its own range.

## Qualification plan and limits

Private wrapper `gpt/gz4-check-bevel` will reuse six exact script blobs from `82f8cfec58252486085f1b6a09d8957fd915e37a`; only the workflow name, trigger, source/tree pins and affected selectors change. Preserve required JVM/app/test/signing gates and API29/API35 heaps and time limits. Final composed caller/import/fixture review precedes one compatible signed pair. No private runner or notes path enters the feature PR. Sol owns Standard, slot and merge.

GitHub code search returned incomplete results for the narrow version/range queries; negative search results are not evidence of repository-wide absence. The concrete eligibility/host/store refusal is directly inspected.

## Status

Implementation and fixtures in progress; no compilation, Android pass, READY, PR, merge or delivery claim.
