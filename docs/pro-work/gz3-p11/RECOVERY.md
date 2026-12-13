# S07 missing-asset recovery disposition

Source-only review at actual #417 `2a5cfe9ae4b788bc4a556fdf53750537901c7ae6`. Question: #251/7681762709, reaffirmed by Astra7681777194. The prior selected-leaf, mask and history-schema review7681264337 is retained separately.

## Conclusion

No new confirmed defect was found. Native recipe/history record failures reject the complete load. Unavailable external photo bytes can leave an editable Pro recipe open for explicit relinking; they do not cause silent layer, mask or history removal. No application change, new test or CI run was performed.

## Decisive source checked by root

- NativeWorkStore `1517cf37731adb285e77e1b9f36f0c7145af5868`: load/loadNamed decode the complete state before returning, verify its identity and only then bind a new owner. guarded maps unavailable/invalid/storage errors to NativeWorkResult.Failed.
- NativeWorkCodec `c02a83a35690a7b6fdd5467eeafd0966b591a1d4`: decodeProState reads current recipe, all history and baselines; readHistory constructs every Undo/Redo entry with no filtering/catch-and-drop. Missing record bytes throw through pro/read.
- PhotoEditorScreen `1e29de398c0d17557b44bca7924adb103c467538`: failed cold restoration reports an explicit error and does not install nativeActive. The checkpoint effect requires an existing active root unless canPublishFirstProCanvas succeeds; that first-root gate requires the persisted catalog to have no active root. The empty in-memory fallback therefore cannot automatically overwrite a saved populated active root through this path.
- ProWorkspaceScreen `3ef56c42dd1c6005881cfdcc71d0ee151ca41661`: reportMissingSource clears transient tool drafts and failed preview, gives linked-relink or kept-mask guidance, and does not mutate the authored document/history. The preview catches MissingLayer only after checking that its render owner remains active.
- ProImportedPixelMaskCodec `e74bce0a20dbfa522a7da334bb0387eebe7f0482` and ProStore `01a0df4485ff1fa6fa6fab507b182cbe7293d5e9`: imported alpha is inline Base64 with exact field/length/content validation; painted stroke/selection/mask recipe data is stored in its owning recipe, not a separate disposable mask asset. Missing owning record fails load; a missing source photo does not discard the retained mask recipe.

## Existing fixture coverage and limits

Root read the actual linked fixture in blob `19cf3227f6447006594066aca21671acbbbad0b1`:
`AndroidProLinkedProjectTest#actualLinkedFileReportsUnresolvedSourcesAndNamedRelinkPreservesOwnedNativeEdits`.
It uses two photos in a Group with a painted mask and effect, rejects corrupt/canceled/wrong source input while preserving prior work, adopts only after matching all sources, saves named work, changes the linked photo, reopens with explicit relink guidance and verifies mask/effect/reset/saved target/history and decoded pixel/source custody after correct relink.

Root also read `AndroidU1ReviewOpenTest#repeatedFailedProNamedOpensReleaseEachLease`, blob `1c4979225915dd952423a88afb94ccfabcf61f78`. Three failed named opens preserve the prior native/catalog snapshot, named identity, retry record and original bytes, release each lease, and a restored-source control opens successfully. Its Pro fixture has one layer and empty Pro history; the unavailable-source failure is reached while preparing the linked Regular photo. It must not be described as direct populated-history loss coverage.

The helper additionally compared:
- `AndroidProEmbeddedProjectTest#mountedPackageRetriesFreshDestinationAndReopensWithNoExternalOriginals`: accepted internal source copies support named reopen and pixel output after external originals disappear.
- `AndroidProMaskSourceTest#changedProviderBytesWithSameUriAndSizeCannotSupplyOldMask`: same URI/size/length with changed bytes cannot satisfy the old mask source proof; the fresh unbound control still reads the new bytes.

No existing fixture specifically deleting a history-only record from a populated Pro root was identified. Strict all-entry load failure supplies source-level support for that boundary, not a new runtime pass. Historical receipts retain their own revisions and scope. There is no demonstrated defect requiring a new patch or duplicate run. Common loader/adoption dependencies remain Sol-owned.

## Status

Read-only helper and root review complete. Helper stopped. No source edits, no new fixtures, no CI, no schema changes, no shared-path request. Scope is closed unless new concrete evidence changes this conclusion.
