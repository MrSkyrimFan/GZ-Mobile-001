package com.greenezone.gzphotoeditor.editor

import java.util.Collections
import kotlin.math.abs

/** Bounded straight-edge authoring draft. Its completed outline uses the existing compound selection wire. */
internal class ProPolygonSelectionDraft private constructor(points: List<ProSelectionPoint>) {
    constructor() : this(emptyList())

    val vertices: List<ProSelectionPoint> = Collections.unmodifiableList(ArrayList(points))

    fun add(point: ProSelectionPoint): ProPolygonSelectionDraft? =
        if (vertices.size >= MAX_VERTICES || vertices.any { it.x == point.x && it.y == point.y }) null
        else ProPolygonSelectionDraft(vertices + point)

    fun undo(): ProPolygonSelectionDraft =
        if (vertices.isEmpty()) this else ProPolygonSelectionDraft(vertices.dropLast(1))

    fun close(): ProSelectionShape.Lasso? {
        val count = vertices.size
        if (count < 3) return null
        var twiceArea = 0.0
        for (index in vertices.indices) {
            val previous = vertices[(index + count - 1) % count]
            val current = vertices[index]
            val next = vertices[(index + 1) % count]
            twiceArea += current.x * next.y - next.x * current.y
            // Adjacent collinear edges may continue along the same line. They cannot double back.
            if (side(previous, current, next) == 0 &&
                (previous.x - current.x) * (next.x - current.x) +
                (previous.y - current.y) * (next.y - current.y) > 0.0) return null
        }
        if (abs(twiceArea) <= EPSILON) return null
        for (index in 0 until count - 2) {
            val start = vertices[index]
            val end = vertices[index + 1]
            for (other in index + 2 until count) {
                if (index == 0 && other == count - 1) continue
                val after = vertices[(other + 1) % count]
                if (intersects(start, end, vertices[other], after)) return null
            }
        }
        return ProSelectionShape.Lasso(vertices)
    }

    private fun intersects(a: ProSelectionPoint, b: ProSelectionPoint, c: ProSelectionPoint, d: ProSelectionPoint): Boolean {
        val cSide = side(a, b, c)
        val dSide = side(a, b, d)
        val aSide = side(c, d, a)
        val bSide = side(c, d, b)
        return cSide * dSide < 0 && aSide * bSide < 0 ||
            cSide == 0 && within(a, b, c) || dSide == 0 && within(a, b, d) ||
            aSide == 0 && within(c, d, a) || bSide == 0 && within(c, d, b)
    }

    private fun side(a: ProSelectionPoint, b: ProSelectionPoint, point: ProSelectionPoint): Int {
        val cross = (b.x - a.x) * (point.y - a.y) - (b.y - a.y) * (point.x - a.x)
        return when {
            cross > EPSILON -> 1
            cross < -EPSILON -> -1
            else -> 0
        }
    }

    private fun within(a: ProSelectionPoint, b: ProSelectionPoint, point: ProSelectionPoint): Boolean =
        point.x in (minOf(a.x, b.x) - EPSILON)..(maxOf(a.x, b.x) + EPSILON) &&
            point.y in (minOf(a.y, b.y) - EPSILON)..(maxOf(a.y, b.y) + EPSILON)

    companion object {
        const val MAX_VERTICES = 128
        private const val EPSILON = 1e-12
    }
}
