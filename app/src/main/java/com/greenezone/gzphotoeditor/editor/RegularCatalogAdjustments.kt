package com.greenezone.gzphotoeditor.editor

import java.util.UUID

/** Copies compatible adjustment groups between saved Catalog revisions. */
internal object RegularCatalogAdjustments {
    enum class Scope(val label: String) { LIGHT("Light"), COLOR("Color"), CURVES("Curves") }

    data class Anchor(val itemId: UUID, val itemVersion: Long, val assetId: UUID, val revisionId: UUID) {
        companion object {
            fun of(item: RegularCatalog.Item) = Anchor(item.id, item.version, item.sourceAssetId, item.head.id)
        }
    }

    data class Destination(val anchor: Anchor, val newRevisionId: UUID)

    fun canSync(catalog: RegularCatalog, source: RegularCatalog.Item, target: RegularCatalog.Item): Boolean {
        val sourceAsset = catalog.sourceAsset(source.sourceAssetId) ?: return false
        val targetAsset = catalog.sourceAsset(target.sourceAssetId) ?: return false
        if (sourceAsset.precisionFormat == null) return targetAsset.precisionFormat == null
        val inputProfile = sourceAsset.png16Profile ?: return false
        return targetAsset.png16Profile == inputProfile &&
            source.head.document().precisionProfile == target.head.document().precisionProfile
    }

    /**
     * All destination recipes are prepared in immutable snapshots. The caller publishes the
     * final snapshot with the single existing Catalog CAS, or preserves every prior revision.
     */
    fun sync(
        catalog: RegularCatalog,
        source: Anchor,
        destinations: List<Destination>,
        scopes: Set<Scope>,
        checkActive: () -> Unit = {}
    ): RegularCatalog.Update {
        if (scopes.isEmpty() || destinations.size !in 1..RegularCatalog.MAX_ITEMS ||
            destinations.any { it.anchor.itemId == source.itemId } ||
            destinations.map { it.anchor.itemId }.distinct().size != destinations.size) {
            return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_RECIPE)
        }
        if (destinations.map { it.newRevisionId }.distinct().size != destinations.size)
            return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.ID_COLLISION)

        val original = catalog.item(source.itemId)
        if (original == null || Anchor.of(original) != source)
            return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
        val sourceDocument = original.head.document()
        val native = catalog.sourceAsset(original.sourceAssetId)?.png16Profile != null
        var updated = catalog
        for ((anchor, newRevision) in destinations) {
            checkActive()
            val item = catalog.item(anchor.itemId)
            if (item == null || Anchor.of(item) != anchor)
                return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
            if (!canSync(catalog, original, item)) {
                return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_RECIPE)
            }
            val target = item.head.document()
            val next = if (native) projectDevelop(sourceDocument, target, scopes)
                else target.copy(grade = project(sourceDocument.grade, target.grade, scopes))
            when (val result = updated.edit(item.id, item.version, newRevision, next)) {
                is RegularCatalog.Update.Accepted -> updated = result.catalog
                is RegularCatalog.Update.Rejected -> return result
            }
        }
        checkActive()
        return RegularCatalog.Update.Accepted(updated)
    }

    private fun projectDevelop(source: EditDocument, target: EditDocument, scopes: Set<Scope>): EditDocument {
        var next = target
        if (Scope.LIGHT in scopes) {
            next = next.copy(grade = next.grade.copy(exposure = source.grade.exposure),
                precisionTone = source.precisionTone)
        }
        if (Scope.COLOR in scopes) {
            next = next.copy(precisionSaturation = source.precisionSaturation,
                precisionColorMixer = source.precisionColorMixer)
        }
        if (Scope.CURVES in scopes) {
            next = next.copy(precisionCurve = source.precisionCurve,
                precisionComponentCurves = source.precisionComponentCurves)
        }
        return next
    }

    private fun project(source: Grade, target: Grade, scopes: Set<Scope>): Grade {
        var next = target
        if (Scope.LIGHT in scopes) {
            next = next.copy(exposure = source.exposure, contrast = source.contrast,
                highlights = source.highlights, shadows = source.shadows,
                whites = source.whites, blacks = source.blacks, gamma = source.gamma, fade = source.fade)
        }
        if (Scope.COLOR in scopes) {
            next = next.copy(saturation = source.saturation, vibrance = source.vibrance,
                temperature = source.temperature, tint = source.tint, hue = source.hue,
                red = source.red, green = source.green, blue = source.blue,
                shadowRed = source.shadowRed, shadowGreen = source.shadowGreen, shadowBlue = source.shadowBlue,
                midRed = source.midRed, midGreen = source.midGreen, midBlue = source.midBlue,
                highlightRed = source.highlightRed, highlightGreen = source.highlightGreen,
                highlightBlue = source.highlightBlue, colorMix = source.colorMix)
        }
        if (Scope.CURVES in scopes) {
            next = next.copy(masterCurve = source.masterCurve, redCurve = source.redCurve,
                greenCurve = source.greenCurve, blueCurve = source.blueCurve)
        }
        return next
    }
}
