## Why this change is needed

Clone and Heal already render eligible feathered photo masks through the native compositing path, but stack-sampling admission rejected every soft-masked root photo whenever a Group participated. That prevented an unmasked photo inside an isolated Group from using a separate feathered root donor.

## Result

This PR admits an eligible, unrotated root donor when the repair target is inside an eligible isolated Group. Rectangle, Ellipse and Freehand masks share the existing renderer contract, including normal and inverted polarity. Both **Current and below** and **Visible** are covered. The existing root-target boundary and unsupported rotation/precision placements remain refused.

The application change is limited to `ProCloneStackSample.kt`; the other changed file is `ProMaskedDonorTest.kt`. Rendering, native storage, source handling and memory limits are unchanged.

## Workflow coverage

The new 24-case matrix covers three mask forms, both polarities, Clone/Heal and both sampling modes. Patterned donors distinguish real mask geometry and feather coverage from a rectangle-only result, and distinguish upper-root inclusion in Visible from its exclusion in Current and below. Tests check target and source ownership, below/above-Group placement, frozen repairs after an actual mask edit, Undo/Redo, named reopen, explicit Clone resampling, Heal rearm, decoded PNG pixels and original source bytes. Existing placement, both native Upright axes, opaque-sample, participant/canvas/scratch and source-identity protections are retained.

## Exact qualification

Original application `3aab22b3bca94bc6341951b63a40970cc6dca206`, check `f306d76593885a59656228b36006be26fbb38e66`, [run 49019806116](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49019806116):

- API29: 42 passed and eight new Rectangle fixture failures; zero skipped. The derived JUnit suite error is retained separately from the eight failed methods.
- API35: 50 passed, zero failures/errors/skips.
- The 42 unchanged relevant methods are carried on both tiers: 16 new Ellipse/Freehand workflows plus 26 affected existing controls.

The Rectangle oracle initially compared an Android29 bare `addRect` integer-Region route with the renderer's transformed fractional-Path route. The test-only correction explicitly models those two platform routes. It retains fractional geometry, full-alpha equality and all color thresholds; production rendering is unchanged.

Corrected application `7d9dae90e34034f6c54aaa629f2f441b5694c12c`, tree `a734377a872753c8c02a4238c6b4930fbdceacf4`; check `3f402b4181ca999456079dbb62ce01ff6711bca5`, [run 49024642943](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/49024642943):

- JVM tests, app/test assembly and signing gates passed.
- Eight corrected Rectangle methods passed on API29 and API35, zero failures or skips.
- Source, selector and full-tree binding have independent review.
- [Astra’s completed archive audit](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7659863103) verifies all three ZIPs, exact source/selectors, APK hashes, actual v2 signatures/content digests, raw/JUnit identities, fresh installs and API35 durable completion.

The effective qualified scope is **50 method identities per tier through 42 carried plus eight corrected**. This is not a single all-green 50-method run. The original failures, both signed application/check pairs and historical Rectangle/Ellipse/Freehand evidence remain preserved.

## Current-base preparation and integration

Prepared head `eb9d7a2a2b2f84a25ad7f791d131be628890d073`, tree `b731dde3dde636ef2de2c1a49b4bb0135a0d262b`, sole parent verified #367 main `2863e200841fdf87fe014f4d44b7af239582d4f3`. Root and independent full-tree review confirm exactly the two intended Pro blobs, with every other leaf matching that main. Reviewed intervening shared/Regular changes leave the applicable Pro inputs unchanged. Any later actual base changes remain subject to the same applicability and tree-binding check.

[Evidence checkpoint f1d01b6](https://github.com/MrSkyrimFan/GZ-Mobile-001/tree/f1d01b6c1a788a9f1df90085ff63469d77b51de5/docs/pro-work/p09-root). Coordination is in [#251](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251).

Sol owns the serial Standard gate and merge after slot acknowledgment. The integrated handset APK remains held. This qualifies the bounded P09 workflow; it does not close all P09, physical-device or release gates.
