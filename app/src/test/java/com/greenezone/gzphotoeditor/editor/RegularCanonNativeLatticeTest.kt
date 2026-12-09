package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularCanonNativeLatticeTest {
    @Test fun sameCanonHardwareAcceptsOnlyItsVerifiedRegionalModelLabels() {
        val camera = RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
        assertTrue(camera.matchesCameraTags("Canon", "Canon EOS 500D"))
        assertTrue(camera.matchesCameraTags("Canon", "Canon EOS REBEL T1i"))
        assertTrue(camera.matchesCameraTags("Canon", "Canon EOS Kiss X3"))
        assertFalse(camera.matchesCameraTags("Canon", "Canon EOS REBEL T2i"))
        assertFalse(camera.matchesCameraTags("Other", "Canon EOS 500D"))
        assertFalse(camera.matchesCameraTags("Canon", null))
    }

    @Test fun canon500dFamilyRetainsItsLargerOriginalsWithoutWideningManagedImages() {
        val format = RegularPrecisionFormat.CANON_500D_CR2
        val camera = RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
        val examples = listOf(
            "19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3" to 23_440_801L,
            "bf089ee834e39316d803488b404ca39846e4ba65a6d65603ffc57052cfdebd3e" to 22_438_430L
        )
        for ((sha, size) in examples) {
            val identity = RegularPrecisionSource.Identity(sha, size, camera.width, camera.height)
            assertTrue(identity.matchesFormat(format))
            for (other in RegularPrecisionFormat.entries.filter { it != format }) {
                assertFalse(identity.matchesFormat(other))
            }
        }
        val sha = examples.first().first
        assertThrows(IllegalArgumentException::class.java) {
            RegularPrecisionSource.Identity(sha, CanonCr2Layout.EOS_500D.sourceLimit.toLong() + 1, camera.width, camera.height)
        }
        assertThrows(IllegalArgumentException::class.java) {
            RegularPrecisionSource.Identity(sha, PrecisionPng16.MAX_SOURCE_BYTES.toLong() + 1, 900, 900)
        }
    }

    @Test fun verifiedDecodedOriginalReuseRequiresTheEntireUnchangedProviderStream() {
        val bytes = ByteArray(4096) { it.toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val identity = RegularPrecisionSource.Identity(sha, bytes.size.toLong(), 4752, 3168)
        RegularPrecisionSource.verifyOriginal(bytes.inputStream(), identity) {}
        val changed = bytes.copyOf().apply { this[lastIndex] = 0 }
        assertThrows(RegularPrecisionSource.SourceChanged::class.java) {
            RegularPrecisionSource.verifyOriginal(changed.inputStream(), identity) {}
        }
        assertThrows(java.io.IOException::class.java) {
            RegularPrecisionSource.verifyOriginal((bytes + 1.toByte()).inputStream(), identity) {}
        }
    }

    @Test fun canon500dSampledPreviewMatchesTheSameColumnsOfAFullDevelopedRow() {
        val camera = RegularRawCameraCapability.CANON_EOS_500D_LOSSLESS_14
        val columns = intArrayOf(0, 9, 1543, 1544, 3159, 3160, camera.width - 1)
        val full = FloatArray(camera.width * 3)
        val preview = FloatArray(columns.size * 3)
        val sample: (Int, Int) -> Double = { x, y -> ((x * 17 + y * 31) % 1493) / 1492.0 }
        for (y in listOf(0, 1, camera.height - 1)) {
            camera.writeDemosaicedCameraRow(y, 0, camera.width, full, 2351 / 1024.0, 1382 / 1024.0,
                sample, { it }, {})
            camera.writeDemosaicedCameraRow(y, 0, columns.size, preview, 2351 / 1024.0, 1382 / 1024.0,
                sample, { it }, {}, columns = columns)
            val expected = FloatArray(preview.size) { index -> full[columns[index / 3] * 3 + index % 3] }
            assertArrayEquals(expected, preview, 0f)
        }
    }

    @Test fun registeredCanonSizeIsRestrictedToItsNativeFormatAndBoundedOriginal() {
        val camera = RegularRawCameraCapability.CANON_EOS_350D_LOSSLESS_12
        val identity = RegularPrecisionSource.Identity(camera.sampleSha256, 10_586_467, 3456, 2304)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_350D_CR2))
        for (format in RegularPrecisionFormat.entries.filter { it != RegularPrecisionFormat.CANON_350D_CR2 }) {
            assertFalse(identity.matchesFormat(format))
        }
        assertFalse(identity.copy(byteLength = CanonCr2Sensor.MIN_BYTES.toLong() - 1)
            .matchesFormat(RegularPrecisionFormat.CANON_350D_CR2))
        assertFalse(identity.copy(byteLength = CanonCr2Layout.EOS_350D.sourceLimit.toLong() + 1)
            .matchesFormat(RegularPrecisionFormat.CANON_350D_CR2))
        assertThrows(IllegalArgumentException::class.java) { identity.copy(width = 3455) }
        assertTrue(PrecisionPng16.supportsOutputDimensions(3456, 2304, RegularPrecisionFormat.CANON_350D_CR2))
        assertFalse(PrecisionPng16.supportsOutputDimensions(3456, 2304, RegularPrecisionFormat.DNG))
    }

    @Test fun fourteenBitCanonHasAnIndependentNativeSizeAndByteRange() {
        val camera = RegularRawCameraCapability.CANON_EOS_450D_LOSSLESS_14
        val identity = RegularPrecisionSource.Identity(camera.sampleSha256, 17_582_091, 4272, 2848)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_450D_CR2))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.CANON_350D_CR2))
        assertFalse(identity.matchesFormat(RegularPrecisionFormat.DNG))
        assertTrue(PrecisionPng16.supportsOutputDimensions(4272, 2848, RegularPrecisionFormat.CANON_450D_CR2))
        assertFalse(PrecisionPng16.supportsOutputDimensions(4272, 2848, RegularPrecisionFormat.CANON_350D_CR2))
        assertFalse(identity.copy(byteLength = CanonCr2Sensor.MIN_BYTES.toLong() - 1)
            .matchesFormat(RegularPrecisionFormat.CANON_450D_CR2))
        assertThrows(IllegalArgumentException::class.java) {
            identity.copy(byteLength = CanonCr2Layout.EOS_450D.sourceLimit.toLong() + 1)
        }
    }

    @Test fun canon400dHasAnIndependentCropAndAcceptsOnlyItsNativeFormat() {
        assertEquals(65_536L, CanonCr2Layout.EOS_350D.makerNoteLimit)
        assertEquals(65_536L, CanonCr2Layout.EOS_450D.makerNoteLimit)
        assertEquals(81_920L, CanonCr2Layout.EOS_400D.makerNoteLimit)
        val camera = RegularRawCameraCapability.CANON_EOS_400D_LOSSLESS_12
        val identity = RegularPrecisionSource.Identity(camera.sampleSha256, 10_968_989, 3888, 2592)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_400D_CR2))
        for (format in RegularPrecisionFormat.entries.filter { it != RegularPrecisionFormat.CANON_400D_CR2 }) {
            assertFalse(identity.matchesFormat(format))
        }
        assertTrue(PrecisionPng16.supportsOutputDimensions(3888, 2592, RegularPrecisionFormat.CANON_400D_CR2))
        assertFalse(identity.copy(byteLength = CanonCr2Sensor.MIN_BYTES.toLong() - 1)
            .matchesFormat(RegularPrecisionFormat.CANON_400D_CR2))
        assertFalse(identity.copy(byteLength = CanonCr2Layout.EOS_400D.sourceLimit.toLong() + 1)
            .matchesFormat(RegularPrecisionFormat.CANON_400D_CR2))
    }
}
