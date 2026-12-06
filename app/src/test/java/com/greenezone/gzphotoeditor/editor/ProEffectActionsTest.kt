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
