# Source support and preflight review

Two independent source investigations agreed on the bounded root/root Rectangle route. The current refusal was retained in #368 commit eb9d7a2a2b2f84a25ad7f791d131be628890d073; its existing test constructs a valid/renderable root donor/root target graph and intentionally refuses sampling. Prior P09 renderer notes faad1ef94a44c8663bff7832fe4d0eebca60ff14 retain that scope distinction.

The unchanged Verified.render uses ProRaster.renderBoundSources at full canvas size. Root layers use renderLayer and the existing anchored or unanchored Feather surface. Inversion is existing mask behavior. No special sampler coordinate map is introduced; target reads use its native integral source offset.

Independent review emphasized that groupScratchBytes omits ordinary root Feather. The separate3MP cap is necessary and remains; sibling Group and root Feather temporary surfaces do not accumulate concurrently. This establishes bounded source applicability only, not physical capacity.

The mounted helper reuses verifyRootFeather rather than duplicating its full lifecycle. New root-target topology must retain a Group before the target and a distinct upper root to separate sampling modes. New Rectangle cases must move valid Ellipse/Lasso alternatives from old Group-target positives to root-target negatives, while default Group-target positives remain. The old renderable root-target refusal must be updated accurately by shape, not removed.

Sampling and donor-mode controls use wrapping FlowRow; resample controls use direct vertical content. Existing displayed/enabled/touch checks and deadlines remain. Named reopen retains exact saved project identity, PNG waits for complete trailer/cleared journal before decode, and cleanup unmounts before deleting only owned work/files.

Exact combined source and wrapper preflight remains pending. No reviewer read CI or dispatched a check.

## Saved fixture and combined candidate

Fixture28afd743000c23ca988e8a32cf7d5cb4101c2aba changes exactly one test file,102 additions/21 deletions: four wrappers and scoped verifyRootFeather parameter/controls. Old deadlines, imports, gestures, oracle/tolerances, frozen/history/reopen/rearm/output/original checks and cleanup remain. New valid Ellipse/Lasso negatives cover both polarities/scopes. Group-only-above Below refusal versus Visible acceptance is preserved; a completely flat graph is not incorrectly classified as a new refusal. Independent nested Group refusal branches separately from the old target-ancestor positive. Translucent refusal retains Group(lower opacity0.5) to reach the actual nonopaque capture boundary. Root metadata controls retain3MP/12MP limits. Those setup corrections were made before any dispatch.

Root verified combined app9b43d2289c7c661dd8444b72560b82c4f2ed6a0c has only the exact two claimed blobs on actual#381. Staged check1615bd0d5fdeb2057c055f70c0f9f14f9cadaa4a has only seven.github paths, unchanged six script blobs/modes and five349-character selectors. Independent final review is still pending. No B run exists yet.
