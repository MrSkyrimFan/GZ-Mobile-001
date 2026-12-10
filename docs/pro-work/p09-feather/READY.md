# P09 Rectangle Feather donor — bounded rounding correction

Status: **CHANGED_INPUT_SCOPED_CI_RUNNING**. [Run48658806193](https://github.com/MrSkyrimFan/GZ-Mobile-001/actions/runs/48658806193), firstattempt, exactchecke7b13. Source/tree and selector preflight passed; JVM/build/signing and Android results pending. First run48655096152 is retained as failed4/8 on both APIs. Its four inherited hard-mask methods passed; its four new methods stopped after real Feather0 at an exact real-valued pixel expectation. New source is not yet compiled or runtime-qualified.

## Reviewable changed input

Application `681db3e15a82bf7013143a75ef40999e0f1f2963`, tree `72917981c98f6d47ed9ffde30e4239b5c563431b`, on verified #336 main `a60a1d514a9caf6f8e3b57e0c06af6dca12d38c4`. Feature branch `gpt/pro-feather-donor` has exactly the sampler and fixture changes against main. The only difference from prepared383ff7a2 is test blob `f96a566d7c325f9ebc28d5a9667f6d0ce17dcff1`; production sampler remains `a22b839c6d49fa72acb750d44d3875b59a9ea819`.

Prepared check `e7b13bc40a08f22cf4abaa2aca3a609a0ee6f9f7`, tree `ea06b599dcfed916c8c34534c5ba249a4c911aeb`, sole parent current application. The check branch `gpt/check-feather-rounding` was created only after root and independent binding reviews cleared. Its wrapper differs firstcheck0fb only in name/branch/app/tree lines1,5,12,13. Eight method selectors and six frozen runner scripts are unchanged. Root verified complete1056-leaf application and1062-leaf check trees. Independent source and exact check binding reviews CLEAR.

## Diagnosed assertion and bounded correction

Paint alpha is round(.4×255)=102. Skia's documented8-bit opaque bitmap interpolation uses weights103 and153 with an8-bit shift. At overlay140 over200 this yields175, while the ideal formula yields176; bases50/100 yield86/116. This source-derived quantization explains the observed one-level mismatch without changing the expected colors to observed output. [Primary implementation](https://skia.googlesource.com/skia.git/+/d2b9e48baf1697760afc1dc8ea3ad40110b8cacc/src/core/SkColorData.h).

Only four fixture hunks change. Hard live Visible edge uses the existing one-level gray check. Stored hard Below remains exact(0); hard VisibleClone allows1. Heal subtracts a25pixel mean: one-level pixel error plus one-level average error bounds the result by2; integer rounding/clamping preserves that integral bound. Entire fresh hard donor arrays receive the same bound. Original ideal colors, independent soft sums/order/alpha, opaque/source refusals, memory admission, full frozen arrays, Undo/Redo, named reopen and decoded PNG replay are unchanged. CORRECTION.json records the exact derivation and identities.

## Retained failure and completed work

FAILURE.json and INPUTS.json retain firstscope48655096152 with appc88/check0fb, build/signingPASS, both installed signed APKs exact, raw/JUnit8executed4failed, raw archive digest/CRC, freshguest/API/heap proof and API35 terminal0. The frozen named-reopen and explicit resample/rearm tail did not execute past the failed oracle and is not credited.

#334 hard masks are merged and verified atdbd98f0d with scope48645894002(9/9 perAPI), Standard48649383312. #332 rotated-root and #328 prior receipts remain credited separately. Sol owns shared paths, Standard and sole integration. Handset APK held. Future invertedFeather plan in NEXT.md remains inactive.
