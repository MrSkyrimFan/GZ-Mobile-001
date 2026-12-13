# Combined changed input after original compilation failure

Original run49166508959 attempt1 is preserved with first appb456d1be90a61db88ed3b0243c7544cea6278126, check5cf0a7a33a7074b70ae4498f7cbff4e5ed1c8de1, and inputs job151247180131. It failed Android test compilation at AndroidProDepartureContractTest.kt19:33 because assertDoesNotExist was incorrectly imported as a test extension. The method calls remain correct. Both Android tiers were skipped; all26 original selectors are unreached. No signed pair or artifact exists. Full original job log: build-49166508959.txt. Failure was reported in#251comment7680857538 before the correction/retry.

## Exact changed input

- Appc8727974a0b6b55dfe142c13deba93e58e2415a3; treea28cb691f3c27f87b7b06ad42b0c6b9bfe044d78; parentb456d1be90a61db88ed3b0243c7544cea6278126.
- Current actualmain at review remains#413e31c5351367891459e5d51bf752eb667656eb1ab.
- Source branchgpt/pro-ux-sweep will advance under an exact b456d1be lease, retaining the first input in ancestry.
- Check8f2fc94ed055dbbd761ea8b8b8f9a3565ea934d3; tree05728f51221ab27a555f36af83c99689108fdcd9; immediate parentapp.
- Private check branchgpt/check-pro-ux-access was absent at preflight.
- Source diff frommain is29 claimed Pro/GIF leaves. Check diff is exactly7 .github leaves.
- Exactly30 selectors perAPI: all26 unreached original methods plus4 newly assigned accessibility controls, one signed pair. No successful Android method is repeated.
- Root alone owns evidence; Sol Standard#414 remains occupied. P09 remains parked and excluded.

The only correction to the failed fixture is deletion of the invalid import. Both assertDoesNotExist calls and all other assertions remain. No additional CI gate was added. The existing source preflight now checks both imported names and added calls, perAstra7680872457, against existing declarations/usages. All15 final selector-bearing test files were checked for incorrectly imported interaction members, sibling SemanticsProperties, onAllNodesWithText and exact declarations; IMPORT_PREFLIGHT.json records the result. New GIF helper/matcher/interaction calls already occur with the same imports in the existing playback fixture; Pro adds the explicit sibling semantics import used by the existing GIF/effects fixtures.

## Independently reviewed accessibility additions

- Procomponentc5c6ab8cbed6f2ac94d94b73a9d002d944153bbd, reviewed byp04_verifiers plusroot.
- GIFcomponentc854b2b7c8ef8201c2d5cd5e44eba8db5d26b9e8, reviewed byp04_import plusroot.
- Pro duplicate leaves use one-based document layer ordinals, not top-first row positions. The new fixture does not establish duplicate-group/reorder cases.
- Own visibility On/Off is separate from hidden ancestry, locked actions remain disabled, Off effects remain selectable.
- GIF action labels bind current displayed overlay order/kind/range and absolute key time, retaining visible text, stable tags and handlers.
- GIF test independently samples green sourceframe2 at0.25s versus redsourceframe1 at0.15s, captures exact inspected time in a temporary draft, cancels without publication, and retains reordered/named-reopened/decoded-output/original assertions.
- No physical handset or assistive-technology evidence is claimed.

## Exact30 selectors

- com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest#reversedTrimKeepsItsStartAndCommitsTheShownRange
- com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest#partialPhotoImportReportsActualCountsAndKeepsOrder
- com.greenezone.gzphotoeditor.GifGuidanceUiTest#paletteGuidanceMatchesTheExistingResetRules
- com.greenezone.gzphotoeditor.GifGuidanceUiTest#keyGuidanceMatchesDimensionsAndFrameEligibility
- com.greenezone.gzphotoeditor.AndroidGifWorkspacePlaybackTest#reverseControlChangesVisiblePixelsAndPlaysToOriginalFirstFrame
- com.greenezone.gzphotoeditor.AndroidGifWorkspacePlaybackTest#keyedBarSizePreviewsAndExportsHeldDimensionsAndAnExplicitDefault
- com.greenezone.gzphotoeditor.AndroidGifWorkspacePlaybackTest#captionAndColorBarShareAnEncodedIntervalAndKeepIndependentEnds
- com.greenezone.gzphotoeditor.AndroidGifExportRecoveryTest#ambiguousPreviousCopyCanRetryOnlyToANewlyChosenDestination
- com.greenezone.gzphotoeditor.AndroidGifProjectRecoveryTest#failedPhotoCheckpointReviewsOlderCopyBeforeReplacingLiveWork
- com.greenezone.gzphotoeditor.AndroidGifProjectRecoveryTest#failedAnimatedCheckpointReviewsOlderCopyBeforeReplacingLiveWork
- com.greenezone.gzphotoeditor.AndroidGifProjectRecoveryTest#editablePhotoSequenceResumesRealNamedTimelineWithoutRestoringChangedSource
- com.greenezone.gzphotoeditor.AndroidGifProjectRecoveryTest#relinkingOnePhotoRestoresTheOrderedSequenceWithoutRedirectingItsIdenticalSibling
- com.greenezone.gzphotoeditor.AndroidGifVideoProjectRecoveryTest#verifiedRelinkRecoversTimelineFromARevokedLocatorAndKeepsNamedSource
- com.greenezone.gzphotoeditor.ProGuidanceUiTest#effectLimitGuidanceDistinguishesLayerProjectAndGroupAtLargeText
- com.greenezone.gzphotoeditor.ProGuidanceUiTest#fixedMaskGuidanceKeepsApplyResetLinkAndCancelDistinctAtLargeText
- com.greenezone.gzphotoeditor.ProGuidanceUiTest#zeroOpacityTransformGuidanceRestoresOnlyItsLayerWithOneUndoableEdit
- com.greenezone.gzphotoeditor.ProGuidanceUiTest#precisionLayerMenusExplainLayeredRefusalsAndKeepEditableWorkAvailable
- com.greenezone.gzphotoeditor.AndroidProSavedSelectionGestureTest#savedSelectionGuidanceMatchesClearAndReplacementHistory
- com.greenezone.gzphotoeditor.AndroidProLocalToneTest#tonalPointLimitGuidanceDistinguishesPhotoAndProjectWithoutChangingWork
- com.greenezone.gzphotoeditor.ProImportedGeometryTest#partialImportAtElevenLayersReportsOneAcceptedPhoto
- com.greenezone.gzphotoeditor.ProImportedGeometryTest#partialImportAtTenLayersReportsTwoAcceptedPhotos
- com.greenezone.gzphotoeditor.AndroidProDepartureContractTest#staleNamedSaveRequiresExplicitCopyAndKeepsRetryableStorageSeparate
- com.greenezone.gzphotoeditor.AndroidProDepartureContractTest#fullNamedProjectListReturnsToEditsWithoutRetryAndSavesAfterARealSlotIsFreed
- com.greenezone.gzphotoeditor.AndroidGifProjectIdentityTest#stalePhotoUpdateAndReplaceRequireAnExplicitNewProject
- com.greenezone.gzphotoeditor.AndroidGifProjectIdentityTest#fullPhotoLibraryReturnsToWorkAndStorageFailureStillRetries
- com.greenezone.gzphotoeditor.AndroidGifLegacyFramingRouteTest#actualV4DisplayCopyPreviewsBothFramingsAndKeepsTheOriginalNamedBytes
- com.greenezone.gzphotoeditor.AndroidProHierarchyGestureTest#sameNameVisibilityTargetsKeepLeafFlagsSeparateFromHiddenAndLockedGroups
- com.greenezone.gzphotoeditor.AndroidProOrderedEffectsPanelTest#duplicateKindsKeepDistinctStableRowsThroughMovesToggleAndRemoval
- com.greenezone.gzphotoeditor.AndroidProOrderedEffectsPanelTest#busyOldOwnerAndMissingSelectionNeverExposeAnEditableReplacement
- com.greenezone.gzphotoeditor.AndroidGifWorkspacePlaybackTest#editableOverlayStackRetainsIndependentColorBarsAndSavesTheReopenedDecodedOrder

## Exact29 source leaves

- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifDepartureContractTest.kt — 89cdc6b9b9e14aae54c1596fa4e40febeecd6630
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifExportRecoveryTest.kt — 84c6e1965c30f524e09e2c910e0a283fc7336764
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifProjectIdentityTest.kt — 6e701177b717787418ea339b92cca62fa2afc612
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifProjectRecoveryTest.kt — d7a07f608c8f1d448d65e5a7e2dcd71f75ea3b94
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifVideoProjectRecoveryTest.kt — 89a4d03bab483193346500b2b694e31ac781ef29
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidGifWorkspacePlaybackTest.kt — 4a22f0e46f533dff8771d6c94dd64aebd7543600
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProDepartureContractTest.kt — c81535838439bb47f8eddeae876f472fbf48cffb
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProHierarchyGestureTest.kt — f1bd48f602c1a8b61fb09d0b7abd06fc409594f1
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProLocalToneTest.kt — d443b603066ea6b8240377751167570d7ed36424
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProOrderedEffectsPanelTest.kt — 95b229722a637415718f12b168333214fdb6eeb6
- app/src/androidTest/java/com/greenezone/gzphotoeditor/AndroidProSavedSelectionGestureTest.kt — 2311e35640f402576202829fb099d5a761c1bb01
- app/src/androidTest/java/com/greenezone/gzphotoeditor/GifGuidanceUiTest.kt — d4bce5fbe3772085aaa0acf94a51eb74a1a5b665
- app/src/androidTest/java/com/greenezone/gzphotoeditor/ProGuidanceUiTest.kt — 72da0698b3d33b0fd033cacddb1cbf2cf0e23406
- app/src/androidTest/java/com/greenezone/gzphotoeditor/ProImportedGeometryTest.kt — 6e14a7f73424d2201d7af1de48811b4b0cfe178b
- app/src/main/java/com/greenezone/gzphotoeditor/editor/LinkedGifPhotosFile.kt — fe8bd94349e7d5a0cffa054d5dd920e0a6a49d13
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifExportRecovery.kt — f529da6a1dca7d5969a1fa4937c2c21ef3472055
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifMakerScreen.kt — 3915ae4e58b62d0cc6f2fd57b79ee833508fc3b7
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifOutputColorDeck.kt — 8a500cf0857f69a0d7c885977a96b8767fe8c6b1
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifProjectDialogs.kt — 3f9d648ba862f5499bc6353d5a4bd2234cac6ff6
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifTimedCaptionDeck.kt — b8f7b03aac0106d85c8686113e51c47917ba4da3
- app/src/main/java/com/greenezone/gzphotoeditor/ui/GifVideoInput.kt — dfa08b8c7262628d474c65a41bef758a39d626db
- app/src/main/java/com/greenezone/gzphotoeditor/ui/ProFixedMaskPositionControl.kt — 498703bef596d946dede07eca0626037baed0668
- app/src/main/java/com/greenezone/gzphotoeditor/ui/ProHierarchyPanel.kt — 55c1517073a7c4bf6f5a1ee88f63bb3e33bfab06
- app/src/main/java/com/greenezone/gzphotoeditor/ui/ProLocalToneWorkflow.kt — fc9332c2a40472b35069a57e5c1c0d478f2f39a6
- app/src/main/java/com/greenezone/gzphotoeditor/ui/ProOrderedEffectsPanel.kt — 4cbd0264a2508f885b3ec7781f9ce974641a77f0
- app/src/main/java/com/greenezone/gzphotoeditor/ui/ProSavedSelectionsPanel.kt — b4d77b7579476f22e12c7b9e4ea911157d96f4ab
- app/src/main/java/com/greenezone/gzphotoeditor/ui/ProStudioMenus.kt — 01f76a3535d87a1aeaea857c20669fa28387ff67
- app/src/main/java/com/greenezone/gzphotoeditor/ui/ProWorkspaceScreen.kt — 48f17a02949f63099665becbe49cf710bc4c1866
- app/src/main/java/com/greenezone/gzphotoeditor/ui/VideoGifScreen.kt — 8057c9b65d0acb46ece5607a1efaa37fed811ff7

Preserve PRECHECK.md as the original26-method input record. Each successful later signed pair must be checked against its own certificate/public-key receipts and exact source/API/raw/JUnit/exit inputs. First failures and any later partial passes remain distinct. No rollback of limits, no assertion weakening, no P09 diagnosis, no Standard reader, no handset delivery. Intake cutoff22:15UTCDec13.
