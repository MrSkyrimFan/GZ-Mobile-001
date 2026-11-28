package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProLayerIdentityHistoryTest {
    private val originalSave = NamedProjectRef(ProjectKind.PRO,
        "12345678-1234-4123-8123-123456789a01", "Original name", "0".repeat(64))
    private val work = ProSaveTarget(workId = 3L, name = originalSave.name, savedRef = originalSave,
        nativeOwnerId = "owner-a/3")
    private val retainedId = "12345678-1234-4123-8123-123456789abc"
    private val addedId = "12345678-1234-4123-8123-123456789abd"

    @Test fun mixedSnapshotRebuildFollowsLayerIdAcrossReorderAndSaveAs() {
        val legacy = shape()
        val identified = legacy.copy(layerId = retainedId)
        val restored = entry(listOf(legacy, identified, legacy.copy()), selected = 0)
        // Separately rebuilt records model decode: no object is shared between snapshots.
        val copySave = originalSave.copy(id = "12345678-1234-4123-8123-123456789a02",
            name = "Save As", version = "1".repeat(64))
        val current = entry(listOf(legacy.copy(), legacy.copy(), identified.copy()), selected = 2,
            target = work.copy(name = copySave.name, savedRef = copySave))
        assertNotSame(identified, current.document.layers[2])
        assertEquals(1, restored.selectionAfter(current))
    }

    @Test fun matchingIdInAnotherWorkOrNativeOwnerCannotRedirectRestoredSelection() {
        val identified = shape().copy(layerId = retainedId)
        val restored = entry(listOf(shape("Saved selection"), identified), selected = 0)
        val otherWork = entry(listOf(identified.copy()), selected = 0, target = work.copy(workId = 4L))
        val otherOwner = entry(listOf(identified.copy()), selected = 0,
            target = work.copy(nativeOwnerId = "owner-b/3"))
        assertEquals(0, restored.selectionAfter(otherWork))
        assertEquals(0, restored.selectionAfter(otherOwner))
    }

    @Test fun undoOfCreationUsesThePriorSnapshotsSavedSelection() {
        val original = shape().copy(layerId = retainedId)
        val previous = entry(listOf(shape("Earlier layer"), original), selected = 1)
        val afterCreation = entry(previous.document.layers + shape("New shape").copy(layerId = addedId), selected = 2)
        assertEquals(1, previous.selectionAfter(afterCreation))
    }

    @Test fun missingModernIdDoesNotFallBackToAnOldPlacement() {
        val placement = ProSourcePlacement("placement", .5f, .5f, 1f)
        val legacyImage = ProLayer("content://test/original", name = "Old photo", sourcePlacement = placement)
        val restored = entry(listOf(legacyImage, shape("Saved selection")), selected = 1)
        val current = entry(listOf(legacyImage.copy(layerId = addedId)), selected = 0)
        assertEquals(1, restored.selectionAfter(current))
    }

    @Test fun identicalLegacyRowsUseSavedSlotEvenWhenOneReferenceAppearsTwice() {
        val legacy = shape()
        val restored = entry(listOf(legacy, legacy.copy()), selected = 1)
        val separatelyDecoded = entry(listOf(legacy.copy(), legacy.copy()), selected = 0)
        assertEquals(restored.document, separatelyDecoded.document)
        assertNotSame(legacy, separatelyDecoded.document.layers[0])
        assertEquals(1, restored.selectionAfter(separatelyDecoded))

        val repeatedReference = entry(listOf(legacy, legacy), selected = 1)
        val current = entry(listOf(legacy), selected = 0)
        assertEquals(1, repeatedReference.selectionAfter(current))
    }

    @Test fun uniqueLegacyImagePlacementStillFollowsSelectionWithinTheSameWork() {
        val image = ProLayer("content://test/original", name = "Photo",
            sourcePlacement = ProSourcePlacement("placement", .5f, .5f, 1f))
        val restored = entry(listOf(shape("Saved selection"), image), selected = 0)
        val current = entry(listOf(image.copy(name = "Renamed photo")), selected = 0)
        assertEquals(1, restored.selectionAfter(current))
    }

    @Test fun flatSnapshotValidationAllowsMixedRowsAndRejectsDuplicateOrInvalidIds() {
        val identified = shape().copy(layerId = retainedId)
        val legacy = shape()
        val mixed = ProDocument(layers = listOf(legacy, identified))
        assertTrue(ProMath.valid(mixed))
        assertEquals(1, mixed.indexOfLayerId(retainedId))

        val repeatedId = mixed.copy(layers = mixed.layers + identified.copy(name = "Duplicate ID"))
        assertFalse(ProMath.valid(repeatedId))
        assertEquals(-1, repeatedId.indexOfLayerId(retainedId))
        for (badId in listOf("", "none", retainedId.uppercase(), "00000000-0000-0000-0000-000000000000")) {
            assertFalse(ProMath.valid(ProDocument(layers = listOf(identified.copy(layerId = badId)))))
        }

        val duplicate = identified.withNewLayerId()
        val duplicateId = requireNotNull(duplicate.layerId)
        assertNotEquals(retainedId, duplicateId)
        assertEquals(identified.copy(layerId = duplicateId), duplicate)
        val duplicated = mixed.copy(layers = mixed.layers + duplicate)
        assertEquals(2, duplicated.indexOfLayerId(duplicateId))
        assertTrue(ProMath.valid(duplicated))
    }

    private fun entry(layers: List<ProLayer>, selected: Int, target: ProSaveTarget = work) =
        ProHistoryEntry(ProDocument(layers = layers), selectedLayer = selected, saveTarget = target)

    private fun shape(name: String = "Repeated shape") = ProLayer(
        uri = "", name = name, kind = ProLayerKind.SHAPE,
        edits = EditDocument(creative = CreativeDocument(shapes = listOf(ShapeOverlay())))
    )
}
