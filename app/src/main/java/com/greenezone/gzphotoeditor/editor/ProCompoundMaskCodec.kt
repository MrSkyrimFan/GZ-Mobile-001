package com.greenezone.gzphotoeditor.editor

import org.json.JSONArray
import org.json.JSONObject

/** Strict native v1 attachment and ordered vector recipe. The enclosing reader owns JSON limits. */
internal object ProCompoundMaskCodec {
    private const val RECTANGLE = "RECTANGLE"
    private const val ELLIPSE = "ELLIPSE"
    private const val LASSO = "LASSO"
    private const val GROUP = "GROUP"
    private const val COVERAGE = "COVERAGE"
    private const val INVERT_COVERAGE = "INVERT_COVERAGE"
    private const val FEATHER_COVERAGE = "FEATHER_COVERAGE"
    private const val GROW_SHRINK_COVERAGE = "GROW_SHRINK_COVERAGE"

    data class OperationBudget(val operations: Int, val lassoPoints: Int)
    private val doubleBits = Regex("[0-9a-f]{16}")

    fun encode(mask: ProCompoundMask): JSONObject {
        val attachment = mask.attachment
        val affine = attachment.authoredToLocal
        return JSONObject().put("version", attachment.version).put("layer", attachment.layerId)
            .put("kind", attachment.layerKind.name).apply {
                if (attachment.layerKind == ProLayerKind.IMAGE) {
                    val size = requireNotNull(attachment.orientedSourceSize)
                    put("placement", requireNotNull(attachment.placementId))
                    put("source", JSONObject().put("width", size.width).put("height", size.height))
                }
            }.put("affine", encodeDoubles(affine.originX, affine.originY, affine.xAxisX, affine.xAxisY,
                affine.yAxisX, affine.yAxisY))
            .put("operations", encodeOperations(mask.selection)).apply {
                mask.selection.refinement?.let { put(ProAuthoredRefinementCodec.FIELD, ProAuthoredRefinementCodec.encode(it)) }
            }
    }

    fun decode(
        json: JSONObject, allowRefinement: Boolean = false, allowInversion: Boolean = false,
        allowRefinedInversion: Boolean = false, allowGroup: Boolean = false, allowCoverage: Boolean = false,
        allowExtendedCoverage: Boolean = false, allowCoverageFeather: Boolean = false, allowCoverageGrowShrink: Boolean = false
    ): ProCompoundMask {
        val version = json.field<Number>("version").toDouble()
        require(version == ProCompoundMaskAttachment.VERSION.toDouble()) { "Unsupported compound-mask version" }
        val kind = ProLayerKind.valueOf(json.field<String>("kind"))
        val operations = json.field<JSONArray>("operations")
        validateOperationBudget(operations, allowInversion, allowRefinedInversion, allowGroup, allowCoverage,
            allowExtendedCoverage, allowCoverageFeather, allowCoverageGrowShrink)
        val refinement = ProAuthoredRefinementCodec.optional(json, allowRefinement)
        val extra = if (refinement == null) 0 else 1
        val (placement, size) = when (kind) {
            ProLayerKind.IMAGE -> {
                require(json.length() == 7 + extra)
                val source = json.field<JSONObject>("source")
                require(source.length() == 2)
                json.field<String>("placement") to ProPixelSize(
                    exactDimension(source.field("width")), exactDimension(source.field("height")))
            }
            ProLayerKind.SHAPE -> {
                require(json.length() == 5 + extra)
                null to null
            }
            else -> throw IllegalArgumentException("Unsupported compound-mask layer kind")
        }
        val affine = json.field<JSONArray>("affine")
        require(affine.length() == 6)
        fun coefficient(index: Int) = decodeDouble(affine, index, canonicalZero = true)
        val attachment = ProCompoundMaskAttachment(
            json.field("layer"), kind, placement, size,
            ProCompoundMaskAffine(coefficient(0), coefficient(1), coefficient(2),
                coefficient(3), coefficient(4), coefficient(5)),
            version.toInt()
        )
        return ProCompoundMask(readOperations(operations, refinement), attachment)
    }

    fun encodeOperations(selection: ProCompoundSelection): JSONArray = JSONArray().also { operations ->
        selection.operations.forEach {
            val encoded = JSONObject().put("mode", it.mode.name)
            if (!it.mode.isInversion) encoded.put("shape", encodeShape(it.shape))
            operations.put(encoded)
        }
        selection.coverageSteps.forEach { step ->
            when (step) {
                is ProSelectionCoverageCombination -> {
                    val operand = step.operand
                    val shape = JSONObject().put("kind", COVERAGE).put("operations", encodeOperations(operand))
                    operand.refinement?.let {
                        shape.put(ProAuthoredRefinementCodec.FIELD, ProAuthoredRefinementCodec.encode(it))
                    }
                    operations.put(JSONObject().put("mode", step.mode.name).put("shape", shape))
                }
                ProSelectionCoverageStep.Invert -> operations.put(JSONObject().put("mode", INVERT_COVERAGE))
                is ProSelectionCoverageStep.Refinement -> {
                    val mode = if (step.refinement.step == ProAuthoredSelectionStep.FEATHER) FEATHER_COVERAGE
                        else GROW_SHRINK_COVERAGE
                    operations.put(JSONObject().put("mode", mode)
                        .put(ProAuthoredRefinementCodec.FIELD, ProAuthoredRefinementCodec.encode(step.refinement)))
                }
            }
        }
    }

    fun decodeOperations(
        operations: JSONArray, refinement: ProAuthoredSelectionRefinement? = null, allowInversion: Boolean = false,
        allowRefinedInversion: Boolean = false, allowGroup: Boolean = false, allowCoverage: Boolean = false,
        allowExtendedCoverage: Boolean = false, allowCoverageFeather: Boolean = false, allowCoverageGrowShrink: Boolean = false
    ): ProCompoundSelection {
        validateOperationBudget(operations, allowInversion, allowRefinedInversion, allowGroup, allowCoverage,
            allowExtendedCoverage, allowCoverageFeather, allowCoverageGrowShrink)
        return readOperations(operations, refinement)
    }

    private fun readOperations(
        operations: JSONArray, refinement: ProAuthoredSelectionRefinement?
    ): ProCompoundSelection {
        val geometric = ArrayList<ProSelectionOperation>(operations.length())
        val coverage = mutableListOf<ProSelectionCoverageStep>()
        for (index in 0 until operations.length()) {
            val entry = operations.item<JSONObject>(index)
            val name = entry.field<String>("mode")
            when (name) {
                INVERT_COVERAGE -> {
                    coverage.add(ProSelectionCoverageStep.Invert)
                    continue
                }
                FEATHER_COVERAGE, GROW_SHRINK_COVERAGE -> {
                    coverage.add(ProSelectionCoverageStep.Refinement(readCoverageRefinement(entry, name)))
                    continue
                }
            }
            val mode = ProSelectionCombine.valueOf(name)
            if (mode.isInversion) {
                geometric.add(ProSelectionOperation.invertArtboard(afterRefinement = mode == ProSelectionCombine.INVERT_REFINED))
            } else {
                val shape = entry.field<JSONObject>("shape")
                if (shape.field<String>("kind") == COVERAGE) {
                    val operand = readOperations(shape.field("operations"),
                        ProAuthoredRefinementCodec.optional(shape, allowed = true))
                    coverage.add(ProSelectionCoverageCombination(mode, operand))
                } else geometric.add(ProSelectionOperation(mode, decodeShape(shape)))
            }
        }
        return ProCompoundSelection(geometric, refinement, coverage)
    }

    private fun readCoverageRefinement(record: JSONObject, mode: String): ProAuthoredSelectionRefinement =
        requireNotNull(ProAuthoredRefinementCodec.optional(record, allowed = true)).also {
            require((it.step == ProAuthoredSelectionStep.FEATHER) == (mode == FEATHER_COVERAGE))
        }

    private fun encodeShape(shape: ProSelectionShape): JSONObject = JSONObject().apply {
        when (shape) {
            is ProSelectionShape.Rectangle -> put("kind", RECTANGLE)
                .put("bounds", encodeDoubles(shape.left, shape.top, shape.right, shape.bottom))
            is ProSelectionShape.Ellipse -> put("kind", ELLIPSE)
                .put("bounds", encodeDoubles(shape.left, shape.top, shape.right, shape.bottom))
            is ProSelectionShape.Lasso -> put("kind", LASSO).put("points", JSONArray().also { points ->
                shape.points.forEach { points.put(encodeDoubles(it.x, it.y)) }
            })
            is ProSelectionShape.Group -> put("kind", GROUP).put("operations", encodeOperations(shape.selection))
        }
    }

    fun hasInversion(operations: JSONArray): Boolean = (0 until operations.length()).any { index ->
        val mode = operations.optJSONObject(index)?.opt("mode")
        mode == ProSelectionCombine.INVERT.name || mode == ProSelectionCombine.INVERT_REFINED.name ||
            mode == INVERT_COVERAGE
    }

    /** Preflight participating operations and points before typed allocations. */
    fun validateOperationBudget(
        operations: JSONArray, allowInversion: Boolean = false, allowRefinedInversion: Boolean = false,
        allowGroup: Boolean = false, allowCoverage: Boolean = false, allowExtendedCoverage: Boolean = false, allowCoverageFeather: Boolean = false, allowCoverageGrowShrink: Boolean = false
    ): OperationBudget {
        val coverageDepth = when {
            !allowCoverage -> 0
            allowExtendedCoverage -> ProCompoundSelection.MAX_COVERAGE_DEPTH
            else -> 1
        }
        return preflightOperations(operations, allowInversion, allowRefinedInversion, allowGroup, allowExtendedCoverage,
            allowCoverageFeather, allowCoverageGrowShrink, coverageDepth)
    }

    private fun preflightOperations(
        operations: JSONArray, allowInversion: Boolean, allowRefinedInversion: Boolean, allowGroup: Boolean,
        allowExtendedCoverage: Boolean, allowCoverageFeather: Boolean, allowCoverageGrowShrink: Boolean,
        coverageDepth: Int
    ): OperationBudget {
        var operationCount = operations.length()
        require(operationCount <= ProCompoundSelection.MAX_OPERATIONS)
        var points = 0
        var coverageCount = 0
        var sawCoverageRefinement = false
        for (index in 0 until operations.length()) {
            val operation = operations.item<JSONObject>(index)
            val name = operation.field<String>("mode")
            if (name == INVERT_COVERAGE) {
                require(allowExtendedCoverage && coverageDepth > 0 && coverageCount > 0 && operation.length() == 1)
                require(++coverageCount <= ProCompoundSelection.MAX_COVERAGE_STEPS)
                continue
            }
            if (name == FEATHER_COVERAGE || name == GROW_SHRINK_COVERAGE) {
                val allowed = if (name == FEATHER_COVERAGE) allowCoverageFeather else allowCoverageGrowShrink
                require(allowed && coverageDepth > 0 && coverageCount > 0 && !sawCoverageRefinement &&
                    operation.length() == 2)
                require(++coverageCount <= ProCompoundSelection.MAX_COVERAGE_STEPS)
                readCoverageRefinement(operation, name)
                sawCoverageRefinement = true
                continue
            }
            val mode = ProSelectionCombine.valueOf(name)
            if (mode.isInversion) {
                val allowed = if (mode == ProSelectionCombine.INVERT) allowInversion else allowRefinedInversion
                require(allowed && operation.length() == 1 && coverageCount == 0)
                continue
            }
            require(operation.length() == 2)
            val shape = operation.field<JSONObject>("shape")
            val kind = shape.field<String>("kind")
            if (kind == COVERAGE) {
                require(coverageDepth > 0 && index > 0 && mode.isSavedCombination)
                require(++coverageCount <= ProCompoundSelection.MAX_COVERAGE_STEPS)
                val authored = ProAuthoredRefinementCodec.optional(shape, allowed = true)
                require(shape.length() == if (authored == null) 2 else 3)
                val nested = shape.field<JSONArray>("operations")
                require(nested.length() > 0)
                val budget = preflightOperations(nested, allowInversion, allowRefinedInversion, allowGroup,
                    allowExtendedCoverage, allowCoverageFeather, allowCoverageGrowShrink, coverageDepth - 1)
                operationCount += budget.operations
                points += budget.lassoPoints
            } else {
                require(shape.length() == 2 && coverageCount == 0)
                when (kind) {
                    RECTANGLE, ELLIPSE -> require(shape.field<JSONArray>("bounds").length() == 4)
                    LASSO -> {
                        val count = shape.field<JSONArray>("points").length()
                        require(count in 3..ProCompoundSelection.MAX_LASSO_POINTS)
                        points += count
                    }
                    GROUP -> {
                        require(allowGroup && mode.isSavedCombination)
                        val nested = shape.field<JSONArray>("operations")
                        require(nested.length() > 0)
                        val budget = validateOperationBudget(nested, allowInversion = allowInversion)
                        operationCount += budget.operations
                        points += budget.lassoPoints
                    }
                    else -> throw IllegalArgumentException("Unsupported compound-mask shape")
                }
            }
            require(operationCount <= ProCompoundSelection.MAX_OPERATIONS &&
                points <= ProCompoundSelection.MAX_TOTAL_LASSO_POINTS)
        }
        return OperationBudget(operationCount, points)
    }

    private fun decodeShape(shape: JSONObject): ProSelectionShape {
        val kind = shape.field<String>("kind")
        if (kind == GROUP) return ProSelectionShape.Group(readOperations(shape.field("operations"), null))
        if (kind == LASSO) {
            val points = shape.field<JSONArray>("points")
            return ProSelectionShape.Lasso(List(points.length()) { index ->
                val point = points.item<JSONArray>(index)
                require(point.length() == 2)
                ProSelectionPoint(decodeDouble(point, 0), decodeDouble(point, 1))
            })
        }
        val bounds = shape.field<JSONArray>("bounds")
        val left = decodeDouble(bounds, 0)
        val top = decodeDouble(bounds, 1)
        val right = decodeDouble(bounds, 2)
        val bottom = decodeDouble(bounds, 3)
        return when (kind) {
            RECTANGLE -> ProSelectionShape.Rectangle(left, top, right, bottom)
            ELLIPSE -> ProSelectionShape.Ellipse(left, top, right, bottom)
            else -> throw IllegalArgumentException("Unsupported compound-mask shape")
        }
    }

    private fun exactDimension(number: Number): Int {
        val integer = number.toLong()
        require(integer in 1L..Int.MAX_VALUE.toLong() && number.toDouble() == integer.toDouble())
        return integer.toInt()
    }

    private fun encodeDoubles(vararg values: Double): JSONArray = JSONArray().also { encoded ->
        values.forEach { encoded.put(java.lang.Long.toHexString(it.toBits()).padStart(16, '0')) }
    }

    private fun decodeDouble(encoded: JSONArray, index: Int, canonicalZero: Boolean = false): Double {
        val raw = encoded.item<String>(index)
        require(doubleBits.matches(raw)) { "Invalid compound-mask double bits" }
        val bits = java.lang.Long.parseUnsignedLong(raw, 16)
        val value = Double.fromBits(bits)
        require(value.isFinite() && (!canonicalZero || bits != Long.MIN_VALUE)) {
            "Invalid compound-mask numeric value"
        }
        return value
    }

    private inline fun <reified T : Any> JSONObject.field(name: String): T =
        requireNotNull(opt(name) as? T) { "Invalid compound-mask field: $name" }

    private inline fun <reified T : Any> JSONArray.item(index: Int): T =
        requireNotNull(opt(index) as? T) { "Invalid compound-mask array entry: $index" }
}
