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

Root application1c82eb7f5b4d6c6fbd4c75209e10e98ee6f884d3, treeef975f2497a85c254ff679f735e9cb8c3a4ac442, sole new223-line test blob8aedab2982785f0c34f2019445a7dca6d9519773, parent3efef2e9e1887f37faa573dd9723df8c468f18c0. Full readback and one-file diff match. No production, shared/canonical, released host, accessible fixture or private runner change. Independent preflight is pending; no signed/runtime credit yet. If justified, one new selector per API29/API35 using the unchanged required build and own signed receipt verification. A pass qualifies this measured physical drag only; the prior immediate tap remains separately preserved.
