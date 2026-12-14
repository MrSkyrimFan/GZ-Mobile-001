package com.greenezone.gzphotoeditor.editor

import java.util.concurrent.CancellationException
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

    @Test fun canon450dSampledPreviewPreservesCropSitesAndSliceSeams() {
        val layout = CanonCr2Layout.EOS_450D
        val camera = RegularRawCameraCapability.CANON_EOS_450D_LOSSLESS_14
        val firstSeam = layout.sliceWidth - layout.cropLeft
        val secondSeam = 2 * layout.sliceWidth - layout.cropLeft
        val columns = intArrayOf(0, 1, firstSeam - 1, firstSeam, secondSeam - 1, secondSeam,
            camera.width - 2, camera.width - 1)
        assertArrayEquals(intArrayOf(0, 1, 1407, 1408, 2847, 2848, 4270, 4271), columns)

        val blackLevels = intArrayOf(509, 517, 521, 513)
        val sample: (Int, Int) -> Double = { x, y ->
            val black = blackLevels[(y and 1) * 2 + (x and 1)]
            val slice = minOf(x / layout.sliceWidth, layout.fullSlices)
            val code = (x * 29 + y * 47 + slice * 1031) and 0x3fff
            (code - black).toDouble() / (15_319 - black)
        }
        val full = FloatArray(camera.width * 3)
        val sparse = FloatArray(columns.size * 3)
        for (y in listOf(0, 1, 980, 981, camera.height - 2, camera.height - 1)) {
            camera.writeDemosaicedCameraRow(y, 0, camera.width, full, 1.8, 1.3, sample, { it }, {})
            camera.writeDemosaicedCameraRow(y, 0, columns.size, sparse, 1.8, 1.3, sample, { it }, {}, columns)
            val expected = IntArray(sparse.size) { full[columns[it / 3] * 3 + it % 3].toRawBits() }
            assertArrayEquals(expected, IntArray(sparse.size) { sparse[it].toRawBits() })
        }
    }

    @Test fun canon40dSampledPreviewPreservesFullRowBitsAndCancellation() {
        val layout = CanonCr2Layout.EOS_40D
        val camera = RegularRawCameraCapability.CANON_EOS_40D_LOSSLESS_14
        val seam = layout.sliceWidth - layout.cropLeft
        assertEquals(1912, seam)
        val columns = intArrayOf(0, 1, 37, 38, seam - 1, seam, 2682, 2683, camera.width - 2, camera.width - 1)
        val rows = listOf(0, 1, 980, 981, camera.height - 2, camera.height - 1)
        val samples = ShortArray(layout.sensorWidth * layout.sensorHeight)

        fun setRaw(x: Int, y: Int, code: Int) {
            val index = if (x < layout.sliceWidth) y * layout.sliceWidth + x
                else layout.sliceWidth * layout.sensorHeight + y * layout.lastSliceWidth + x - layout.sliceWidth
            samples[index] = code.toShort()
        }

        val sensorRows = rows.flatMap { y -> (y + layout.cropTop - 1..y + layout.cropTop + 1).toList() }.distinct()
        for (y in sensorRows) for (x in 0 until layout.sensorWidth) {
            val site = (y and 1) * 2 + (x and 1)
            val slice = if (x < layout.sliceWidth) 0 else 1
            val code = (x * 29 + y * 47 + (x xor y) * 7 + site * 1031 + slice * 2053) and 0x3fff
            setRaw(x, y, code)
        }

        // At this active red site all four green neighbors average to exactly the registered black.
        // Normalizing the individual sites first leaves a nonzero rounding residue for these codes.
        val redX = layout.cropLeft
        val redY = layout.cropTop + 1
        val black = camera.blackLevel
        assertEquals(0, camera.colorAt(redX, redY))
        setRaw(redX - 1, redY, black + 1)
        setRaw(redX + 1, redY, black + 1)
        setRaw(redX, redY - 1, black + 11)
        setRaw(redX, redY + 1, black - 13)

        // Exercise the real sensor row methods with synthetic decoded samples. The input reader stays private.
        val constructor = CanonCr2Sensor::class.java.getDeclaredConstructor(
            String::class.java, java.lang.Long.TYPE, CanonCr2Layout::class.java, List::class.java,
            List::class.java, java.lang.Integer.TYPE, ShortArray::class.java
        ).apply { isAccessible = true }
        val sensor = constructor.newInstance(
            "0".repeat(64), CanonCr2Sensor.MIN_BYTES.toLong(), layout, listOf(1.0 / 1.83, 1.0, 1.0 / 1.29),
            List(4) { black }, camera.whiteLevel, samples
        )

        val full = FloatArray(camera.width * 3)
        val sparse = FloatArray(columns.size * 3)
        val projectedSamples = FloatArray(sparse.size)
        val pieceWidth = 1296
        val pieceSamples = pieceWidth * 3
        val starts = listOf(0, 1296, 2592)
        assertEquals(camera.width, starts.size * pieceWidth)
        val transform = DngColorTransform.fromSingleCalibration(
            camera.xyzToCameraReference(), sensor.asShotNeutral, DngColorTransform.Space.LINEAR_SRGB
        )
        val piece = FloatArray(pieceSamples)
        val expectedLinear = FloatArray(full.size)
        val projectedLinear = FloatArray(full.size)
        val requestedStarts = mutableListOf<Int>()
        var cancelSecondPiece = false
        val projectedRows = rawCameraLinearRows(camera.width, transform, checkActive = {
            if (cancelSecondPiece && requestedStarts.size == 2) throw CancellationException()
        }, nativeWriter = { _, _, _, _, _ ->
            error("The projected 40D row must use the sampled writer")
        }, previewWriter = { y, requested, output, checkActive ->
            val start = requested.first()
            requestedStarts += start
            assertArrayEquals(IntArray(pieceWidth) { start + it }, requested)
            sensor.write40dProjectedCameraRow(y, requested, output, checkActive)
        })
        assertFalse(projectedRows.hasAlpha)

        for (y in rows) {
            sensor.writeCameraRow(y, 0, camera.width, full) {}
            sensor.writePreviewCameraRow(y, columns, sparse) {}
            sensor.write40dProjectedCameraRow(y, columns, projectedSamples) {}
            val expected = IntArray(sparse.size) { full[columns[it / 3] * 3 + it % 3].toRawBits() }
            assertArrayEquals("40D active RGB bits at row $y", expected, IntArray(sparse.size) { sparse[it].toRawBits() })
            assertArrayEquals("40D projected RGB bits at row $y",
                expected, IntArray(projectedSamples.size) { projectedSamples[it].toRawBits() })
            if (y == 1) {
                assertEquals("Interpolation at the black boundary", 0f.toRawBits(), sparse[1].toRawBits())
                assertEquals("Projected interpolation at the black boundary", 0f.toRawBits(), projectedSamples[1].toRawBits())
            }

            for (start in starts) {
                val offset = start * 3
                transform.writeLinearRgbRow(full.copyOfRange(offset, offset + pieceSamples), piece)
                piece.copyInto(expectedLinear, offset)
            }
            requestedStarts.clear()
            projectedRows.read(y, projectedLinear)
            assertEquals(starts, requestedStarts)
            assertArrayEquals("40D projected linear RGB bits at row $y",
                IntArray(full.size) { expectedLinear[it].toRawBits() },
                IntArray(full.size) { projectedLinear[it].toRawBits() })
        }

        val cancelled = FloatArray(65 * 3) { Float.NaN }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            sensor.writePreviewCameraRow(981, IntArray(65) { it * 2 }, cancelled) {
                if (++checks == 3) throw CancellationException()
            }
        }
        assertTrue((0 until 64 * 3).all { cancelled[it].isFinite() })
        assertTrue((64 * 3 until cancelled.size).all { cancelled[it].isNaN() })

        requestedStarts.clear()
        projectedLinear.fill(Float.NaN)
        cancelSecondPiece = true
        assertThrows(CancellationException::class.java) { projectedRows.read(rows.last(), projectedLinear) }
        assertEquals(starts.take(2), requestedStarts)
        assertArrayEquals(IntArray(pieceSamples) { expectedLinear[it].toRawBits() },
            IntArray(pieceSamples) { projectedLinear[it].toRawBits() })
        assertTrue((pieceSamples until projectedLinear.size).all { projectedLinear[it].isNaN() })
    }

    @Test fun canon450dOpticalPreviewRetainsFullNativeLinearRowsAndCancellation() {
        val layout = CanonCr2Layout.EOS_450D
        val camera = RegularRawCameraCapability.CANON_EOS_450D_LOSSLESS_14
        val blackLevels = intArrayOf(509, 517, 521, 513)
        val redGain = 1.8
        val blueGain = 1.3
        val pieceWidth = 1068
        val pieceSamples = pieceWidth * 3
        val starts = listOf(0, 1068, 2136, 3204)
        assertEquals(camera.width, pieceWidth * starts.size)
        val transform = DngColorTransform.fromSingleCalibration(
            camera.xyzToCameraReference(), listOf(1.0 / redGain, 1.0, 1.0 / blueGain),
            DngColorTransform.Space.LINEAR_SRGB
        )

        fun site(x: Int, y: Int) = (y and 1) * 2 + (x and 1)
        fun code(x: Int, y: Int): Int {
            val slice = minOf(x / layout.sliceWidth, layout.fullSlices)
            return (x * 29 + y * 47 + slice * 1031) and 0x3fff
        }
        fun directSample(x: Int, y: Int): Double {
            val black = blackLevels[site(x, y)]
            return (code(x, y) - black).toDouble() / (camera.whiteLevel - black)
        }
        val lookup = Array(4) { phase ->
            val black = blackLevels[phase]
            DoubleArray(1 shl layout.bitsPerSample) { (it - black).toDouble() / (camera.whiteLevel - black) }
        }

        var cancelSecondPiece = false
        val requested = mutableListOf<Int>()
        val preview = rawCameraLinearRows(camera.width, transform, checkActive = {
            if (cancelSecondPiece && requested.size == 2) throw CancellationException()
        }, nativeWriter = { _, _, _, _, _ ->
            error("The optical preview used the native delivery accessor")
        }, previewWriter = { y, columns, output, checkActive ->
            val start = columns.first()
            requested += start
            assertArrayEquals(IntArray(pieceWidth) { start + it }, columns)
            camera.writeDemosaicedCameraRow(y, 0, columns.size, output, redGain, blueGain,
                { x, row -> lookup[site(x, row)][code(x, row)] }, { it }, checkActive, columns)
        })
        assertFalse(preview.hasAlpha)

        val cameraRow = FloatArray(camera.width * 3)
        val pieceOutput = FloatArray(pieceSamples)
        val expected = FloatArray(cameraRow.size)
        val actual = FloatArray(cameraRow.size)
        for (y in listOf(0, 1, 980, 981, camera.height - 2, camera.height - 1)) {
            // Reference the contiguous native demosaic before applying the bounded RGB matrix.
            camera.writeDemosaicedCameraRow(y, 0, camera.width, cameraRow, redGain, blueGain,
                ::directSample, { it }, {})
            for (start in starts) {
                val offset = start * 3
                transform.writeLinearRgbRow(cameraRow.copyOfRange(offset, offset + pieceSamples), pieceOutput)
                pieceOutput.copyInto(expected, offset)
            }
            requested.clear()
            preview.read(y, actual)
            assertEquals(starts, requested)
            assertArrayEquals("Native linear RGB bits at row $y",
                IntArray(expected.size) { expected[it].toRawBits() }, IntArray(actual.size) { actual[it].toRawBits() })
        }

        requested.clear()
        actual.fill(Float.NaN)
        cancelSecondPiece = true
        assertThrows(CancellationException::class.java) { preview.read(981, actual) }
        assertEquals(starts.take(2), requested)
        assertTrue((0 until pieceSamples).all { actual[it].isFinite() })
        assertTrue((pieceSamples until actual.size).all { actual[it].isNaN() })
    }

    @Test fun canon450dNativeLensWindowReusesRowsWithoutChangingAnyOutputBits() {
        val camera = RegularRawCameraCapability.CANON_EOS_450D_LOSSLESS_14
        val width = camera.width
        val height = camera.height
        val fx = 2136.0
        val fy = 1424.0
        val anchorOffset = 540.0
        // Physical 450D fixture calibration, including the OpenCV pixel-center adjustment.
        val calibration = RegularLensCalibration(
            focalX = fx / width, focalY = fy / height,
            centerX = (867.0 + .5) / width, centerY = (981.0 + .5) / height,
            radial1 = fx * fx / (anchorOffset * anchorOffset * anchorOffset)
        )
        assertEquals(140, calibration.sourceRowWindow(height))

        fun sample(x: Int, y: Int, channel: Int): Float =
            ((x * 97 + y * 53 + channel * 1457) and 0xffff) / 65_535f

        val rowSize = width * 3
        fun reader(fills: IntArray): (Int, FloatArray) -> Unit = { y, row ->
            assertEquals(rowSize, row.size)
            fills[y]++
            for (index in row.indices) row[index] = sample(index / 3, y, index % 3)
        }

        val originalFills = IntArray(height)
        val nativeFills = IntArray(height)
        val original = RegularOptics(width, height, false, calibration, reader(originalFills))
        val native = RegularOptics.forCanon450dNativeDelivery(calibration, reader(nativeFills))
        val expected = FloatArray(rowSize)
        val actual = FloatArray(rowSize)
        // Include the padded edges, calibration anchor and contiguous high-reuse scanlines.
        val scanlines = listOf(0..2, 978..983, 2400..2411, 2600..2611, (height - 3) until height).flatten()
        for (y in scanlines) {
            original.writeRow(y, expected)
            native.writeRow(y, actual)
            assertArrayEquals("Full native lens row $y",
                IntArray(rowSize) { expected[it].toRawBits() }, IntArray(rowSize) { actual[it].toRawBits() })
            if (y == 981) {
                assertArrayEquals("Lens anchor moves source x=1408 to output x=1407",
                    IntArray(3) { sample(1408, y, it).toRawBits() },
                    IntArray(3) { actual[1407 * 3 + it].toRawBits() })
            }
        }

        assertEquals("Standard cache source row fills", 2750, originalFills.sum())
        assertEquals("Bounded native cache source row fills", 262, nativeFills.sum())
        assertArrayEquals("Each source row needed by this scanline selection is filled exactly once",
            IntArray(height) { if (originalFills[it] > 0) 1 else 0 }, nativeFills)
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
