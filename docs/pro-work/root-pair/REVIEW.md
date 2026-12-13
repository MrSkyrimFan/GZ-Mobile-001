# Source support and preflight review

Two independent source investigations agreed on the bounded root/root Rectangle route. The current refusal was retained in #368 commit eb9d7a2a2b2f84a25ad7f791d131be628890d073; its existing test constructs a valid/renderable root donor/root target graph and intentionally refuses sampling. Prior P09 renderer notes faad1ef94a44c8663bff7832fe4d0eebca60ff14 retain that scope distinction.

The unchanged Verified.render uses ProRaster.renderBoundSources at full canvas size. Root layers use renderLayer and the existing anchored or unanchored Feather surface. Inversion is existing mask behavior. No special sampler coordinate map is introduced; target reads use its native integral source offset.

Independent review emphasized that groupScratchBytes omits ordinary root Feather. The separate3MP cap is necessary and remains; sibling Group and root Feather temporary surfaces do not accumulate concurrently. This establishes bounded source applicability only, not physical capacity.

The mounted helper reuses verifyRootFeather rather than duplicating its full lifecycle. New root-target topology must retain a Group before the target and a distinct upper root to separate sampling modes. New Rectangle cases must move valid Ellipse/Lasso alternatives from old Group-target positives to root-target negatives, while default Group-target positives remain. The old renderable root-target refusal must be updated accurately by shape, not removed.

Sampling and donor-mode controls use wrapping FlowRow; resample controls use direct vertical content. Existing displayed/enabled/touch checks and deadlines remain. Named reopen retains exact saved project identity, PNG waits for complete trailer/cleared journal before decode, and cleanup unmounts before deleting only owned work/files.

Exact combined source and wrapper preflight remains pending. No reviewer read CI or dispatched a check.
