# Separate physical opacity qualification plan

Claim #251 comment7681815171, assignment7681587543 item2. This test does not replace the qualified SetProgress fixture, claim an explanation for the original immediate-tap timeout, or change production. The parent selection-export gate proceeds independently.

## Source trace

ProBlendPanel is in ProPhotoshopPanels.kt blob42323e25139d4641b1be06e76cb606334d7c633f. Stock Slider stages through onOpacity into guarded changeLayer(sliding=true), then finishSlider commits through finishLayerEdit. Released host48f17a02949f63099665becbe49cf710bc4c1866 checks selected layer, current document, work/content revision and active slider/deck ownership. The held draft drives displayed Slider progress without publishing the canonical document or history. Zero opacity is admitted.

The original fixture on c8727974 clicked Offset(width-1,center.y) from clipped injection geometry and timed out at the conjunction opacity==1/history+1. No recorded bounds/value/history establishes the cause. The successful follow-up on3d107083 is SetProgress evidence only. The prior physical Group midpoint fixture admits0.45..0.55 and is neither exact endpoint nor this layer route.

Primary upstream AndroidX sources reviewed by p04_scope establish clipped InjectionScope dimensions and boundsInRoot-origin input mapping; SemanticsNode.positionInRoot/size provide full layout bounds; a pointer can continue across performTouchInput calls. These upstream blobs are not a binary mapping of the app's2026.04.01 BOM: InjectionScope35282f7051d326f500cd8146224b26c5826666ec, MultiModalInjectionScope5ce5e7981ee421e4bd792ac83ef68d4c81ec5b48, TouchInjectionScope72492f074b3542cdcc0474d892aa64f226160e04, Actions5bdfc8d3f816e6e695f765a68dfc1a511c242058 and Material3Slider12771a12107e12d128972de6e8f8dab8b714bd73. Runtime measurement is decisive.

## Decisive method

com.greenezone.gzphotoeditor.ProOpacityTouchTest#measuredPhysicalOpacityDragCommitsOnlyItsSelectedLayerOnce

Mount the same valid two-shape zero-opacity document, follow actual Transform guidance into Layer properties, scroll and settle. Require measured full/clipped bounds agreement within1pixel and read progress0 in range0..1. Root points are full-left+1/full-center/full-right-1 at full centerY, each inside visiblebounds; convert by subtracting clipped.topLeft. No fixed screen coordinate or overshoot.

Use one pointer: down at the measured low end, move to middle, hold. Read progress semantics only and require a strict intermediate value. Complete canonical Snapshot(document,session), sibling and geometry remain exact. Continue that pointer to the measured endpoint and release; require opacity1f and exactlyonehistory checkpoint. Assert exact expected document, complete prior undo prefix, clear redo, selected owner/work identity, source/content revisions. Transform admission, actual Undo and Redo, exact history and sibling remain guarded.

Preserve15-second waits. Log full/clipped bounds, actual root/local coordinates, progress/range/description, model opacity/rawBits, selected layer/work/owner/revisions/history at measured, held, released and complete phases. On any failure preserve these diagnostics with the original exception, cancel only an outstanding pointer and unmount. No fallback action or hidden retry.

## Evidence boundary

Root application84e0c868dd8a9dc8e001da73196ec3ebb7838029, treed86718fb2145b4ecf6c5262a98c56386dcf537cb, sole new223-line test blobfd8c030ed06aa508a1d148a2e6a5046e44f3ac36, parent3efef2e9e1887f37faa573dd9723df8c468f18c0. Full readback and one-file diff match. No production, shared/canonical, released host, accessible fixture or private runner change. Independent preflight cleared the final corrected candidate; no signed/runtime credit is assigned before its own receipts. If justified, one new selector per API29/API35 using the unchanged required build and own signed receipt verification. A pass qualifies this measured physical drag only; the prior immediate tap remains separately preserved.

## Preflight correction and accepted check

Original unrun draft1c82eb7f5b4d6c6fbd4c75209e10e98ee6f884d3 is preserved. Independent review found that the pointer flag cleared inside the queued second touch block. The corrected84e0c868 moves that one assignment after successful injection returns, retaining cleanup if flushing the queued release fails. No physical run preceded this correction and no other source byte changed. Exact final test blobfd8c030ed06aa508a1d148a2e6a5046e44f3ac36 was read back; all imports/calls, geometry, ownership, wait budgets and assertions cleared independent review.

Check718d09225a165d787d70d0bb9020e4930d467962, treef58aece3820b9851886beb33d76c40b84d66a0c1, has corrected app84e0c868 as its immediate parent and exactly seven private runner leaves. Preflight7681913909 and acceptance7681927215 record the single-selector scope, unchanged gates and exact push. Run49174306101 attempt1 is owned solely by root. Current run/evidence state is in STATE.json. The parent submission remains independent and priority.


## Preserved failed physical pair and diagnosis (2026-12-13 23:03 UTC)

Run49174306101 failed one selected method on each API. The input build/JVM succeeded; exact APK-v2 content, package, signer and tier custody bindings independently verified. Each tier has one raw start and one status-2 failure; JUnit1test/1failure/1 aggregate conversion error, no skip. The 15-second held-intermediate wait at test line154 failed with progress0/modelopacity0/Undo0/Redo0. Endpoint, canonical held assertion, commit and Transform/history recovery were not reached. Full failures remain in API29_RECEIPTS.json/API35_RECEIPTS.json; no replay has occurred. Failure-before-retry issue receipt7682057469. Watch closed22:57:55 UTC.

The source-backed explanation is a fixture geometry mistake. ProBlendPanel has 13dp horizontal content padding. AndroidX Material3 expands semantics horizontally by10dp while its press/drag listener sits on inner contents. Own jobs report440dpi=2.75. Rounded padding36px minus expansion28px gives the recorded semantics left8px and width1064px exactly. DOWNx9 is therefore outside the inferred inner content startingx36. A later move to the center does not establish a DOWN hit path. Full/clipped semantics equality was an insufficient preflight check; root owns that miss. This is not a recorded callback trace or a claim that the old immediate tap has been qualified.

Primary source independently read through connector: androidx/androidx@32813ea6aac5d5ea510bf691283a10506767fb16, AccessibilityUtil.kt blob8153f4a666702351e9664bb1ad213c35c8967ef1, Slider.kt blob12771a12107e12d128972de6e8f8dab8b714bd73; LayoutInfo.coordinates is public and returns contents after modifiers, LayoutNode.coordinates returns innerCoordinator. No production defect established. Proposed bounded correction measures inner coordinates directly rather than subtracting a hardcoded10dp, begins at its quarter-width, retains a distinct held center, then drags to the same declared in-window right endpoint. Keep every existing canonical/owner/sibling/history/Transform recovery assertion and15s wait. Parent#419 and released hosts remain frozen.

Actual density job lines:
[
  {
    "api": 29,
    "lines": [
      "2026-12-13T22:50:23.1683498Z INFO         | Setting display: 0 configuration to: 1080x2220, dpi: 440x440 "
    ]
  },
  {
    "api": 35,
    "lines": [
      "2026-12-13T22:50:11.3063484Z INFO         | Setting display: 0 configuration to: 1080x2220, dpi: 440x440 "
    ]
  }
]
