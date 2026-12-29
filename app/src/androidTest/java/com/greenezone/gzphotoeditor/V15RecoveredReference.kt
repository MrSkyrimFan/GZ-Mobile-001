package com.greenezone.gzphotoeditor

import com.greenezone.gzphotoeditor.V15IndependentReference.Rgb16
import com.greenezone.gzphotoeditor.V15IndependentReference.Site
import com.greenezone.gzphotoeditor.editor.*
import java.security.MessageDigest

/**
 * Source-only contract for the generated 30D stream. Freeze the actual settled named
 * state before leaving the producer. The caller establishes retirement, an empty
 * receiver and the provenance of each observation, including its original URI.
 *
 * The optional pixel check takes independent decoded original-size sRGB PNG16 samples.
 * A match cannot identify the producer of equal colors. The owner accompanying each
 * sample must come from the observed frozen request, never from the expected owner.
 * This class performs no delivery, image decoding, recovery, storage or UI operations.
 */
internal class V15RecoveredReference private constructor(
    private val producer: Stamp,
    private val receiver: Stamp?
) {
    // Only immutable scalars survive capture. Recipe, history and sensor identity have
    // one legal value each for this stream and are checked anew at every boundary.
    private data class Stamp(
        val productId: String,
        val workId: String,
        val ownerId: String,
        val sourceId: String,
        val uri: String,
        val projectId: String,
        val name: String,
        val version: String,
        val manifest: String
    )

    companion object {
        private const val GENERATED = "7d9ed0683fff1f3afe152a3c9769630b082ed31c67aa922172a092ec03b8c270"
        private const val PROFILE = "2b620ac5dfed197f62436c0a28a40cb1879e232e3a89f0566e6d8b576a0a16a2"

        private fun capture(value: V15RecoveredOwner): Stamp {
            require(value.productId.isNotBlank() && value.workId.isNotBlank() &&
                value.ownerId.isNotBlank() && value.sourceId.isNotBlank())
            require(value.uri.scheme == "content" && !value.uri.authority.isNullOrBlank())
            require(value.identity == RegularPrecisionSource.Identity(GENERATED, 9_965_157L, 3504, 2336))
            val base = EditDocument()
            val edit = base.copy(grade = Grade(exposure = .5f))
            val lens = RegularLensProfile(PROFILE, 3504, 2336, 1600.0, 1600.0,
                1752.0, 1168.0, 0.0078125, 0.0, 0.0, 0.0, 0.0)
            require(value.document == edit.copy(precisionLens = RegularLensEdits(calibrationProfile = lens)))
            require(value.history == EditHistory(listOf(base, edit)))
            val project = value.saved
            require(project.kind == ProjectKind.PHOTO && project.id.isNotBlank() && project.name.isNotBlank())
            val sha = value.manifest.sha
            require(sha.length == 64 && sha.all { it in '0'..'9' || it in 'a'..'f' })
            val pointer = """{"gzNativeWork":1,"manifest":"$sha"}"""
            val hash = MessageDigest.getInstance("SHA-256").digest(pointer.toByteArray(Charsets.US_ASCII))
            require(project.version == hash.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })
            return Stamp(value.productId, value.workId, value.ownerId, value.sourceId,
                value.uri.toString(), project.id, project.name, project.version, sha)
        }

        fun freeze(saved: V15RecoveredOwner): V15RecoveredReference {
            val p = capture(saved)
            require(p.productId == p.workId) { "Expected settled producer" }
            return V15RecoveredReference(p, null)
        }

        // Frozen independently in V15SyntheticControls, including the lens-invariant center.
        // Keys are full-resolution output coordinates, not a proxy or the 3596-wide sensor.
        private val expected = mapOf(
            Site(1713, 256) to Rgb16(44444, 45050, 48108),
            Site(1714, 256) to Rgb16(47612, 44378, 47892),
            Site(1752, 1168) to Rgb16(46182, 46304, 44629),
            Site(3120, 1760) to Rgb16(45871, 45679, 44290),
            Site(280, 208) to Rgb16(42938, 44333, 46426)
        )
    }

    fun recovered(actual: V15RecoveredOwner): V15RecoveredReference {
        require(receiver == null)
        val live = capture(actual)
        val old = setOf(producer.workId, producer.ownerId)
        require(live.workId !in old && live.ownerId !in old && live.workId != live.ownerId) {
            "Expected two fresh receiver identities"
        }
        require(live == producer.copy(workId = live.workId, ownerId = live.ownerId)) {
            "Named source or project differs after recovery"
        }
        return V15RecoveredReference(producer, live)
    }

    class Sample(origin: V15RecoveredOwner, x: Int, y: Int, red: Int, green: Int, blue: Int) {
        private val stamp = capture(origin)
        val site = Site(x, y)
        val value = Rgb16(red, green, blue)
        internal fun matches(observed: V15RecoveredOwner) = stamp == capture(observed)
    }

    /** Future input only. The caller checks format, dimensions, integrity and close separately. */
    fun verify(before: V15RecoveredOwner, samples: List<Sample>, after: V15RecoveredOwner) {
        val live = requireNotNull(receiver) { "Recovery must precede verification" }
        require(capture(before) == live) { "Wrong starting owner" }
        require(samples.size == expected.size) { "Incomplete or extra recovered samples" }
        val remaining = expected.toMutableMap()
        for (i in 0 until expected.size) {
            val sample = samples[i]
            require(sample.matches(before)) { "Wrong sample owner" }
            val target = requireNotNull(remaining.remove(sample.site)) { "Repeated or unexpected site" }
            require(target.separation(sample.value) <= 2) {
                "Recovered RGB16 mismatch at (${sample.site.x},${sample.site.y})"
            }
        }
        require(remaining.isEmpty() && capture(after) == live) { "Incomplete set or changed ending owner" }
    }

    /**
     * Proposed synthetic controls, separate from observing the receiver. No caller
     * may count these manufactured readings as evidence of a decoded delivery.
     */
    fun challenge(saved: V15RecoveredOwner, actual: V15RecoveredOwner) {
        require(receiver != null && capture(saved) == producer && capture(actual) == receiver)
        fun reject(block: () -> Unit) {
            try {
                block()
            } catch (_: IllegalArgumentException) {
                return
            }
            error("A contrary recovered observation passed")
        }
        fun reading(owner: V15RecoveredOwner, site: Site, rgb: Rgb16) =
            Sample(owner, site.x, site.y, rgb.red, rgb.green, rgb.blue)

        val observations = expected.map { (site, rgb) -> reading(actual, site, rgb) }
        fun replace(site: Site, sample: Sample) = observations.map { if (it.site == site) sample else it }
        fun checkSamples(values: List<Sample>) = verify(actual, values, actual)
        checkSamples(observations.reversed())
        reject { freeze(saved).recovered(saved) }
        reject { freeze(saved).verify(actual, observations, actual) }
        reject { verify(saved, observations, actual) }
        reject { verify(actual, observations, saved) }
        reject { checkSamples(observations.dropLast(1)) }
        reject { checkSamples(observations + observations.first()) }
        reject { checkSamples(replace(observations.last().site, observations.first())) }

        // Change one stored code that contributes to both sides of the active seam.
        // Reconstruct only requested CFA neighbors, without reading any stored stream.
        val bases = intArrayOf(630, 1130, 1130, 726)
        fun generated(index: Int): Int {
            val x = (index / 4_243_280) * 1798 + index % 1798
            val y = (index % 4_243_280) / 1798
            return bases[2 * (y and 1) + (x and 1)] + (17 * x + 37 * y + x * y) % 127 - 63
        }
        val correct = V15IndependentReference(::generated)
        check(generated(492651) == 780)
        val changed = V15IndependentReference { if (it == 492651) 781 else generated(it) }
        for ((site, target) in expected) {
            fun changedSample(value: Rgb16) = replace(site, reading(actual, site, value))
            check(correct.predict(site.x, site.y).expected == target)
            // Identical numbers cannot rescue one stale sample among four good ones.
            reject { checkSamples(replace(site, reading(saved, site, target))) }
            for (sign in listOf(-1, 1)) {
                checkSamples(changedSample(target.copy(red = target.red + sign * 2)))
                reject { checkSamples(changedSample(target.copy(red = target.red + sign * 3))) }
            }
            val seam = site.y == 256
            val other = changed.predict(site.x, site.y).expected
            if (seam) {
                check(target.separation(other) > 2)
                reject { checkSamples(changedSample(other)) }
            } else {
                check(other == target)
            }
            val exposureOnly = correct.contrary(site, V15IndependentReference.Wrong.NO_LENS)
            if (site == Site(1752, 1168)) {
                check(exposureOnly == target)
            } else {
                check(target.separation(exposureOnly) > 4)
                reject { checkSamples(changedSample(exposureOnly)) }
            }
        }
    }
}
