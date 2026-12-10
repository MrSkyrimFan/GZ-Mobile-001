# Inverted Rectangle Feather donor design

Assignment: #251 comment7603248020. Evidence-reuse direction: comment7603236919. ACTIVE before edits:7603468762. Starting actual #338 main322f8a8713dee3d7a3a4e9198c5cf94edd927d2f. Before signing, prepared on actual #339 maindd24998aac1896dfe90863c7aab6973956d19ef9; reviewed Draw source affects Regular-only state and its standalone phases.

## Bounded implementation

Remove only `mask.inverted ||` from the grouped positive-Feather guard. Rectangle-only, zero participant/anchor rotation, null precision, participating Group placement, selected-target masks, painted/compound/effect/local-tone guards, opaque capture and existing resource limits remain. ProRaster already supplies inverted coverage with a white mask and DST_OUT; no renderer/storage/schema/build change.

The positive fixture only moves its inversion-refusal control into admission and updates its comment. All other inherited bodies reconstruct byte-for-byte. Four isolated inverted methods add one new helper. Required batch is these four plus the four affected positive methods; carry unchanged hard-mask controls from #338 run48662957247 and retain #334/#332/#328 at their original sources.

## Independent witnesses fixed before runtime

64×64 native canvas, 64×32 donor at y=.25, left Rectangle Feather.05. Known donor stripe gray200 on rows15–17, gray100 elsewhere; fallback50 on stripe and200 elsewhere; original target80 below row32; upper Visible gray140 at opacity.4.

At native columns31/32, initial inverted coverage must rise left-to-right. After the real Invert action it must fall. Both pixels must be inside hard endpoints. Clone pair sums: Below250±4, Visible262±4; Heal: Below140±8, Visible148±8. Alpha mirror29/34,30/33,31/32 on rows14–18 sums255±1; inverted/normal alpha complements are checked over29–40 and14–18. Anchored/unanchored alpha stays exact.

An additional mode witness uses native38,row16 (row15 for fresh Clone). From donor-only alpha a=A/255, independently derive Below B=F+(D−F)a and Visible V=.6B+56. For Heal use roundClamp(80 + C − mean5×5(C)) from the complete independent alpha neighborhood. No stack-rendered RGB is an oracle.

Fixed Clone3 bound accounts for one 8-bit color level each at masked premultiplication, opaque fallback composition and translucent overlay. Heal center and mean propagation gives6; final rounding/clamping cannot enlarge the integral bound. Require the Below/Visible predicted integer intervals to be disjoint (>6 Clone, >12 Heal) before checking the selected result. These bounds do not alter the tighter original edge-pair constraints.

Native38 maps to PNG33,48 for the first repair and Clone replacement, and PNG51,56 for the second Heal, safely inside stroke cores. The original edge pairs map to PNG26/27,48 and44/45,56.

## Mounted sequence and exact preservation

Start inverted with Feather.05. Check admission matrix, full participant/source identity, no-fallback opacity refusal at8.5,16.5 and source-byte-change refusal. Capture first repair at donor31.5,16.5. Verify independent witnesses, opaque grayscale stored array, target support and exact Undo/Redo.

Select donor through Layers, open Mask, verify actual Feather.05, require the displayed enabled selected Invert chip and physically click it. Require unselected chip and unchanged Feather.05, exactly one owned history entry, unchanged tree and retired graph. Preserve the complete first record, full donor array and lower target PNG through edit, Undo/Redo and named reopen before any explicit donor action.

Clone explicitly verifies same-point refusal/no mutation, then uses31.5,15.5. Offset changes(5,-32)→(5,-33); retained patch remains189 pixels. Heal rearms31.5,16.5 and adds the disjoint second stroke while preserving the first operation/array. Fresh donors must have normal edge direction, independent selected-mode witness and changed digest. Retain final exact Undo/Redo, named reopen, full arrays/PNG, original bytes and ownership.

## Limits and source review

Scratch cap32MiB is unchanged. One Group plus two Feather surfaces gives12,582,912 bytes at1024² and34,680,000 at1700², which is refused. Source/artboard3MP, participants12MP, retained patch65,536 and document196,608 remain.

Root and bounded independent helper cleared the complete two-file source. Compiled/runtime qualification is pending. The saved old NEXT.md same-point sentence is superseded by the qualified distinct-point correction and this design.
