package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.*
import org.junit.Test

class ProEffectActionsTest {
    private val size = ProPixelSize(32, 32)
    private val amount = .317f

    @Test
    fun captureAndReplayAcrossIndependentExactOwnersPreserveSourceAndUnselectedRecords() {
        val donor = photo(1, "Donor", "content://fixture/donor")
        val training = withEffects(donor, listOf(
            ProEffectInstance(id(11), ProPixelEffect.INVERT, .5f, 197, true),
            ProEffectInstance(id(12), ProPixelEffect.THRESHOLD, amount, 81, false)
        ))
        val original = document(training)
        val captured = (ProEffectActions.capture(original, id(1)) as ProActionCapture.Ready).pattern
        assertEquals(listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 197, true),
            ProPortableEffect(ProPixelEffect.THRESHOLD, amount, 81, false)), captured.effects)
        assertEquals(ProEffectScope.LAYER_CONTENT, captured.scope)
        val action = ProEffectAction(id(99), "Studio treatment", captured)
        val a = photo(2, "First", "content://fixture/first").copy(edits = EditDocument(quarterTurns = 1))
        val b = photo(3, "Second", "content://fixture/second")
        val untouched = withEffects(photo(4, "Untouched", "content://fixture/untouched"),
            listOf(ProEffectInstance(id(14), ProPixelEffect.GRAYSCALE, .25f)))
        val first = withEffects(a, listOf(ProEffectInstance(id(13), ProPixelEffect.POSTERIZE)))
        val before = document(first, b, untouched)
        val plan = (ProEffectActions.preflight(before, setOf(id(3), id(2)), action) as ProActionPreflight.Ready).plan
        assertEquals(listOf(id(2), id(3)), plan.targets.map { it.id })
        assertEquals(listOf(1, 0), plan.targets.map { (it as ProEffectActionTarget).existingCount })
        assertEquals(2, plan.changedCount)
        var nextId = 31
        val result = ProEffectActions.apply(plan, before) { id(nextId++) } as ProActionApplication.Applied
        assertEquals(before.layers.map { it.layerId }, result.document.layers.map { it.layerId })
        for (index in 0..1) {
            val changed = result.document.layers[index]
            val stack = requireNotNull(changed.effectStack)
            assertEquals(before.layers[index], changed.copy(effectStack = before.layers[index].effectStack))
            assertEquals(changed.effectOwner(), stack.owner)
            assertEquals(captured.effects, stack.effects.map(ProPortableEffect::from))
            assertTrue(stack.effects.all { it.maskId == null && it.paintedMask == null })
        }
        assertEquals(listOf(id(31), id(32), id(33), id(34)),
            result.document.layers.take(2).flatMap { requireNotNull(it.effectStack).effects.map { effect -> effect.id } })
        assertSame(untouched, result.document.layers.last())
        assertSame(training, original.layers.single())

        val repeated = (ProEffectActions.preflight(result.document, setOf(id(2), id(3)), action) as ProActionPreflight.Ready).plan
        assertEquals(0, repeated.changedCount)
        assertSame(ProActionApplication.Unchanged, ProEffectActions.apply(repeated, result.document) {
            error("Applying an unchanged action must not allocate effect identities.")
        })
    }

    @Test
    fun staleMaskedLockedMixedAndUnboundTargetsDeclineWithoutChangingAnyOtherLayer() {
        val source = ProMaskSourceRef("a".repeat(64), 32L, size)
        val target = photo(5, "Masked", "content://fixture/masked")
        val instance = ProEffectInstance(id(17), ProPixelEffect.INVERT)
        val mask = ProPaintedEffectMask(id(18), instance.id, id(5), requireNotNull(target.nativePlacementId), source)
        val threshold = ProEffectInstance(id(19), ProPixelEffect.THRESHOLD)
        val thresholdMask = mask.copy(id = id(20), effectId = threshold.id)
        val masked = withEffects(target, listOf(
            instance.copy(maskId = mask.id, paintedMask = mask),
            threshold.copy(maskId = thresholdMask.id, paintedMask = thresholdMask)
        ))
        val plain = photo(6, "Plain", "content://fixture/plain")
        val action = ProEffectAction(id(99), "Invert",
            ProEffectActionPattern(ProEffectScope.LAYER_CONTENT, listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true))))
        val before = document(masked, plain)
        val capture = ProEffectActions.capture(before, id(5)) as ProActionCapture.Declined
        assertTrue(capture.message.contains("tied to this source"))
        val expectedSteps = listOf(
            ProActionStep("Masked", 1, instance.label), ProActionStep("Masked", 2, threshold.label)
        )
        assertEquals(expectedSteps, capture.issues.map { it.step })
        assertTrue(capture.issues.all { it.message.contains("effect mask tied to this source") })
        val decline = ProEffectActions.preflight(before, setOf(id(5), id(6)), action) as ProActionPreflight.Declined
        assertEquals(expectedSteps, decline.issues.map { it.step })
        assertTrue(decline.issues.all { it.message.contains("owned effect mask") })
        assertSame(mask, before.layers.first().effectStack?.effects?.first()?.paintedMask)
        assertSame(thresholdMask, before.layers.first().effectStack?.effects?.last()?.paintedMask)
        assertNull(plain.effectStack)

        val locked = document(plain).copy(layerTree = ProLayerTree(listOf(
            ProLayerNode.Group(id(40), "Parent", listOf(ProLayerNode.Layer(id(6))), locked = true)
        )))
        rejected(locked, setOf(id(6)), action, "locked")
        val adjustment = ProLayer("", name = "Grade", kind = ProLayerKind.ADJUSTMENT, layerId = id(7))
        rejected(document(plain, adjustment), setOf(id(6), id(7)), action, "different layer type")
        val oldPhoto = ProLayer("content://fixture/legacy", name = "Legacy", layerId = id(8))
        rejected(document(oldPhoto), setOf(id(8)), action, "identified native photo source")

        val plan = (ProEffectActions.preflight(before, setOf(id(6)), action) as ProActionPreflight.Ready).plan
        assertTrue(ProEffectActions.apply(plan, before.copy()) is ProActionApplication.Declined)
        val duplicate = ProEffectActions.apply(plan, before) { instance.id } as ProActionApplication.Declined
        assertTrue(duplicate.message.contains("unique"))
        assertNull(before.layers.last().effectStack)
    }

    @Test
    fun preflightAccountsForAllProEffectInstancesBeforeAReplayCanCommit() {
        val action = ProEffectAction(id(99), "Adjustment invert",
            ProEffectActionPattern(ProEffectScope.ADJUSTMENT_LAYER,
                listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true))))
        fun adjustment(index: Int) = ProLayer("", name = "Grade $index", kind = ProLayerKind.ADJUSTMENT, layerId = id(index))
        val filled = (1..4).map { index ->
            withEffects(adjustment(index), List(ProEffectStack.MAX_EFFECTS) { effect ->
                ProEffectInstance(id(100 + index * 16 + effect), ProPixelEffect.GRAYSCALE, enabled = false)
            })
        }
        val target = adjustment(5)
        rejected(document(*(filled + target).toTypedArray()), setOf(id(5)), action, "effects limit")
        val plan = ProEffectActions.preflight(document(*filled.toTypedArray()), setOf(id(1)), action) as ProActionPreflight.Ready
        assertEquals(16, (plan.plan.targets.single() as ProEffectActionTarget).existingCount)
        assertEquals(1, plan.plan.changedCount)
    }

    @Test
    fun appendPreservesExistingOwnedEffectsAndAppliesNewIndependentIdsAfterThem() {
        val first = photo(5, "Masked", "content://fixture/masked")
        val second = photo(6, "Plain", "content://fixture/plain")
        val original = ProEffectInstance(id(17), ProPixelEffect.INVERT)
        val mask = ProPaintedEffectMask(id(18), original.id, id(5), requireNotNull(first.nativePlacementId),
            ProMaskSourceRef("a".repeat(64), 32L, size))
        val native = original.copy(maskId = mask.id, paintedMask = mask)
        val masked = withEffects(first, listOf(native))
        val action = ProEffectAction(id(99), "Threshold point", ProEffectActionPattern(
            ProEffectScope.LAYER_CONTENT, listOf(ProPortableEffect(ProPixelEffect.THRESHOLD, .75f, 255, true))
        ))
        val before = document(masked, second)
        val selected = setOf(id(6), id(5))
        rejected(before, selected, action, "effect mask")
        val plan = (ProEffectActions.preflight(before, selected, action, ProEffectActionMode.APPEND) as
            ProActionPreflight.Ready).plan
        assertEquals(ProEffectActionMode.APPEND, plan.mode)
        assertEquals(listOf(id(5), id(6)), plan.targets.map { it.id })
        assertEquals(listOf(1 to 2, 0 to 1), plan.targets.map { it as ProEffectActionTarget }.map { it.existingCount to it.resultingCount })
        assertEquals(2, plan.changedCount)
        assertTrue(ProEffectActions.apply(plan, before.copy()) is ProActionApplication.Declined)
        var requests = 0
        val collision = ProEffectActions.apply(plan, before) {
            if (requests++ == 0) id(31) else mask.id
        } as ProActionApplication.Declined
        assertTrue(collision.message.contains("unique"))
        assertSame(native, before.layers.first().effectStack?.effects?.single())
        assertNull(before.layers.last().effectStack)

        requests = 0
        val result = (ProEffectActions.apply(plan, before) { id(31 + requests++) } as ProActionApplication.Applied).document
        val effects = result.layers.map { requireNotNull(it.effectStack).effects }
        assertSame(native, effects.first().first())
        assertSame(mask, effects.first().first().paintedMask)
        assertEquals(listOf(listOf(id(17), id(31)), listOf(id(32))), effects.map { row -> row.map { it.id } })
        assertEquals(listOf(ProPixelEffect.INVERT, ProPixelEffect.THRESHOLD), effects.first().map { it.kind })
        assertEquals((action.pattern as ProEffectActionPattern).effects.single(), ProPortableEffect.from(effects.last().single()))
        assertEquals(before.layers, result.layers.mapIndexed { index, layer ->
            layer.copy(effectStack = before.layers[index].effectStack)
        })
    }

    @Test
    fun appendRefusesWholeSelectionWhenOneLayerOrTheDocumentCannotFitEveryStep() {
        val action = ProEffectAction(id(99), "Adjustment invert", ProEffectActionPattern(
            ProEffectScope.ADJUSTMENT_LAYER, listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true))
        ))
        fun adjustment(index: Int) = ProLayer("", name = "Grade $index", kind = ProLayerKind.ADJUSTMENT, layerId = id(index))
        val filled = (1..4).map { index ->
            withEffects(adjustment(index), List(ProEffectStack.MAX_EFFECTS) { effect ->
                ProEffectInstance(id(100 + index * 16 + effect), ProPixelEffect.GRAYSCALE, enabled = false)
            })
        }
        val available = adjustment(5)
        val before = document(*(filled + available).toTypedArray())
        val layerFull = ProEffectActions.preflight(before, setOf(id(5), id(2)), action,
            ProEffectActionMode.APPEND) as ProActionPreflight.Declined
        assertTrue(layerFull.message.contains("Grade 2"))
        val documentFull = ProEffectActions.preflight(before, setOf(id(5)), action,
            ProEffectActionMode.APPEND) as ProActionPreflight.Declined
        assertTrue(documentFull.message.contains("project's ordered effects limit"))
        assertEquals(filled, before.layers.take(4))
        assertSame(available, before.layers.last())
        assertNull(available.effectStack)
    }

    @Test
    fun photoVisibilityCapturesBothValuesAndChangesOnlyIndependentSelectedPhotos() {
        for (visible in listOf(false, true)) {
            val source = photo(1, "Source", "content://fixture/source").copy(visible = visible)
            val training = document(source)
            val pattern = requireNotNull(ProEffectActions.capturePhotoVisibility(training, id(1)))
            assertEquals(ProPhotoVisibilityActionPattern(visible), pattern)
            assertEquals(ProEffectScope.LAYER_CONTENT, pattern.scope)
            val action = ProEffectAction(id(99), "Photo visibility", pattern)
            val backdrop = withEffects(photo(4, "Backdrop", "content://fixture/backdrop"),
                listOf(ProEffectInstance(id(14), ProPixelEffect.GRAYSCALE, .25f)))
            val first = withEffects(photo(2, "First destination", "content://fixture/first").copy(
                visible = !visible, opacity = .7f, blend = ProBlend.MULTIPLY,
                edits = EditDocument(quarterTurns = 1)),
                listOf(ProEffectInstance(id(12), ProPixelEffect.INVERT, enabled = false)))
            val second = photo(3, "Second destination", "content://fixture/second").copy(visible = !visible)
            val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(4)),
                ProLayerNode.Layer(id(2), clippingBase = id(4)), ProLayerNode.Layer(id(3), clippingBase = id(4))))
            val before = document(backdrop, first, second).copy(layerTree = tree)
            assertTrue(ProMath.valid(before))
            val plan = (ProEffectActions.preflight(before, setOf(id(3), id(2)), action) as ProActionPreflight.Ready).plan
            assertEquals(listOf(
                ProPhotoVisibilityActionTarget(id(2), first.name, !visible, visible),
                ProPhotoVisibilityActionTarget(id(3), second.name, !visible, visible)), plan.targets)
            assertEquals(2, plan.changedCount)
            val result = (ProEffectActions.apply(plan, before) {
                error("Visibility must not allocate effect identities.")
            } as ProActionApplication.Applied).document
            assertEquals(before.copy(layers = listOf(backdrop, first.copy(visible = visible),
                second.copy(visible = visible))), result)
            assertSame(tree, result.layerTree)
            assertSame(backdrop, result.layers.first())
            assertSame(first.effectStack, result.layers[1].effectStack)
            assertEquals(before.layers.map { it.uri to it.nativePlacementId },
                result.layers.map { it.uri to it.nativePlacementId })
            assertSame(source, training.layers.single())
            assertEquals(visible, training.layers.single().visible)
            assertEquals(ProPhotoVisibilityActionPattern(visible), action.pattern)
        }
    }

    @Test
    fun photoVisibilityKeepsTheWholeMixedSelectionAndDoesNotRepeatAnUnchangedEdit() {
        val first = photo(2, "Hidden destination", "content://fixture/first").copy(visible = false)
        val second = photo(3, "Shown destination", "content://fixture/second")
        val backdrop = photo(4, "Unselected", "content://fixture/backdrop").copy(visible = false)
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3)), ProLayerNode.Layer(id(4))))
        val before = document(first, second, backdrop).copy(layerTree = tree)
        val action = ProEffectAction(id(99), "Show photos", ProPhotoVisibilityActionPattern(true))
        val selected = setOf(id(2), id(3))
        val plan = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(2, plan.targets.size)
        assertEquals(1, plan.changedCount)
        val result = (ProEffectActions.apply(plan, before) as ProActionApplication.Applied).document
        assertEquals(before.copy(layers = listOf(first.copy(visible = true), second, backdrop)), result)
        assertSame(second, result.layers[1])
        assertSame(backdrop, result.layers[2])
        assertSame(tree, result.layerTree)
        val repeated = (ProEffectActions.preflight(result, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(0, repeated.changedCount)
        assertSame(ProActionApplication.Unchanged, ProEffectActions.apply(repeated, result) {
            error("Unchanged visibility must not allocate identities.")
        })
        assertTrue(ProEffectActions.apply(plan, before.copy()) is ProActionApplication.Declined)
        assertTrue(ProEffectActions.apply(plan, result) is ProActionApplication.Declined)
        assertFalse(before.layers.first().visible)
    }

    @Test
    fun photoVisibilitySupportsFlatAndSingleTargetsWithoutCreatingAHierarchy() {
        val first = photo(2, "First", "content://fixture/first")
        val second = photo(3, "Second", "content://fixture/second")
        val backdrop = photo(4, "Backdrop", "content://fixture/backdrop")
        val action = ProEffectAction(id(99), "Hide photos", ProPhotoVisibilityActionPattern(false))
        for (withTree in listOf(false, true)) {
            val tree = if (withTree) ProLayerTree(listOf(ProLayerNode.Layer(id(2)),
                ProLayerNode.Layer(id(3)), ProLayerNode.Layer(id(4)))) else null
            val before = document(first, second, backdrop).copy(layerTree = tree)
            for (selected in listOf(setOf(id(2)), setOf(id(2), id(3)))) {
                val plan = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
                val result = (ProEffectActions.apply(plan, before) as ProActionApplication.Applied).document
                assertEquals(selected.size, plan.changedCount)
                assertEquals(listOf(false, id(3) !in selected, true), result.layers.map { it.visible })
                assertEquals(before.layers.map { it.layerId }, result.layers.map { it.layerId })
                assertSame(tree, result.layerTree)
                assertSame(backdrop, result.layers.last())
                assertEquals(before, result.copy(layers = result.layers.mapIndexed { index, layer ->
                    layer.copy(visible = before.layers[index].visible)
                }))
            }
        }
    }

    @Test
    fun photoVisibilityRefusesIncompatibleLockedUnboundAndCrossParentSelectionsAtomically() {
        val first = photo(2, "First", "content://fixture/first")
        val second = photo(3, "Second", "content://fixture/second")
        val action = ProEffectAction(id(99), "Hide photos", ProPhotoVisibilityActionPattern(false))
        val selected = setOf(id(2), id(3))
        val flat = document(first, second)
        assertEquals(ProActionPreflight.Declined("This action sets photo visibility to a single value."),
            ProEffectActions.preflight(flat, selected, action, ProEffectActionMode.APPEND))
        rejected(flat, emptySet(), action, "Select compatible native layers")
        rejected(flat, setOf("not-an-id"), action, "Select compatible native layers")
        rejected(flat, setOf(id(2), id(8)), action, "only native photo layers")

        val lockedLeaf = flat.copy(layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(2)),
            ProLayerNode.Layer(id(3), locked = true))))
        assertNull(ProEffectActions.capturePhotoVisibility(lockedLeaf, id(3)))
        rejected(lockedLeaf, selected, action, "Second is locked")
        val lockedParent = ProLayerNode.Group(id(40), "Locked parent",
            listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3))), locked = true)
        val ancestor = flat.copy(layerTree = ProLayerTree(listOf(lockedParent)))
        assertNull(ProEffectActions.capturePhotoVisibility(ancestor, id(2)))
        rejected(ancestor, selected, action, "First is locked")

        val left = ProLayerNode.Group(id(40), "Left parent", listOf(ProLayerNode.Layer(id(2))))
        val right = ProLayerNode.Group(id(41), "Right parent", listOf(ProLayerNode.Layer(id(3))))
        val separated = flat.copy(layerTree = ProLayerTree(listOf(left, right)))
        rejected(separated, selected, action, "sibling photos")
        rejected(separated, setOf(left.id), action, "only native photo layers")
        assertNull(ProEffectActions.capturePhotoVisibility(separated, left.id))

        val adjustment = ProLayer("", name = "Grade", kind = ProLayerKind.ADJUSTMENT, layerId = id(7))
        val mixed = document(first, adjustment)
        rejected(mixed, setOf(id(2), id(7)), action, "only native photo layers")
        assertNull(ProEffectActions.capturePhotoVisibility(mixed, id(7)))
        val legacy = ProLayer("content://fixture/legacy", name = "Legacy", layerId = id(8))
        val unbound = document(first, legacy)
        rejected(unbound, setOf(id(2), id(8)), action, "identified native photo source")
        assertNull(ProEffectActions.capturePhotoVisibility(unbound, id(8)))
        assertNull(ProEffectActions.capturePhotoVisibility(flat, id(8)))

        val forged = ProEffectActionPlan(lockedLeaf, action, ProEffectActionMode.REPLACE, listOf(
            ProPhotoVisibilityActionTarget(id(2), first.name, true, false),
            ProPhotoVisibilityActionTarget(id(3), second.name, true, false)))
        assertTrue(ProEffectActions.apply(forged, lockedLeaf) is ProActionApplication.Declined)
        for (unchanged in listOf(flat, lockedLeaf, ancestor, separated)) {
            assertSame(first, unchanged.layers[0])
            assertSame(second, unchanged.layers[1])
            assertTrue(unchanged.layers.all { it.visible })
        }
    }

    @Test
    fun showingPhotosChecksTheNewNativeAndExportGroupScratchBeforeApplying() {
        val feathered = photo(2, "Hidden Feather", "content://fixture/first").copy(visible = false,
            mask = ProSelection(ProSelectionKind.RECTANGLE, feather = .05f))
        val other = photo(3, "Hidden sibling", "content://fixture/second").copy(visible = false)
        // A partial pass-through parent needs a backdrop surface. Showing Feather adds its
        // ARGB mask and isolated photo surface: 3 * width * height * 4, with no bitmap allocation here.
        val parent = ProLayerNode.Group(id(40), "Half parent",
            listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3))), opacity = .5f,
            compositing = ProGroupCompositing.PASS_THROUGH)
        val before = document(feathered, other).copy(canvasSize = ProPixelSize(1024, 1024),
            layerTree = ProLayerTree(listOf(parent)))
        val action = ProEffectAction(id(99), "Show photos", ProPhotoVisibilityActionPattern(true))
        val selected = setOf(id(2), id(3))
        assertTrue(ProMath.valid(before))
        val ready = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        val shown = (ProEffectActions.apply(ready, before) as ProActionApplication.Applied).document
        assertTrue(ProRaster.supportsGroupComposition(shown, ProPixelSize(1024, 1024)))
        assertFalse(ProRaster.supportsGroupComposition(shown, ProPixelSize(1700, 1700)))
        val reason = "The resulting photo visibility exceeds the group rendering budget."
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(
            before, selected, action, exportSize = ProPixelSize(1700, 1700)))
        val larger = before.copy(canvasSize = ProPixelSize(1700, 1700))
        assertTrue(ProMath.valid(larger))
        assertTrue(ProRaster.supportsGroupComposition(larger, requireNotNull(larger.canvasSize)))
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(larger, selected, action))
        val forged = ProEffectActionPlan(before, action, ProEffectActionMode.REPLACE, ready.targets,
            ProPixelSize(1700, 1700))
        assertEquals(ProActionApplication.Declined(reason), ProEffectActions.apply(forged, before))
        assertSame(feathered, before.layers[0])
        assertSame(other, before.layers[1])
        assertFalse(before.layers.any { it.visible })
    }


    @Test
    fun groupVisibilityCapturesItsOwnFlagAndPreservesEveryChildRecord() {
        val pass = ProGroupCompositing.PASS_THROUGH
        for (visible in listOf(false, true)) for (sourceMode in listOf(ProGroupCompositing.ISOLATED, pass)) {
            val donor = photo(1, "Source child", "content://fixture/group-source").copy(visible = !visible)
            val sourceGroup = ProLayerNode.Group(id(40), "Visibility source", listOf(ProLayerNode.Layer(id(1))),
                visible = visible, compositing = sourceMode)
            val training = document(donor).copy(layerTree = ProLayerTree(listOf(sourceGroup)))
            assertTrue(ProMath.valid(training))
            val pattern = requireNotNull(ProEffectActions.captureGroupVisibility(training, sourceGroup.id))
            assertEquals(ProGroupVisibilityActionPattern(visible), pattern)
            assertEquals(ProEffectScope.GROUP_OUTPUT, pattern.scope)
            val action = ProEffectAction(id(99), "Group visibility", pattern)

            val first = withEffects(photo(2, "First child", "content://fixture/first").copy(
                opacity = .7f, blend = ProBlend.MULTIPLY, edits = EditDocument(quarterTurns = 1)),
                listOf(ProEffectInstance(id(82), ProPixelEffect.INVERT, enabled = false)))
            val hidden = photo(3, "Hidden child", "content://fixture/hidden").copy(visible = false)
            val second = photo(4, "Second child", "content://fixture/second")
            val untouched = photo(5, "Untouched child", "content://fixture/untouched")
            val mask = ProGroupMask(id(80), id(41), size, ProCompoundSelection(listOf(
                ProSelectionOperation(ProSelectionCombine.REPLACE,
                    ProSelectionShape.Rectangle(0.0, .25, .75, 1.0)))))
            // Pass-through Groups keep this pure JVM replay clear of Android Rect allocation;
            // the mounted fixture also replays the same Boolean onto an isolated Group.
            val left = ProLayerNode.Group(id(41), "First group", listOf(ProLayerNode.Layer(id(2)),
                ProLayerNode.Layer(id(3), locked = true)), opacity = .7f, mask = mask,
                compositing = pass, visible = !visible)
            val right = ProLayerNode.Group(id(42), "Second group", listOf(ProLayerNode.Layer(id(4))),
                opacity = .6f, compositing = pass, visible = !visible)
            val unselected = ProLayerNode.Group(id(43), "Unselected group", listOf(ProLayerNode.Layer(id(5))),
                compositing = pass, visible = false)
            val before = document(first, hidden, second, untouched).copy(
                layerTree = ProLayerTree(listOf(left, right, unselected)))
            assertTrue(ProMath.valid(before))
            assertTrue(requireNotNull(before.layerTree).canEdit(left.id))
            assertFalse(requireNotNull(before.layerTree).canEdit(id(3)))
            val plan = (ProEffectActions.preflight(before, setOf(right.id, left.id), action) as
                ProActionPreflight.Ready).plan
            assertEquals(listOf(
                ProGroupVisibilityActionTarget(left.id, left.name, !visible, visible),
                ProGroupVisibilityActionTarget(right.id, right.name, !visible, visible)), plan.targets)
            assertEquals(2, plan.changedCount)
            val applied = (ProEffectActions.apply(plan, before) {
                error("Group visibility must not allocate effect identities.")
            } as ProActionApplication.Applied).document
            assertEquals(before.copy(layerTree = ProLayerTree(listOf(
                left.copy(visible = visible), right.copy(visible = visible), unselected))), applied)
            before.layers.zip(applied.layers).forEach { (original, result) -> assertSame(original, result) }
            val appliedLeft = requireNotNull(applied.layerTree).node(left.id) as ProLayerNode.Group
            assertSame(mask, appliedLeft.mask)
            assertEquals(left.children, appliedLeft.children)
            assertFalse(applied.layers[1].visible)
            assertTrue((appliedLeft.children[1] as ProLayerNode.Layer).locked)
            assertEquals(unselected, requireNotNull(applied.layerTree).node(unselected.id))
            assertSame(first.effectStack, applied.layers.first().effectStack)
            assertEquals(sourceGroup, requireNotNull(training.layerTree).node(sourceGroup.id))
            assertSame(donor, training.layers.single())
        }
    }

    @Test
    fun groupVisibilityKeepsMixedSiblingsUnderAHiddenParentAndRefusesStalePlans() {
        val pass = ProGroupCompositing.PASS_THROUGH
        val first = photo(2, "First", "content://fixture/first")
        val second = photo(3, "Second", "content://fixture/second").copy(visible = false)
        val untouched = photo(4, "Unselected", "content://fixture/unselected")
        val left = ProLayerNode.Group(id(41), "Hidden group", listOf(ProLayerNode.Layer(id(2))),
            compositing = pass, visible = false)
        val right = ProLayerNode.Group(id(42), "Shown group", listOf(ProLayerNode.Layer(id(3))), compositing = pass)
        val parent = ProLayerNode.Group(id(40), "Hidden parent", listOf(left, right),
            compositing = pass, visible = false)
        val unselected = ProLayerNode.Group(id(43), "Unselected group", listOf(ProLayerNode.Layer(id(4))),
            compositing = pass)
        val before = document(first, second, untouched).copy(layerTree = ProLayerTree(listOf(parent, unselected)))
        val action = ProEffectAction(id(99), "Show groups", ProGroupVisibilityActionPattern(true))
        val selected = setOf(right.id, left.id)
        assertTrue(ProMath.valid(before))
        assertEquals(ProGroupVisibilityActionPattern(false), ProEffectActions.captureGroupVisibility(before, left.id))
        assertEquals(ProGroupVisibilityActionPattern(true), ProEffectActions.captureGroupVisibility(before, right.id))
        val plan = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(listOf(left.id, right.id), plan.targets.map { it.id })
        assertEquals(1, plan.changedCount)
        val applied = (ProEffectActions.apply(plan, before) as ProActionApplication.Applied).document
        assertEquals(before.copy(layerTree = ProLayerTree(listOf(
            parent.copy(children = listOf(left.copy(visible = true), right)), unselected))), applied)
        assertFalse((requireNotNull(applied.layerTree).node(parent.id) as ProLayerNode.Group).visible)
        assertEquals(before.layers, applied.layers)
        assertFalse(applied.layers[1].visible)
        val repeated = (ProEffectActions.preflight(applied, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(2, repeated.targets.size)
        assertEquals(0, repeated.changedCount)
        assertSame(ProActionApplication.Unchanged, ProEffectActions.apply(repeated, applied) {
            error("An unchanged Group action must not allocate identities.")
        })
        assertTrue(ProEffectActions.apply(plan, before.copy()) is ProActionApplication.Declined)
        assertTrue(ProEffectActions.apply(plan, applied) is ProActionApplication.Declined)
        assertFalse((requireNotNull(before.layerTree).node(left.id) as ProLayerNode.Group).visible)
    }

    @Test
    fun groupVisibilitySupportsASingleGroupWithoutChangingItsParentOrLeafFlags() {
        val pass = ProGroupCompositing.PASS_THROUGH
        val first = photo(2, "Hidden child", "content://fixture/first").copy(visible = false)
        val second = photo(3, "Shown child", "content://fixture/second")
        val selected = ProLayerNode.Group(id(41), "Selected group", listOf(ProLayerNode.Layer(id(2))),
            compositing = pass)
        val sibling = ProLayerNode.Group(id(42), "Sibling group", listOf(ProLayerNode.Layer(id(3))),
            compositing = pass)
        val parent = ProLayerNode.Group(id(40), "Parent", listOf(selected, sibling),
            compositing = pass, visible = false)
        val before = document(first, second).copy(layerTree = ProLayerTree(listOf(parent)))
        val action = ProEffectAction(id(99), "Hide group", ProGroupVisibilityActionPattern(false))
        val plan = (ProEffectActions.preflight(before, setOf(selected.id), action) as ProActionPreflight.Ready).plan
        assertEquals(listOf(ProGroupVisibilityActionTarget(selected.id, selected.name, true, false)), plan.targets)
        assertEquals(1, plan.changedCount)
        val applied = (ProEffectActions.apply(plan, before) as ProActionApplication.Applied).document
        assertEquals(before.copy(layerTree = ProLayerTree(listOf(
            parent.copy(children = listOf(selected.copy(visible = false), sibling))))), applied)
        assertSame(first, applied.layers[0])
        assertSame(second, applied.layers[1])
        assertEquals(sibling, requireNotNull(applied.layerTree).node(sibling.id))
        assertFalse((requireNotNull(applied.layerTree).node(parent.id) as ProLayerNode.Group).visible)
    }

    @Test
    fun groupVisibilityRefusesLockedMixedWrongLevelAndInvalidOwnersAtomically() {
        val pass = ProGroupCompositing.PASS_THROUGH
        val first = photo(2, "First child", "content://fixture/first")
        val second = photo(3, "Second child", "content://fixture/second")
        val left = ProLayerNode.Group(id(41), "First group", listOf(ProLayerNode.Layer(id(2))), compositing = pass)
        val right = ProLayerNode.Group(id(42), "Second group", listOf(ProLayerNode.Layer(id(3))), compositing = pass)
        val before = document(first, second).copy(layerTree = ProLayerTree(listOf(left, right)))
        val action = ProEffectAction(id(99), "Hide groups", ProGroupVisibilityActionPattern(false))
        val selected = setOf(left.id, right.id)
        assertTrue(ProEffectActions.preflight(before, selected, action, ProEffectActionMode.APPEND) is
            ProActionPreflight.Declined)
        for (ids in listOf(emptySet(), setOf("not-an-id"), setOf(left.id, id(90)),
            setOf(left.id, id(3)), setOf(id(2)))) {
            assertTrue(ProEffectActions.preflight(before, ids, action) is ProActionPreflight.Declined)
        }
        assertNull(ProEffectActions.captureGroupVisibility(before, id(2)))
        assertNull(ProEffectActions.captureGroupVisibility(before, id(90)))
        assertNull(ProEffectActions.captureGroupVisibility(document(first, second), left.id))

        val lockedLeaf = before.copy(layerTree = ProLayerTree(listOf(left, right.copy(locked = true))))
        assertNull(ProEffectActions.captureGroupVisibility(lockedLeaf, right.id))
        rejected(lockedLeaf, selected, action, "Second group is locked")
        val lockedParent = before.copy(layerTree = ProLayerTree(listOf(
            ProLayerNode.Group(id(40), "Locked parent", listOf(left, right), locked = true, compositing = pass))))
        assertNull(ProEffectActions.captureGroupVisibility(lockedParent, left.id))
        rejected(lockedParent, selected, action, "First group is locked")
        val separateParents = before.copy(layerTree = ProLayerTree(listOf(
            ProLayerNode.Group(id(40), "Left parent", listOf(left), compositing = pass),
            ProLayerNode.Group(id(43), "Right parent", listOf(right), compositing = pass))))
        rejected(separateParents, selected, action, "sibling groups")
        val invalid = before.copy(layers = listOf(first))
        assertFalse(ProMath.valid(invalid))
        // Capture reads the Group's own flag; preflight rejects the invalid project.
        assertEquals(ProGroupVisibilityActionPattern(true), ProEffectActions.captureGroupVisibility(invalid, left.id))
        assertTrue(ProEffectActions.preflight(invalid, selected, action) is ProActionPreflight.Declined)
        val forged = ProEffectActionPlan(lockedLeaf, action, ProEffectActionMode.REPLACE, listOf(
            ProGroupVisibilityActionTarget(left.id, left.name, true, false),
            ProGroupVisibilityActionTarget(right.id, right.name, true, false)))
        assertTrue(ProEffectActions.apply(forged, lockedLeaf) is ProActionApplication.Declined)
        for (unchanged in listOf(before, lockedLeaf, lockedParent, separateParents)) {
            assertSame(first, unchanged.layers[0])
            assertSame(second, unchanged.layers[1])
            assertTrue((requireNotNull(unchanged.layerTree).node(left.id) as ProLayerNode.Group).visible)
            assertTrue((requireNotNull(unchanged.layerTree).node(right.id) as ProLayerNode.Group).visible)
        }
    }

    @Test
    fun showingGroupsChecksExactNativeAndConfiguredOutputScratch() {
        val pass = ProGroupCompositing.PASS_THROUGH
        val safeChild = ProLayer("", name = "Safe adjustment", kind = ProLayerKind.ADJUSTMENT,
            effect = ProPixelEffect.INVERT, layerId = id(2))
        val nestedChild = safeChild.copy(name = "Nested adjustment", layerId = id(3))
        val safe = ProLayerNode.Group(id(40), "Shown sibling", listOf(ProLayerNode.Layer(id(2))),
            opacity = .5f, compositing = pass)
        val nested = ProLayerNode.Group(id(42), "Nested half", listOf(ProLayerNode.Layer(id(3))),
            opacity = .5f, compositing = pass)
        val hidden = ProLayerNode.Group(id(41), "Hidden half", listOf(nested),
            opacity = .5f, compositing = pass, visible = false)
        val limit = ProPixelSize(2048, 2048)
        val oversized = ProPixelSize(2049, 2049)
        // Revealing the parent makes two partial pass-through backdrop copies coexist.
        // 2048² * 4 * 2 = 33,554,432 bytes; 2049² * 4 * 2 = 33,587,208 bytes.
        assertEquals(32L * 1024 * 1024, limit.pixelCount * 8)
        assertEquals(33_587_208L, oversized.pixelCount * 8)
        val before = document(safeChild, nestedChild).copy(canvasSize = limit,
            layerTree = ProLayerTree(listOf(safe, hidden)))
        val action = ProEffectAction(id(99), "Show groups", ProGroupVisibilityActionPattern(true))
        val selected = setOf(safe.id, hidden.id)
        assertTrue(ProMath.valid(before))
        val ready = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(2, ready.targets.size)
        assertEquals(1, ready.changedCount)
        val applied = (ProEffectActions.apply(ready, before) as ProActionApplication.Applied).document
        assertTrue(ProRaster.supportsGroupComposition(applied, limit))
        assertFalse(ProRaster.supportsGroupComposition(applied, oversized))
        val outputDecline = ProEffectActions.preflight(before, selected, action, exportSize = oversized) as
            ProActionPreflight.Declined
        assertTrue(outputDecline.message.contains("group rendering budget"))
        val larger = before.copy(canvasSize = oversized)
        assertTrue(ProMath.valid(larger))
        assertTrue(ProRaster.supportsGroupComposition(larger, oversized))
        val nativeDecline = ProEffectActions.preflight(larger, selected, action) as ProActionPreflight.Declined
        assertEquals(outputDecline.message, nativeDecline.message)
        val forged = ProEffectActionPlan(before, action, ProEffectActionMode.REPLACE, ready.targets, oversized)
        assertEquals(ProActionApplication.Declined(outputDecline.message), ProEffectActions.apply(forged, before))
        val shownLarge = applied.copy(canvasSize = oversized)
        val hide = ProEffectAction(id(98), "Hide group", ProGroupVisibilityActionPattern(false))
        val hidePlan = (ProEffectActions.preflight(shownLarge, setOf(hidden.id), hide) as ProActionPreflight.Ready).plan
        assertEquals(ProActionApplication.Applied(larger), ProEffectActions.apply(hidePlan, shownLarge))
        assertFalse((requireNotNull(before.layerTree).node(hidden.id) as ProLayerNode.Group).visible)
        assertEquals(before.layers, applied.layers)
    }


    @Test
    fun groupAppearanceCapturesOwnOpacityAndReplaysEffectsAtomicallyWithIndependentIds() {
        val donor = photo(1, "Source child", "content://fixture/appearance-source").copy(opacity = .8f)
        val sourceEffects = listOf(
            ProEffectInstance(id(11), ProPixelEffect.INVERT, .5f, 197, true),
            ProEffectInstance(id(12), ProPixelEffect.THRESHOLD, amount, 81, false))
        val sourceGroup = ProLayerNode.Group(id(40), "Appearance source", listOf(ProLayerNode.Layer(id(1))),
            opacity = amount, effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(40)), sourceEffects))
        val training = document(donor).copy(layerTree = ProLayerTree(listOf(sourceGroup)))
        val capture = ProEffectActions.capture(training, sourceGroup.id)
        val pattern = requireNotNull(ProEffectActions.captureGroupAppearance(training, sourceGroup.id, capture))
        assertEquals(amount.toRawBits(), pattern.opacity.toRawBits())
        assertEquals(ProEffectScope.GROUP_OUTPUT, pattern.scope)
        assertEquals(sourceEffects.map(ProPortableEffect::from), pattern.effects.effects)
        assertNull(ProEffectActions.captureGroupAppearance(training, sourceGroup.id, null))
        assertNull(ProEffectActions.captureGroupAppearance(training, id(1), capture))

        val first = photo(2, "First child", "content://fixture/first").copy(
            edits = EditDocument(quarterTurns = 1), opacity = .7f, blend = ProBlend.MULTIPLY)
        val second = photo(3, "Second child", "content://fixture/second").copy(visible = false)
        val witness = photo(4, "Unselected child", "content://fixture/witness")
        val mask = ProGroupMask(id(80), id(41), size, ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(0.0, .25, .75, 1.0)))))
        val leftStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(41)),
            sourceEffects.mapIndexed { index, effect -> effect.copy(id = id(21 + index)) })
        // Hidden Groups keep model-only validation independent from Android Rect; mounted
        // coverage separately proves these same ordered settings on visible Group output.
        val left = ProLayerNode.Group(id(41), "Opacity only", listOf(ProLayerNode.Layer(id(2), locked = true)),
            opacity = .2f, visible = false, mask = mask, effectStack = leftStack)
        val right = ProLayerNode.Group(id(42), "Effects and opacity", listOf(ProLayerNode.Layer(id(3))),
            opacity = .8f, visible = false)
        val untouched = ProLayerNode.Group(id(43), "Unselected", listOf(ProLayerNode.Layer(id(4))), visible = false)
        val before = document(first, second, witness).copy(layerTree = ProLayerTree(listOf(left, right, untouched)))
        val action = ProEffectAction(id(99), "Group appearance", pattern)
        val selected = setOf(right.id, left.id)
        assertTrue(ProMath.valid(before))
        val plan = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(listOf(left.id, right.id), plan.targets.map { it.id })
        assertEquals(2, plan.changedCount)
        assertFalse((plan.targets[0] as ProGroupAppearanceTarget).effectTarget.changes)
        assertTrue((plan.targets[0] as ProGroupAppearanceTarget).opacity.changes)
        assertTrue((plan.targets[1] as ProGroupAppearanceTarget).effectTarget.changes)
        var nextId = 71
        val result = (ProEffectActions.apply(plan, before) { id(nextId++) } as ProActionApplication.Applied).document
        assertEquals(73, nextId)
        val changedLeft = requireNotNull(result.layerTree).node(left.id) as ProLayerNode.Group
        val changedRight = requireNotNull(result.layerTree).node(right.id) as ProLayerNode.Group
        assertEquals(left.copy(opacity = amount), changedLeft)
        assertSame(leftStack, changedLeft.effectStack)
        assertSame(mask, changedLeft.mask)
        assertEquals(listOf(id(71), id(72)), requireNotNull(changedRight.effectStack).effects.map { it.id })
        assertEquals(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, right.id), changedRight.effectStack?.owner)
        assertEquals(pattern.effects.effects, requireNotNull(changedRight.effectStack).effects.map(ProPortableEffect::from))
        assertEquals(right, changedRight.copy(opacity = right.opacity, effectStack = right.effectStack))
        assertEquals(untouched, requireNotNull(result.layerTree).node(untouched.id))
        before.layers.zip(result.layers).forEach { (old, next) -> assertSame(old, next) }
        assertEquals(sourceGroup, requireNotNull(training.layerTree).node(sourceGroup.id))
        assertSame(donor, training.layers.single())
        val repeated = (ProEffectActions.preflight(result, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(0, repeated.changedCount)
        assertSame(ProActionApplication.Unchanged, ProEffectActions.apply(repeated, result) {
            error("Unchanged appearance cannot allocate new effect identities.")
        })
        assertTrue(ProEffectActions.apply(plan, before.copy()) is ProActionApplication.Declined)
        assertTrue(ProEffectActions.apply(plan, result) is ProActionApplication.Declined)
    }

    @Test
    fun groupAppearanceRefusesMixedLockedMaskedAndFeatureLosingSelectionsWithoutPartialOpacity() {
        val first = photo(2, "First", "content://fixture/first")
        val second = photo(3, "Second", "content://fixture/second")
        val left = ProLayerNode.Group(id(41), "First group", listOf(ProLayerNode.Layer(id(2))), visible = false)
        val right = ProLayerNode.Group(id(42), "Second group", listOf(ProLayerNode.Layer(id(3))), visible = false)
        val before = document(first, second).copy(layerTree = ProLayerTree(listOf(left, right)))
        val effects = ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT,
            listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true)))
        val action = ProEffectAction(id(99), "Group appearance", ProGroupAppearanceActionPattern(.4f, effects))
        val selected = setOf(left.id, right.id)
        assertTrue(ProEffectActions.preflight(before, selected, action, ProEffectActionMode.APPEND) is ProActionPreflight.Declined)
        rejected(before, setOf(left.id, id(3)), action, "sibling groups")
        rejected(before.copy(layerTree = ProLayerTree(listOf(left, right.copy(locked = true)))),
            selected, action, "Second group is locked")
        val pass = right.copy(compositing = ProGroupCompositing.PASS_THROUGH)
        val mixed = before.copy(layerTree = ProLayerTree(listOf(left, pass)))
        rejected(mixed, selected, action, "Isolated")
        assertNull(ProEffectActions.captureGroupAppearance(mixed, pass.id, ProActionCapture.Ready(effects)))
        val separate = before.copy(layerTree = ProLayerTree(listOf(
            ProLayerNode.Group(id(40), "Left parent", listOf(left), visible = false),
            ProLayerNode.Group(id(43), "Right parent", listOf(right), visible = false))))
        rejected(separate, selected, action, "sibling groups")
        val ancestor = before.copy(layerTree = ProLayerTree(listOf(
            ProLayerNode.Group(id(40), "Locked parent", listOf(left, right), locked = true, visible = false))))
        rejected(ancestor, selected, action, "locked")

        val mask = ProGroupMask(id(80), right.id, size, ProCompoundSelection(listOf(
            ProSelectionOperation(ProSelectionCombine.REPLACE,
                ProSelectionShape.Rectangle(.1, .2, .8, .9)))))
        val maskedEffect = ProEffectInstance(id(21), ProPixelEffect.INVERT, maskId = mask.id, groupMask = mask)
        val maskedRight = right.copy(effectStack = ProEffectStack(
            ProEffectOwner(ProEffectScope.GROUP_OUTPUT, right.id), listOf(maskedEffect)))
        val masked = before.copy(layerTree = ProLayerTree(listOf(left, maskedRight)))
        rejected(masked, selected, action, "masked effect")
        assertTrue(ProEffectActions.capture(masked, right.id) is ProActionCapture.Declined)
        assertNull(ProEffectActions.captureGroupAppearance(masked, right.id, ProActionCapture.Ready(effects)))
        val rangedRight = right.copy(effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, right.id),
            listOf(ProEffectInstance(id(22), ProPixelEffect.INVERT,
                brightnessRange = ProEffectBrightnessRange(32, 224, 8)))))
        rejected(before.copy(layerTree = ProLayerTree(listOf(left, rangedRight))), selected, action, "effect range")
        val shadowRight = right.copy(effectStack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, right.id),
            listOf(ProEffectInstance(id(23), ProPixelEffect.NONE,
                ProGroupShadow.amount(8), groupShadow = true))))
        rejected(before.copy(layerTree = ProLayerTree(listOf(left, shadowRight))), selected, action, "spatial or masked")

        val plan = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        val duplicate = ProEffectActions.apply(plan, before) { id(24) } as ProActionApplication.Declined
        assertTrue(duplicate.message.contains("unique"))
        for (unchanged in listOf(before, mixed, separate, ancestor, masked)) {
            assertEquals(1f, (requireNotNull(unchanged.layerTree).node(left.id) as ProLayerNode.Group).opacity)
            assertEquals(1f, (requireNotNull(unchanged.layerTree).node(right.id) as ProLayerNode.Group).opacity)
            assertSame(first, unchanged.layers[0])
            assertSame(second, unchanged.layers[1])
        }
        assertSame(mask, maskedRight.effectStack?.effects?.single()?.groupMask)
        assertNull(left.effectStack)
        assertNull(right.effectStack)
    }

    @Test
    fun groupAppearanceKeepsExactOpacityAndScopeBoundsAndTheWholeDocumentEffectLimit() {
        val effects = ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT,
            listOf(ProPortableEffect(ProPixelEffect.INVERT, .5f, 255, true)))
        for (invalid in listOf(-0.0f, -.01f, 1.01f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { ProGroupAppearanceActionPattern(invalid, effects) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProGroupAppearanceActionPattern(.5f, ProEffectActionPattern(ProEffectScope.LAYER_CONTENT, effects.effects))
        }
        val photos = (1..5).map { photo(it, "Child $it", "content://fixture/$it") }
        val groups = (1..5).map { index ->
            val owner = ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(40 + index))
            val stack = if (index == 5) null else ProEffectStack(owner, List(ProEffectStack.MAX_EFFECTS) { position ->
                ProEffectInstance(id(100 + index * 16 + position), ProPixelEffect.GRAYSCALE, enabled = false)
            })
            ProLayerNode.Group(owner.id, "Group $index", listOf(ProLayerNode.Layer(id(index))),
                visible = false, effectStack = stack)
        }
        val before = document(*photos.toTypedArray()).copy(layerTree = ProLayerTree(groups))
        assertTrue(ProMath.valid(before))
        val action = ProEffectAction(id(99), "Bounded appearance", ProGroupAppearanceActionPattern(amount, effects))
        rejected(before, setOf(groups.last().id), action, "effects limit")
        val selected = setOf(groups.first().id, groups.last().id)
        val plan = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(listOf(16, 0), plan.targets.map { (it as ProGroupAppearanceTarget).effectTarget.existingCount })
        var nextId = 1000
        val result = (ProEffectActions.apply(plan, before) { id(nextId++) } as ProActionApplication.Applied).document
        assertEquals(50, result.effectInstanceCount())
        assertEquals(64, before.effectInstanceCount())
        assertTrue(ProMath.valid(result))
    }

    @Test
    fun groupAppearanceChecksFinalNativeAndExportScratchWhenUnchangedEffectsBecomeVisible() {
        val adjustment = ProLayer("", name = "Adjustment", kind = ProLayerKind.ADJUSTMENT,
            effect = ProPixelEffect.INVERT, layerId = id(2))
        val clip = photo(3, "Hidden clip", "content://fixture/clip").copy(visible = false)
        val nested = ProLayerNode.Group(id(41), "Half backdrop", listOf(ProLayerNode.Layer(id(2))),
            opacity = .5f, compositing = ProGroupCompositing.PASS_THROUGH)
        val stack = ProEffectStack(ProEffectOwner(ProEffectScope.GROUP_OUTPUT, id(40)),
            listOf(ProEffectInstance(id(21), ProPixelEffect.INVERT)))
        val target = ProLayerNode.Group(id(40), "Zero isolated", listOf(nested), opacity = 0f, effectStack = stack)
        val limit = ProPixelSize(2048, 2048)
        val oversized = ProPixelSize(2049, 2049)
        // The existing clip binding disables the regional-photo shortcut without allocating
        // Android Rect in this model test. Activating the isolated Group retains its surface
        // together with the nested half-opacity pass-through backdrop: 2 * width * height * 4.
        val before = document(adjustment, clip).copy(canvasSize = limit, layerTree = ProLayerTree(listOf(
            target, ProLayerNode.Layer(id(3), clippingBase = target.id))))
        assertTrue(ProMath.valid(before))
        assertEquals(32L * 1024 * 1024, limit.pixelCount * 8)
        assertEquals(33_587_208L, oversized.pixelCount * 8)
        val effects = ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT, stack.effects.map(ProPortableEffect::from))
        val action = ProEffectAction(id(99), "Activate appearance", ProGroupAppearanceActionPattern(.5f, effects))
        val plan = (ProEffectActions.preflight(before, setOf(target.id), action) as ProActionPreflight.Ready).plan
        assertFalse((plan.targets.single() as ProGroupAppearanceTarget).effectTarget.changes)
        val shown = (ProEffectActions.apply(plan, before) {
            error("Opacity-only change must retain the existing effect instances.")
        } as ProActionApplication.Applied).document
        assertSame(stack, (requireNotNull(shown.layerTree).node(target.id) as ProLayerNode.Group).effectStack)
        assertTrue(ProRaster.supportsGroupComposition(shown, limit))
        assertFalse(ProRaster.supportsGroupComposition(shown, oversized))
        val reason = "The resulting group appearance exceeds the group rendering budget."
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(
            before, setOf(target.id), action, exportSize = oversized))
        val larger = before.copy(canvasSize = oversized)
        assertTrue(ProRaster.supportsGroupComposition(larger, oversized))
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(larger, setOf(target.id), action))
        val forced = ProEffectActionPlan(before, action, ProEffectActionMode.REPLACE, plan.targets, oversized)
        assertEquals(ProActionApplication.Declined(reason), ProEffectActions.apply(forced, before))

        // A single combined replacement may release the old graph's scratch while changing
        // its portable effects. No intermediate positive-opacity stack is committed or gated.
        val shadow = ProEffectActionPattern(ProEffectScope.GROUP_OUTPUT, listOf(
            ProPortableEffect(ProPixelEffect.NONE, ProGroupShadow.amount(8), 255, true, shadowSoftness = 0)))
        val hide = ProEffectAction(id(98), "Release appearance", ProGroupAppearanceActionPattern(0f, shadow))
        val shownLarge = shown.copy(canvasSize = oversized)
        val hidePlan = (ProEffectActions.preflight(shownLarge, setOf(target.id), hide,
            exportSize = oversized) as ProActionPreflight.Ready).plan
        val hidden = (ProEffectActions.apply(hidePlan, shownLarge) { id(22) } as ProActionApplication.Applied).document
        val hiddenGroup = requireNotNull(hidden.layerTree).node(target.id) as ProLayerNode.Group
        assertEquals(0f, hiddenGroup.opacity)
        assertEquals(shadow.effects, requireNotNull(hiddenGroup.effectStack).effects.map(ProPortableEffect::from))
        assertTrue(ProRaster.supportsGroupComposition(hidden, oversized))
        assertEquals(0f, (requireNotNull(before.layerTree).node(target.id) as ProLayerNode.Group).opacity)
        assertSame(stack, (requireNotNull(before.layerTree).node(target.id) as ProLayerNode.Group).effectStack)
        assertEquals(before.layers, hidden.layers)
    }

    @Test
    fun photoBlendOpacityCapturesWithoutEffectsAndKeepsEachIndependentDestinationStack() {
        val donor = photo(1, "Effect-free donor", "content://fixture/donor")
            .copy(blend = ProBlend.MULTIPLY, opacity = amount)
        val training = document(donor)
        assertNull(donor.effectStack)
        assertTrue(ProEffectActions.capture(training, id(1)) is ProActionCapture.Declined)
        val pattern = requireNotNull(ProEffectActions.capturePhotoBlendOpacity(training, id(1)))
        assertEquals(ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, amount), pattern)
        assertEquals(ProEffectScope.LAYER_CONTENT, pattern.scope)
        val action = ProEffectAction(id(99), "Blend and opacity", pattern)

        val source = ProMaskSourceRef("a".repeat(64), 32L, size)
        val firstPhoto = photo(2, "Masked destination", "content://fixture/first").copy(
            x = .3f, y = .4f, scale = .6f, visible = false, opacity = .8f,
            edits = EditDocument(quarterTurns = 1),
            mask = ProSelection(ProSelectionKind.RECTANGLE))
        val invert = ProEffectInstance(id(12), ProPixelEffect.INVERT)
        val mask = ProPaintedEffectMask(id(13), invert.id, id(2),
            requireNotNull(firstPhoto.nativePlacementId), source)
        val first = withEffects(firstPhoto, listOf(invert.copy(maskId = mask.id, paintedMask = mask),
            ProEffectInstance(id(14), ProPixelEffect.GRAYSCALE, .25f, enabled = false)))
        val second = withEffects(photo(3, "Distinct destination", "content://fixture/second")
            .copy(blend = ProBlend.SCREEN, opacity = .2f),
            listOf(ProEffectInstance(id(15), ProPixelEffect.THRESHOLD, .75f)))
        val sibling = withEffects(photo(4, "Unselected", "content://fixture/untouched")
            .copy(blend = ProBlend.OVERLAY, opacity = .4f),
            listOf(ProEffectInstance(id(16), ProPixelEffect.POSTERIZE, .2f)))
        val tree = ProLayerTree(listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3)),
            ProLayerNode.Layer(id(4))))
        val before = document(first, second, sibling).copy(layerTree = tree)
        assertTrue(ProMath.valid(before))
        val plan = (ProEffectActions.preflight(before, setOf(id(3), id(2)), action) as ProActionPreflight.Ready).plan
        assertEquals(listOf(
            ProPhotoBlendOpacityTarget(ProBlendActionTarget(id(2), first.name, ProBlend.NORMAL, ProBlend.MULTIPLY),
                ProOpacityActionTarget(id(2), first.name, .8f, amount)),
            ProPhotoBlendOpacityTarget(ProBlendActionTarget(id(3), second.name, ProBlend.SCREEN, ProBlend.MULTIPLY),
                ProOpacityActionTarget(id(3), second.name, .2f, amount))), plan.targets)
        assertEquals(2, plan.changedCount)
        val after = (ProEffectActions.apply(plan, before) {
            error("A blend and opacity action must not replace or allocate effects.")
        } as ProActionApplication.Applied).document
        assertEquals(before.copy(layers = listOf(first.copy(blend = pattern.blend, opacity = amount),
            second.copy(blend = pattern.blend, opacity = amount), sibling)), after)
        assertSame(tree, after.layerTree)
        assertSame(first.effectStack, after.layers[0].effectStack)
        assertSame(second.effectStack, after.layers[1].effectStack)
        assertSame(mask, after.layers[0].effectStack?.effects?.first()?.paintedMask)
        assertSame(first.mask, after.layers[0].mask)
        assertSame(sibling, after.layers.last())
        assertEquals(before.layers.map { it.uri to it.nativePlacementId },
            after.layers.map { it.uri to it.nativePlacementId })
        assertSame(donor, training.layers.single())
        assertNull(training.layers.single().effectStack)
    }

    @Test
    fun photoBlendOpacityReviewsBothValuesAndCommitsOneUndoableEditWithoutRepeatingNoOps() {
        val matched = photo(1, "Already matched", "content://fixture/matched")
            .copy(blend = ProBlend.MULTIPLY, opacity = amount)
        val opacityOnly = photo(2, "Opacity differs", "content://fixture/opacity").copy(blend = ProBlend.MULTIPLY)
        val blendOnly = photo(3, "Blend differs", "content://fixture/blend").copy(opacity = amount)
        val before = document(matched, opacityOnly, blendOnly)
        val action = ProEffectAction(id(99), "Both settings", ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, amount))
        val selected = setOf(id(1), id(2), id(3))
        val plan = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        val targets = plan.targets.filterIsInstance<ProPhotoBlendOpacityTarget>()
        assertEquals(3, targets.size)
        assertEquals(listOf(false, false, true), targets.map { it.blend.changes })
        assertEquals(listOf(false, true, false), targets.map { it.opacity.changes })
        assertEquals(2, plan.changedCount)
        val after = (ProEffectActions.apply(plan, before) as ProActionApplication.Applied).document
        assertSame(matched, after.layers[0])
        assertEquals(listOf(ProBlend.MULTIPLY, ProBlend.MULTIPLY, ProBlend.MULTIPLY), after.layers.map { it.blend })
        assertEquals(listOf(amount, amount, amount), after.layers.map { it.opacity })

        val history = ProHistory().checkpoint(before, after)
        assertEquals(1, history.undo.size)
        assertTrue(history.redo.isEmpty())
        val (undone, withRedo) = requireNotNull(history.undo(after))
        assertEquals(before, undone)
        assertTrue(withRedo.undo.isEmpty())
        assertEquals(1, withRedo.redo.size)
        val (redone, restored) = requireNotNull(withRedo.redo(undone))
        assertEquals(after, redone)
        assertEquals(1, restored.undo.size)
        assertTrue(restored.redo.isEmpty())
        val repeated = (ProEffectActions.preflight(after, selected, action) as ProActionPreflight.Ready).plan
        assertEquals(3, repeated.targets.size)
        assertEquals(0, repeated.changedCount)
        assertSame(ProActionApplication.Unchanged, ProEffectActions.apply(repeated, after))
        assertSame(restored, restored.checkpoint(after, after))
        assertTrue(ProEffectActions.apply(plan, before.copy()) is ProActionApplication.Declined)
        assertTrue(ProEffectActions.apply(plan, after) is ProActionApplication.Declined)
    }

    @Test
    fun photoBlendOpacityRefusesInvalidLockedAndIncompatibleTargetsWithoutPartialSettings() {
        for (invalid in listOf(-0.0f, -.01f, 1.01f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, invalid)
            }
        }
        val first = photo(2, "First", "content://fixture/first")
        val second = photo(3, "Second", "content://fixture/second")
        val before = document(first, second)
        val action = ProEffectAction(id(99), "Both settings", ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, .5f))
        val selected = setOf(id(2), id(3))
        assertEquals(ProActionPreflight.Declined("This action sets photo blend and opacity together."),
            ProEffectActions.preflight(before, selected, action, ProEffectActionMode.APPEND))
        rejected(before, emptySet(), action, "Select compatible native layers")
        rejected(before, setOf("invalid"), action, "Select compatible native layers")
        rejected(before, setOf(id(2), id(8)), action, "only native photo layers")
        val locked = before.copy(layerTree = ProLayerTree(listOf(ProLayerNode.Layer(id(2)),
            ProLayerNode.Layer(id(3), locked = true))))
        rejected(locked, selected, action, "Second is locked")
        assertNull(ProEffectActions.capturePhotoBlendOpacity(locked, id(3)))
        val ancestor = before.copy(layerTree = ProLayerTree(listOf(ProLayerNode.Group(id(40), "Locked parent",
            listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3))), locked = true))))
        rejected(ancestor, selected, action, "First is locked")
        assertNull(ProEffectActions.capturePhotoBlendOpacity(ancestor, id(2)))
        val adjustment = ProLayer("", name = "Grade", kind = ProLayerKind.ADJUSTMENT, layerId = id(7))
        rejected(document(first, adjustment), setOf(id(2), id(7)), action, "only native photo layers")
        assertNull(ProEffectActions.capturePhotoBlendOpacity(document(adjustment), id(7)))
        val unbound = ProLayer("content://fixture/legacy", name = "Legacy", layerId = id(8))
        rejected(document(first, unbound), setOf(id(2), id(8)), action, "identified native photo source")
        assertNull(ProEffectActions.capturePhotoBlendOpacity(document(unbound), id(8)))
        assertNull(ProEffectActions.capturePhotoBlendOpacity(before, id(8)))
        val forged = ProEffectActionPlan(locked, action, ProEffectActionMode.REPLACE, listOf(
            ProPhotoBlendOpacityTarget(ProBlendActionTarget(id(2), first.name, ProBlend.NORMAL, ProBlend.MULTIPLY),
                ProOpacityActionTarget(id(2), first.name, 1f, .5f)),
            ProPhotoBlendOpacityTarget(ProBlendActionTarget(id(3), second.name, ProBlend.NORMAL, ProBlend.MULTIPLY),
                ProOpacityActionTarget(id(3), second.name, 1f, .5f))))
        assertTrue(ProEffectActions.apply(forged, locked) is ProActionApplication.Declined)
        for (unchanged in listOf(before, locked, ancestor)) {
            assertSame(first, unchanged.layers[0])
            assertSame(second, unchanged.layers[1])
            assertTrue(unchanged.layers.all { it.blend == ProBlend.NORMAL && it.opacity == 1f })
        }
    }

    @Test
    fun photoBlendOpacityChecksTheFinalNativeAndExportScratchWithoutAnIntermediateCommit() {
        val feathered = photo(2, "Zero Feather", "content://fixture/first").copy(opacity = 0f,
            mask = ProSelection(ProSelectionKind.RECTANGLE, feather = .05f))
        val other = photo(3, "Zero sibling", "content://fixture/second").copy(opacity = 0f)
        val parent = ProLayerNode.Group(id(40), "Half parent",
            listOf(ProLayerNode.Layer(id(2)), ProLayerNode.Layer(id(3))), opacity = .5f,
            compositing = ProGroupCompositing.PASS_THROUGH)
        val before = document(feathered, other).copy(canvasSize = ProPixelSize(1024, 1024),
            layerTree = ProLayerTree(listOf(parent)))
        val action = ProEffectAction(id(99), "Blend and opacity",
            ProPhotoBlendOpacityActionPattern(ProBlend.MULTIPLY, .5f))
        val selected = setOf(id(2), id(3))
        assertTrue(ProMath.valid(before))
        val ready = (ProEffectActions.preflight(before, selected, action) as ProActionPreflight.Ready).plan
        val shown = (ProEffectActions.apply(ready, before) as ProActionApplication.Applied).document
        assertTrue(shown.layers.all { it.blend == ProBlend.MULTIPLY && it.opacity == .5f })
        // Partial parent, feather bitmap and isolated photo surface coexist: 3 * width * height * 4.
        assertTrue(ProRaster.supportsGroupComposition(shown, ProPixelSize(1024, 1024)))
        assertFalse(ProRaster.supportsGroupComposition(shown, ProPixelSize(1700, 1700)))
        val reason = "The resulting photo blend and opacity exceed the group rendering budget."
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(
            before, selected, action, exportSize = ProPixelSize(1700, 1700)))
        val larger = before.copy(canvasSize = ProPixelSize(1700, 1700))
        assertTrue(ProRaster.supportsGroupComposition(larger, requireNotNull(larger.canvasSize)))
        assertEquals(ProActionPreflight.Declined(reason), ProEffectActions.preflight(larger, selected, action))
        val forged = ProEffectActionPlan(before, action, ProEffectActionMode.REPLACE, ready.targets, ProPixelSize(1700, 1700))
        assertEquals(ProActionApplication.Declined(reason), ProEffectActions.apply(forged, before))
        assertSame(feathered, before.layers[0])
        assertSame(other, before.layers[1])
        assertTrue(before.layers.all { it.blend == ProBlend.NORMAL && it.opacity == 0f })
    }

    private fun rejected(document: ProDocument, ids: Set<String>, action: ProEffectAction, reason: String) {
        val result = ProEffectActions.preflight(document, ids, action)
        assertTrue(result is ProActionPreflight.Declined)
        assertTrue((result as ProActionPreflight.Declined).message.contains(reason))
    }

    private fun photo(number: Int, name: String, uri: String): ProLayer =
        ProLayer(uri, name = name, layerId = id(number), aspect = size.aspect, sourceSize = size,
            sourcePlacement = ProSourcePlacement(id(number + 500), .5f, .5f, 1f))

    private fun withEffects(layer: ProLayer, effects: List<ProEffectInstance>): ProLayer =
        layer.copy(effectStack = ProEffectStack(requireNotNull(layer.effectOwner()), effects))

    private fun document(vararg layers: ProLayer) =
        ProDocument(layers.toList(), background = ProBackground.TRANSPARENT, canvasSize = size)

    private fun id(n: Int) = "50000000-0000-4000-8000-" + n.toString().padStart(12, '0')
}
