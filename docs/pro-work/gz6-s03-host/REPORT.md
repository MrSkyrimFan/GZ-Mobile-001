# Pro 1 S03 host source release

Source release [7709155671](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7709155671) is accepted by Pro5 in [7709225480](https://github.com/MrSkyrimFan/GZ-Mobile-001/issues/251#issuecomment-7709225480). Runtime qualification remains Pro5's responsibility.

## Exact component

- Branch: gpt/gz6-s03-host-fix
- Commit: 845cecefba4e9f3ec66f688224836e97872484f7
- Tree: 19a8b292383caabb23b71759c8ee5e2cbaf372e6
- Sole parent: actual #436 3e9d6020bd193586139dd2a1eba6b0db2d22e09e
- Only changed path: app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt
- Blob: ca3ece492ce83fe6c9f1c59e8d73c6eb5b210004; actual-base preimage ab4f2526fd393a2c4d8818f72ad88341f317ab7f.

Complete nontruncated trees contain 1,086 leaves each. The other 1,085 leaves, paths and modes are exact. The complete source and branch ref were read back. DIFF.json preserves all ten focused replacements against held 9881e293c2457566560f386c5a8364f357d0d2a6; forward and reverse reconstruction are exact (+39/-12). Root and three independent source reviews agree.

## Original findings retained

Sol's source hold7686776342 identified explicit None and lost Group selecting leaf0, plus a retained runtime warning flag. Pro5's7708760058 additionally identified Group restoration replacing its stored backing index1 with0. These were source findings, not reproduced runtime loss. The prior held component67eeb476 and all earlier failure records remain immutable and must not be dispatched.

## Corrected contract

A normalized explicit None has no active leaf. Existing action/owner/getOrNull guards reject the internal unselected sentinel; history and outgoing session ordinals stay bounded. A Group preserves its stored backing ordinal, and moving a Group chosen from None does not invent a leaf target. Same-work/native-owner Undo/Redo preserves an actually unselected non-Group view without changing history's schema.

No-target Mask/Pixel navigation captures canonical None/LAYERS/null viewport with a false diagnostic flag. Valid legacy absence retains its existing defaults. Paired incoming None and rejected newer same-owner context honor the actual document and incoming work/revisions. The first normalized diagnostic remains available to notice initialization; retained/live snapshots are canonical after unchanged ownership and pairing checks.

Exact Save metadata behavior, Strength/Fill application, P10 mask/geometry guards and #435 last-layer ORA carrier clearing are preserved. Restoring the view adds no history entry, document publication or revision increment. No Store/schema/capacity changes are included.

## Next owner and limit

Pro5 owns the final combined source/fixture preflight and the single S03 signed qualification, including actual equal-root parent installation, Save, canonical/no-target cases and real process interruption. This source component requires the complete released shared Model b99e66cc, Codec da866128 and compatible parent; it is not a standalone dispatchable application. Pro1 has made no S03 CI request and claims no runtime or READY result from this source review.
