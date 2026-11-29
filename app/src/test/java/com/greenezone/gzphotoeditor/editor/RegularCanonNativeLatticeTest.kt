package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularCanonNativeLatticeTest {
    @Test fun registeredCanonSizeIsRestrictedToItsNativeFormatAndBoundedOriginal() {
        val camera = RegularRawCameraCapability.CANON_EOS_350D_LOSSLESS_12
        val identity = RegularPrecisionSource.Identity(camera.sampleSha256, 10_586_467, 3456, 2304)
        assertTrue(identity.matchesFormat(RegularPrecisionFormat.CANON_350D_CR2))
        for (format in RegularPrecisionFormat.entries.filter { it != RegularPrecisionFormat.CANON_350D_CR2 }) {
            assertFalse(identity.matchesFormat(format))
        }
        assertFalse(identity.copy(byteLength = Canon350DCr2Sensor.MIN_BYTES.toLong() - 1)
            .matchesFormat(RegularPrecisionFormat.CANON_350D_CR2))
        assertFalse(identity.copy(byteLength = Canon350DCr2Sensor.MAX_BYTES.toLong() + 1)
            .matchesFormat(RegularPrecisionFormat.CANON_350D_CR2))
        assertThrows(IllegalArgumentException::class.java) { identity.copy(width = 3455) }
        assertTrue(PrecisionPng16.supportsOutputDimensions(3456, 2304, RegularPrecisionFormat.CANON_350D_CR2))
        assertFalse(PrecisionPng16.supportsOutputDimensions(3456, 2304, RegularPrecisionFormat.DNG))
    }
}
