# Hard inverted Image size preflight
Read-only planning under assignment #251/7666255460. A signed qualification remains pending; this document does not claim B implementation.

Base actual #401 7381248c882f029bcf3285661124586c8a1ce610; tree4039fb6c13ae197b089dedd0428226bcd8bf6296. Exact unchanged files: ProImageSize.kt3fdfcdf111a1f0b31573ef03ef2c086ee75d6f08, ProCanvasExtentTest.kt9e5fac1f66f2fe46d2e39f3b9f84d8b0bbe63f70, AndroidProAdvancedTransformTest.ktd07a7d990976408f0d2ba98712fb0825366c3d80. Root must claim these paths before writes, after A disposition. Reviewers p11_model/model, p11_ui/guards, p11_mounted/mounted all found a feasible narrow route, no blocker.

## Production
Permit inverted Feather=0 Rectangle/Ellipse only under the existing single ordinary root-photo predicate. Keep positive hard and both positive/inverse Feather paths unchanged, ownership/composition/precision/placement/budgets intact. Require strict sampled source pixel-count decrease. Both current effective and proposed grids need actual native positive alpha at one of at most four distinct corner whole-photo cells. Compute full-grid projected path once; integer-translate into reusable1×1 destination; clipOutPath and draw opaque1×1 source bitmap into full photo bounds with native flags and direct rounded opacity. Never use FeatherCoverage, DST_IN, assumed complement or opacity saveLayer for this path. Two1×1ARGB bitmaps:8explicit pixel bytes, sequential grids; nested finally cleanup. Keep half-open pointAt and full-cell conservative refusal. Metadata-only opaque-source witness does not inspect arbitrary source alpha.

Menu uses same bounded ceiling-halving metadata fallback as #399, skipping no-decode/no-whole-cell candidates and making at most one additional full admission. Apply stays authoritative. No shared raster/UI change needed.

## Native and guard fixture contracts
Real opaque256²PNG, verified writer/header/read and one source cleanup owner. Actual ProMaskSource.open via renderer loader records decoded sizes. Principal root photo x=.375,y=.5,scale=.75,opacity128/255 and attached centered.5×.5 hard inverted mask: actual250²→125² at256→128. Independent literal Path Rect/Oval→clipOutPath→drawBitmap with direct opacity, compare all alpha plus seam-safe literal RGB and real/native decodedPNG arrays.

Enclosed: centeredscale.5 photo with full-artboard inverse hard shape; actual166²→96² decode but entire native photo removed both grids, refuse. Low byte1 direct paint must be measured; do not inherit Feather's byte1 invisible premise. Rounded-zero.49/255 separate empty/refusal. Fractional: square source on256×4→128×2,scale.5 gives frame(127,1)..(129,3)→(63.5,.5)..(64.5,1.5),decode166²→96², no target wholecell. Put cutout farleft centerX.1,width.1,y.5,height.5,attachaspect64; centered old Feather mask would hide the prior tiny photo and test wrong boundary. Prove actual prior visibility, observe target contribution, then conservative refusal. All other source/owner/graph/precision/ratio/export guards retain original reasons honestly.

Three inherited methods contain explicitly superseded hard-inverse refusals and must be reconciled, keeping separate enclosed refusals:
- featheredRootReductionRequiresNativeCoverageAndARealDecodeReduction
- invertedFeatheredRootReductionRequiresNativeExteriorAndARealDecodeReduction
- imageSizeAvailabilityFindsSourceAwareInverseReductionAtTheCap
One new independent guard: hardInvertedRootReductionRequiresNativeExteriorAndARealDecodeReduction.

## Mounted
One withWork(sourceSize256²), loop both shapes with explicit blank/remount between. Avoid second setContent. New method imageSizeMenuDownsamplesHardInvertedMasksFromA4096Canvas. Authored4096; actual memoryClass budget gives effective oldgrid; observe original/midpoint decodes256² and target128actual125². Existing menu small/larger probes fail, new fallback exposes it. Sparse original global-coordinate native tiles; full128native/oraclealpha/PNG. Literal target:photo[0,16,96,112],mask[32,32,96,96]. Samples(12,64)alpha128both,(64,64)0both,(38,38)0Rect/128Ellipse,(100,64)0outside,(80,100)blue128both.

Reuse real named seed/open readiness and enabled controls. Cancel unchanged; invoke captured old Apply against freshdialog→refuse; liveApply exactlyonehistory; unchanged layers/tree/anchors/source revision/save target. Undo/Redo exact. Save exact≤28charname, blankremount and actual namedreopen; Mask→Invert as separate edit proves editability while Feather0, Undo back. Exportagain exactPNG; all originals/named seed bytes unchanged. Recycle large baseline before small arrays; all fixture/transientbitmaps in finally; source owner deletes once.

Proposed affected check: three inherited guard selectors + new guard + one mounted bothshape method =5/API. Final implementation review decides exact selectors. No automatic oldmounted sweep.
