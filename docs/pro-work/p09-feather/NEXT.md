# Future P09 plan — inverted Rectangle Feather donor

Read-only source feasibility at application `c88acf2b8c37dd3969dc298332df50fc61d4f19d`. The active normal-Rectangle Feather run is `48655096152`. No inverted-Feather implementation, assignment activation or runtime qualification is claimed here.

## Existing support and bounded change

The [renderer](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/c88acf2b8c37dd3969dc298332df50fc61d4f19d/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProRaster.kt) already clears an inverted Feather bitmap to white and removes blurred coverage with DST_OUT; the photo then uses existing isolation and DST_IN. Inversion adds no surface or ownership mechanism.

A later [sampler](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/c88acf2b8c37dd3969dc298332df50fc61d4f19d/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProCloneStackSample.kt) change can remove only `mask.inverted ||` from the positive-Feather guard. Keep Rectangle-only support, zero photo/anchor rotation, null anchor precision, existing grouped precision refusal, and donor-inside-Group requirement. Target masks, Ellipse/Lasso Feather, root Feather, unsupported treatments, opaque capture and all source/geometry budgets remain separate.

Full scratch stays one Group plus two Feather surfaces: 12,582,912 bytes at 1024²; 34,680,000 bytes at 1700² exceeds 32 MiB. Participant, source/decode and retained-patch limits remain.

## Independent inverted witnesses

Reuse the 64×64 fixture and donor point (31.5,16.5). Let t be normal coverage and m its five-column mean. Inverted Clone Below is 200−150t; Visible is 176−90t. Inverted Heal Below is 120−150t+50m; Visible is 104−90t+30m, using original target mean80 and the independent three-stripe-row 5×5 mean.

| Inverted case | Soft pair sum | Hard columns31/32 |
| --- | --- | --- |
| Clone Below | 250 ±4 | 50, 200 |
| Clone Visible | 262 ±4 | 86, 176 |
| Heal Below | 140 ±8 | 0, 140 |
| Heal Visible | 148 ±8 | 32, 116 |

Soft pairs must be strictly inside the hard endpoints with **left < right**. The normal case has the reverse ordering; sums alone are insufficient. Preserve alpha mirrors29/34,30/33,31/32 over rows14..18 at255±1, with intermediate edge alpha and left<right. DST_OUT from white complements 8-bit coverage; the same downstream rounding bounds apply. These are prospective assertions, not additional runtime receipts.

## Proposed mounted workflow

Start with an inverted Rectangle at Feather.05 so the first repair exercises the new admission. Check original identities, independent pair/PNG mapping, full opaque grayscale donor and exact history. Use the actual enabled, selected Invert mask chip to switch inversion off while keeping positive Feather. Require one owned history entry, unchanged tree and graph retirement.

Keep the entire first donor and repair unchanged through the edit and exact Undo/Redo. Save and reopen before explicit replacement or rearming. From the reopened state, resample Clone at the same donor point or add the disjoint second Heal; the fresh normal pair must have left>right and a changed digest, while the first Heal remains frozen. Repeat exact Undo/Redo, final named reopen, full arrays/decoded PNG and original-byte custody.

The no-fallback opaque-area refusal must move to left interior (8.5,16.5), because an inverted mask reveals the right side. Retain the source-byte refusal.

## Smallest later scope

Four new Clone/Heal × Below/Visible workflows plus the four current feather methods: eight selected methods per tier. The current verifyFeather refusal `donor.copy(mask = mask.copy(inverted = true))` must become an accepted control, explicitly superseding that boundary and rerunning all four affected methods. Other refusals and hard-mask bodies can remain unchanged.

Use the existing [mask action](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/c88acf2b8c37dd3969dc298332df50fc61d4f19d/app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt), [Heal arithmetic](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/c88acf2b8c37dd3969dc298332df50fc61d4f19d/app/src/main/java/com/greenezone/gzphotoeditor/editor/ProSampledHealing.kt) and [current fixture](https://github.com/MrSkyrimFan/GZ-Mobile-001/blob/681db3e15a82bf7013143a75ef40999e0f1f2963/app/src/androidTest/java/com/greenezone/gzphotoeditor/ProMaskedDonorTest.kt). A separate active assignment and first-result qualification still govern this next case.

## Retained oracle correction from the normal-Rectangle run

First normal-Rectangle scope48655096152 failed at an exact hard Visible176 expectation because8-bit alpha composition permits175. The corrected fixture681db3 retains independent ideal colors with hard VisibleClone1-level and VisibleHeal2-level bounds; Below is exact. See CORRECTION.json for the source-derived arithmetic. Do not copy the failed exact176 assumption into a later inverted fixture. Frozen-array, save/reopen and equality-of-stored-repair comparisons remain exact; soft sums/order/alpha bounds remain unchanged. This correction does not activate or qualify the future inverted scope.

## Retained explicit replacement contract

The second normal-Rectangle run48658806193 passed both Heal methods and four hard-mask controls; both Clone methods stopped at same-coordinate replacement. The resample planner deliberately rejects the old donor position. The distinct-donor fixtureb9ae1585 retains and asserts that refusal, then samples31.5,15.5 (one row above the original31.5,16.5), with explicit PNG/donor-row mapping. A future Clone fixture must choose a genuinely distinct donor point; it must not assume same-position refresh is supported. The frozen repair must still be verified through named reopen before explicit replacement.
