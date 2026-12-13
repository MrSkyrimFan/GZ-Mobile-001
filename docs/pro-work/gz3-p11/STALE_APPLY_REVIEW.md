# Same-open-dialog Saved actions Apply: bounded source review

ACTIVE: #251 comment7682063866. Narrow concern: 7682116206. This is source evidence and a proposed runtime discriminator, not an observed application failure or a confirmed product defect.

## Established protection and existing coverage

Qualified combined Pro source4c8e2069257c741892b452ba74913782eac12da2 retains:
- ProEffectActions.kt4f368861ed73abc6f6d6b3f23f2177923d1a52f7.
- AndroidProEffectActionRouteTest.ktdd6e9f93d58e076f9c0e8525fc6c601d1bf20c63.
- Released Pro host48f17a02949f63099665becbe49cf710bc4c1866, extended only for the separately qualified Cancel correction.
- Combined action dialogde6f3982fa625e97b91caaf5ba60c1dad48f87ff.

Root read host4332–4349: exact operation token, document/history object identity, owner/revision and target context must still match. Host4426–4449 rejects an old dialog owner and reports a changed target. Apply4511–4538 requires the exact displayed plan, then applies and commits synchronously. Current Back/Cancel remain usable before the stale-owner guard, so the stale review can be closed and recaptured.

The planner captures its source document and an unmodifiable copy of targets. apply739–744 rejects a different document object, including an equal-valued copy. It constructs a replacement and returns it only after validation; it does not mutate history or original records.

Existing mounted cases close and reopen the dialog around target changes:
- savedGroupAppearanceReplaysOrderedEffectsAndOpacityAcrossNamedGroups2393–2453.
- savedPhotoVisibilityKeepsStaleAndIncompatibleTargetsUnchanged2943–2978.
- savedGroupVisibilityKeepsStaleAndIncompatibleTargetsUnchanged3284–3335.
- blendAndOpacityReviewRefusesStaleLockedAndIncompatibleTargetsAtomically3691–3744.

They retain a real Apply callback, close, change targets, reopen, invoke the old callback, assert preservation, and use fresh Apply successfully. Their prior named/output/original checks retain their exact existing scope. Root independently read the final case. No runs were reread or repeated.

## Remaining source concern

In the same still-open dialog, switching supported actions or Replace/Append changes ready while keeping the Available branch. Apply at dialog309–313 is not keyed to the plan. Its callback reads ready and sends Apply(ready). If Compose reuses that clickable node, a retained semantics callback can invoke the node's updated app callback and thus send the new plan. The host's exact-plan guard would then see a current plan rather than the old one.

The inspected source establishes this mechanism, not an observed result on the app's pinned binary:
- App Gradlec64530fb080bb243c18581888c97615aa874f3af pins BOM2026.04.01.
- Official Apr22 release announcement associates that BOM with core Compose1.11.
- Official AndroidX release-period source commit6722dc0e917865be9f86009eb9217e3cd4b4a197 (Mar25), Clickable.kt blob74995384eae80b6bc3b889876737e0baee7756d9, stores mutable onClick1633, updates it1717, and the retained semantics closure calls that field1964–1969.
- Current upstream source blobd01dfc6aaa73c62bdf79a1472826df3d230b99f6 has the same indirection via performClick.
- Neither lookup bound the historical blob to the exact published Foundation1.11.0 artifact. No exact runtime reuse or physical-input behavior is claimed.

Primary sources:
https://github.com/androidx/androidx/blob/6722dc0e917865be9f86009eb9217e3cd4b4a197/compose/foundation/foundation/src/commonMain/kotlin/androidx/compose/foundation/Clickable.kt
https://developer.android.com/blog/posts/whats-new-in-the-jetpack-compose-april-26-release
https://developer.android.com/jetpack/androidx/releases/compose-foundation#1.11.0

## Proposed discriminator, not an edit

A single focused mounted method can retain Apply for supported opacity action A, switch to differently valued B without closing, invoke the old callback and check unchanged populated work/history/selection/revisions/named/original bytes. Fresh B Apply must still succeed once.

The same method can retain Replace Apply for a supported effect action, switch to Append without closing, invoke the retired callback and require preservation; fresh Append must succeed with the exact stack and one history change. Existing native helper paths can then prove Undo/Redo, named reopen and independent PNG output.

The existing AndroidProEffectActionRouteTest private harness already supports those routes; a new harness is unnecessary. No fixture, production change or CI has been created. If the app's actual node reuses its handler, binding Apply's composition lifetime to the reviewed plan is the small candidate correction. Its necessity remains to be decided by the concrete runtime condition.

## Handoff

Astra's23:02 rolling sweep currently records this as a source-only question. Keep its status distinct from the confirmed and qualified Cancel defect. Pro1#419 and the Cancel successor remain first. All frozen source/check inputs, limits, ownership and the23:45 cutoff remain intact.
