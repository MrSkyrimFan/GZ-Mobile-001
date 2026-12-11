package com.greenezone.gzphotoeditor.editor

import java.util.UUID

/** Copies compatible adjustment groups between saved Catalog revisions. */
internal object RegularCatalogAdjustments {
    enum class Scope(val label: String) {
        LIGHT("Light"), COLOR("Color"), CURVES("Curves"), DETAIL("Detail"), WHITE_BALANCE("White balance"),
        RAW_TONE("Tone")
    }

    val lookScopes = listOf(Scope.LIGHT, Scope.COLOR, Scope.CURVES)
    private val ordinaryCatalogScopes = lookScopes + Scope.DETAIL

    data class Anchor(val itemId: UUID, val itemVersion: Long, val assetId: UUID, val revisionId: UUID) {
        companion object {
            fun of(item: RegularCatalog.Item) = Anchor(item.id, item.version, item.sourceAssetId, item.head.id)
        }
    }

    data class Destination(val anchor: Anchor, val newRevisionId: UUID)

    data class Candidate(val item: RegularCatalog.Item, val compatible: Boolean)

    class CopiedAdjustments internal constructor(
        val name: String,
        internal val asset: RegularCatalog.SourceAsset,
        internal val recipe: EditDocument
    )

    fun copy(catalog: RegularCatalog, source: Anchor): CopiedAdjustments? {
        val item = catalog.item(source.itemId)?.takeIf { Anchor.of(it) == source } ?: return null
        val asset = catalog.sourceAsset(item.sourceAssetId) ?: return null
        return CopiedAdjustments(item.metadata.name, asset, item.head.document())
    }

    fun compatiblePaste(catalog: RegularCatalog, copied: CopiedAdjustments, target: Anchor): Boolean {
        val item = catalog.item(target.itemId)?.takeIf { Anchor.of(it) == target } ?: return false
        val asset = catalog.sourceAsset(item.sourceAssetId) ?: return false
        return canSync(copied.asset, copied.recipe.precisionProfile, asset) { item.head.document().precisionProfile }
    }

    fun paste(
        catalog: RegularCatalog,
        copied: CopiedAdjustments,
        destination: Destination,
        scopes: Set<Scope>
    ): RegularCatalog.Update {
        val (target, newRevision) = destination
        val item = catalog.item(target.itemId)?.takeIf { Anchor.of(it) == target }
            ?: return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
        if (scopes.isEmpty() || !availableScopes(copied.asset).containsAll(scopes) ||
            !compatiblePaste(catalog, copied, target)) {
            return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_RECIPE)
        }
        return catalog.edit(item.id, item.version, newRevision,
            projectScoped(copied.asset, copied.recipe, item.head.document(), scopes))
    }

    fun availableScopes(source: RegularCatalog.SourceAsset): List<Scope> = when {
        source.isRaw -> listOf(
            Scope.LIGHT, Scope.RAW_TONE, Scope.WHITE_BALANCE, Scope.COLOR, Scope.CURVES, Scope.DETAIL
        )
        source.managedProfile != null -> Scope.entries.filterNot { it == Scope.RAW_TONE }
        else -> ordinaryCatalogScopes
    }

    fun candidates(
        catalog: RegularCatalog, source: RegularCatalog.Item, checkActive: () -> Unit = {}
    ): List<Candidate> {
        val sourceAsset = catalog.sourceAsset(source.sourceAssetId) ?: return emptyList()
        val working = if (sourceAsset.managedProfile != null) source.head.document().precisionProfile
            else RegularProfileEdits()
        return catalog.query().filter { it.id != source.id }.map { target ->
            checkActive()
            val targetAsset = catalog.sourceAsset(target.sourceAssetId)
            Candidate(target, targetAsset != null && canSync(sourceAsset, working, targetAsset) {
                target.head.document().precisionProfile
            })
        }
    }

    private fun canSync(
        source: RegularCatalog.SourceAsset, working: RegularProfileEdits, target: RegularCatalog.SourceAsset,
        targetWorking: () -> RegularProfileEdits
    ): Boolean = when {
        source.precisionFormat == null -> target.precisionFormat == null
        source.isRaw -> target.isRaw
        else -> source.managedProfile != null && source.managedProfile == target.managedProfile && working == targetWorking()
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
        val sourceAsset = catalog.sourceAsset(original.sourceAssetId)
            ?: return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
        if (!availableScopes(sourceAsset).containsAll(scopes)) {
            return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_RECIPE)
        }
        val sourceDocument = original.head.document()
        var updated = catalog
        for ((anchor, newRevision) in destinations) {
            checkActive()
            val item = catalog.item(anchor.itemId)
            if (item == null || Anchor.of(item) != anchor)
                return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
            val targetAsset = catalog.sourceAsset(item.sourceAssetId)
                ?: return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.STALE)
            val target = item.head.document()
            if (!canSync(sourceAsset, sourceDocument.precisionProfile, targetAsset) { target.precisionProfile }) {
                return RegularCatalog.Update.Rejected(RegularCatalog.Rejection.INVALID_RECIPE)
            }
            val next = projectScoped(sourceAsset, sourceDocument, target, scopes)
            when (val result = updated.edit(item.id, item.version, newRevision, next)) {
                is RegularCatalog.Update.Accepted -> updated = result.catalog
                is RegularCatalog.Update.Rejected -> return result
            }
        }
        checkActive()
        return RegularCatalog.Update.Accepted(updated)
    }

    private fun projectScoped(
        asset: RegularCatalog.SourceAsset, source: EditDocument, target: EditDocument, scopes: Set<Scope>
    ): EditDocument = when {
        asset.managedProfile != null -> projectDevelop(source, target, scopes)
        asset.isRaw -> projectRawDevelop(source, target, scopes)
        else -> target.copy(grade = project(source.grade, target.grade, scopes))
    }

    fun projectRawDevelop(source: EditDocument, target: EditDocument, scopes: Set<Scope>): EditDocument {
        val portable = projectDevelop(source, target, scopes - Scope.LIGHT)
        return portable.copy(
            grade = if (Scope.LIGHT in scopes) portable.grade.copy(exposure = source.grade.exposure)
                else portable.grade,
            precisionTone = if (Scope.RAW_TONE in scopes) source.precisionTone.copy(colorGrade = portable.precisionTone.colorGrade)
                else portable.precisionTone
        )
    }

    fun projectDevelop(
        source: EditDocument, target: EditDocument, scopes: Set<Scope> = lookScopes.toSet()
    ): EditDocument {
        var next = target
        if (Scope.LIGHT in scopes) {
            next = next.copy(grade = next.grade.copy(exposure = source.grade.exposure),
                precisionTone = source.precisionTone.copy(colorGrade = next.precisionTone.colorGrade))
        }
        if (Scope.COLOR in scopes) {
            next = next.copy(precisionSaturation = source.precisionSaturation,
                precisionColorMixer = source.precisionColorMixer,
                precisionTone = next.precisionTone.copy(colorGrade = source.precisionTone.colorGrade))
        }
        if (Scope.CURVES in scopes) {
            next = next.copy(precisionCurve = source.precisionCurve,
                precisionComponentCurves = source.precisionComponentCurves)
        }
        if (Scope.DETAIL in scopes) next = next.copy(precisionDetail = source.precisionDetail)
        if (Scope.WHITE_BALANCE in scopes) next = next.copy(precisionWhiteBalance = source.precisionWhiteBalance)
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
        if (Scope.DETAIL in scopes) {
            next = next.copy(clarity = source.clarity, texture = source.texture,
                sharpen = source.sharpen, sharpenThreshold = source.sharpenThreshold, denoise = source.denoise)
        }
        return next
    }
}
