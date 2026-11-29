package com.greenezone.gzphotoeditor.editor

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CanonCr2RegisteredModelProbe {
    @Test fun previousTwelveBitCanonCompleteOriginalAndCalibrationStayExact() {
        verify("GZ_CANON_350D", "8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38", CanonCr2Layout.EOS_350D,
            listOf(1018.0 / 2170.0, 1.0, 1018.0 / 1755.0),
            listOf(255, 255, 255, 255), 4095, "78a48b8796257c32e92d5c8b6c79036f5cda65d232f5a6258eb3bbefe4dca9c5")
    }

    @Test fun fourteenBitCanonKeepsItsDistinctThreeSlicesAndIndividualBlackLevels() {
        verify("GZ_CANON_450D", "e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a", CanonCr2Layout.EOS_450D,
            listOf(1024.0 / 2114.0, 1.0, 1024.0 / 1515.0),
            listOf(1024, 1023, 1025, 1025), 15319, "9c4b8c80682d7f9d87888cb5c8c4a9bb96135e61cfd79f33e2404a3bbae0c32a")
    }

    @Test fun selectingTheWrongRegisteredModelRefusesTheCameraOriginal() {
        val source = File(requireNotNull(System.getenv("GZ_CANON_350D")))
        assertThrows(CanonCr2Unsupported::class.java) {
            source.inputStream().use { CanonCr2Sensor.open(it, CanonCr2Layout.EOS_450D) }
        }
    }

    private fun verify(
        environment: String, sourceSha: String, layout: CanonCr2Layout, gains: List<Double>,
        black: List<Int>, white: Int, referenceMosaic: String
    ) {
        val source = File(requireNotNull(System.getenv(environment)))
        val sensor = source.inputStream().use { CanonCr2Sensor.open(it, layout) }
        assertEquals(sourceSha, sensor.sha256)
        assertEquals(source.length(), sensor.byteLength)
        assertEquals(gains, sensor.asShotNeutral)
        assertEquals(black, sensor.blackLevels)
        assertEquals(white, sensor.whiteLevel)
        val bytes = ByteArray(layout.sensorWidth * 2)
        val digest = MessageDigest.getInstance("SHA-256")
        for (y in 0 until layout.sensorHeight) {
            for (x in 0 until layout.sensorWidth) {
                val value = sensor.rawSample(x, y)
                bytes[x * 2] = (value ushr 8).toByte()
                bytes[x * 2 + 1] = value.toByte()
            }
            digest.update(bytes)
        }
        val actual = digest.digest().toHexString()
        File(requireNotNull(System.getenv("GZ_CANON_RECEIPT")), layout.name + "-bayer.txt")
            .writeText(actual + "\n" + gains.joinToString(",") + "\n" + black.joinToString(",") + "\n" + white + "\n")
        assertEquals(referenceMosaic, actual)
    }
}
