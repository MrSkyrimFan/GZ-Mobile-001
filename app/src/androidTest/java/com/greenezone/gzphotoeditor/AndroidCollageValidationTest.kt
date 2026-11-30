package com.greenezone.gzphotoeditor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.CollageAspect
import com.greenezone.gzphotoeditor.editor.CollageBackground
import com.greenezone.gzphotoeditor.editor.CollageCellMode
import com.greenezone.gzphotoeditor.editor.CollageDocument
import com.greenezone.gzphotoeditor.editor.CollageLayout
import com.greenezone.gzphotoeditor.editor.CollageMath
import com.greenezone.gzphotoeditor.editor.CollagePhoto
import com.greenezone.gzphotoeditor.editor.CollageRaster
import com.greenezone.gzphotoeditor.editor.CollageSourceSnapshots
import com.greenezone.gzphotoeditor.editor.CollageStore
import com.greenezone.gzphotoeditor.editor.CollageTemplate
import com.greenezone.gzphotoeditor.editor.EditDocument
import com.greenezone.gzphotoeditor.editor.ExportBackground
import com.greenezone.gzphotoeditor.editor.ExportSettings
import com.greenezone.gzphotoeditor.editor.ExportSizing
import com.greenezone.gzphotoeditor.editor.Grade
import com.greenezone.gzphotoeditor.editor.ImageExportFormat
import com.greenezone.gzphotoeditor.editor.ImageExportWriter
import com.greenezone.gzphotoeditor.editor.NamedProjectIdentity
import com.greenezone.gzphotoeditor.editor.PrivacyEdit
import com.greenezone.gzphotoeditor.editor.PrivacyKind
import com.greenezone.gzphotoeditor.editor.ProMaskSourceRef
import com.greenezone.gzphotoeditor.editor.ProPixelSize
import com.greenezone.gzphotoeditor.editor.TextOverlay
import com.greenezone.gzphotoeditor.editor.CreativeDocument
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class AndroidCollageValidationTest {
    private fun colored(color: Int, w: Int = 60, h: Int = 60): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test fun twoPhotoCollageRendersTwoIndependentlyEditedSources() {
        val before = CollageDocument(
            photos = listOf(
                CollagePhoto("content://collage.local/red",
                    EditDocument(grade = Grade(exposure = -.4f))),
                CollagePhoto("content://collage.local/blue")
            ),
            layout = CollageLayout(
                template = CollageTemplate.SIDE_BY_SIDE,
                aspect = CollageAspect.CLASSIC,
                margin = 0f, gap = 0f,
                cellMode = CollageCellMode.FILL
            )
        )
        var calls = 0
        val output = CollageRaster.renderWithLoader(
            before, 300, 200, preview = false
        ) { photo, _, _ ->
            calls++
            colored(if (photo.uri.endsWith("red")) Color.RED else Color.BLUE)
        }
        try {
            assertEquals(2, calls)
            val left = output.getPixel(75, 100)
            val right = output.getPixel(225, 100)
            assertTrue(Color.red(left) < Color.red(Color.RED))
            assertTrue(Color.red(left) > 120)
            assertEquals(Color.BLUE, right)
        } finally { output.recycle() }
    }

    @Test fun mosaicRendersAllTwentyTilesWithDistinctPixels() {
        val layout = CollageLayout(
            template = CollageTemplate.MOSAIC,
            margin = 0f, gap = 0f, cornerRadius = 0f
        )
        val collage = CollageDocument(
            photos = (0 until 20).map { CollagePhoto("content://collage.local/$it") },
            layout = layout
        )
        var calls = 0
        val output = CollageRaster.renderWithLoader(
            collage, 800, 800, preview = false
        ) { photo, _, _ ->
            calls++
            val id = photo.uri.substringAfterLast('/').toInt()
            colored(Color.rgb((id * 11) % 256, (id * 19) % 256, (id * 37) % 256), 40, 40)
        }
        try {
            assertEquals(20, calls)
            val cells = CollageMath.innerFrames(20, layout)
            cells.forEachIndexed { index, cell ->
                val x = ((cell.left + cell.right) * 400f).toInt().coerceIn(0, 799)
                val y = ((cell.top + cell.bottom) * 400f).toInt().coerceIn(0, 799)
                val expected = Color.rgb((index * 11) % 256,
                    (index * 19) % 256, (index * 37) % 256)
                assertEquals("Photo $index should retain own pixels", expected, output.getPixel(x, y))
            }
        } finally { output.recycle() }
    }

    @Test fun collageProjectsRoundTripWithPerPhotoTextAndPrivacy() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = CollageDocument(
            photos = listOf(
                CollagePhoto("content://example.one/1", EditDocument(
                    grade = Grade(exposure = .34f),
                    creative = CreativeDocument(text = listOf(
                        TextOverlay(content = "Private caption", color = Color.WHITE)
                    ))
                )),
                CollagePhoto("content://example.two/2", EditDocument(
                    privacy = listOf(PrivacyEdit(kind = PrivacyKind.BLACK_BAR,
                        centerX = .45f, centerY = .65f))
                ))
            ),
            layout = CollageLayout(
                template = CollageTemplate.FEATURED,
                aspect = CollageAspect.PORTRAIT,
                margin = .045f,
                gap = .02f,
                background = CollageBackground.CREAM
            )
        )
        try {
            val encoded = CollageStore.encode(source)
            assertEquals(source, CollageStore.decode(encoded))
            assertTrue(CollageStore.save(context, "GZ Collage Test", source))
            val restored = CollageStore.load(context, "GZ Collage Test")
            assertEquals(source, restored)
            assertTrue(CollageStore.names(context).contains("GZ Collage Test"))
        } finally {
            CollageStore.delete(context, "GZ Collage Test")
        }
    }

    @Test fun collageRasterCanBeExportedAsJpegAndPng() {
        val collage = CollageDocument(
            photos = listOf(
                CollagePhoto("content://local/one"),
                CollagePhoto("content://local/two")
            ),
            layout = CollageLayout(template = CollageTemplate.STACKED)
        )
        val preview = CollageRaster.renderWithLoader(collage, 320, 400, true) {
            _, _, _ -> colored(Color.MAGENTA, 40, 30)
        }
        try {
            for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.JPEG)) {
                val stream = ByteArrayOutputStream()
                assertTrue(preview.compress(format, 95, stream))
                val bytes = stream.toByteArray()
                assertTrue(bytes.size > 200)
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                assertEquals(320, decoded.width)
                assertEquals(400, decoded.height)
                decoded.recycle()
            }
        } finally { preview.recycle() }
    }

    @Test fun allSevenLayoutsExportExifOrientedJpegAndExactPngAlpha() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val retainedSources = File(context.filesDir, "collage-package-sources-v1")
        check(retainedSources.mkdirs() || retainedSources.isDirectory)
        val folder = Files.createTempDirectory(retainedSources.toPath(), "gz-collage-orientation-").toFile()
        val resolver = context.contentResolver
        fun uri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.nativework", file)
        fun sourceBitmap(width: Int, height: Int, pixel: (Int, Int) -> Int): Bitmap =
            Bitmap.createBitmap(IntArray(width * height) { index -> pixel(index % width, index / width) },
                width, height, Bitmap.Config.ARGB_8888)
        fun encodeFixture(file: File, bitmap: Bitmap, format: Bitmap.CompressFormat) {
            try {
                file.outputStream().use { assertTrue(bitmap.compress(format, 100, it)) }
            } finally { bitmap.recycle() }
        }
        fun read(source: Uri): ByteArray = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }

        try {
            val jpeg = File(folder, "quadrants.jpg")
            encodeFixture(jpeg, sourceBitmap(96, 64) { x, y ->
                if (y < 32) {
                    if (x < 48) Color.RED else Color.GREEN
                } else {
                    if (x < 48) Color.BLUE else Color.YELLOW
                }
            }, Bitmap.CompressFormat.JPEG)
            val orientation = ExifInterface.ORIENTATION_ROTATE_90
            ExifInterface(jpeg.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            assertEquals(orientation, ExifInterface(jpeg.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))

            val pigment = Color.argb(128, 255, 0, 255)
            val png = File(folder, "alpha.png")
            encodeFixture(png, sourceBitmap(64, 64) { x, y ->
                if (x in 20..43 && y in 20..43) pigment else Color.TRANSPARENT
            }, Bitmap.CompressFormat.PNG)
            val jpegUri = uri(jpeg)
            val pngUri = uri(png)
            val jpegInput = read(jpegUri)
            val pngInput = read(pngUri)
            val rotatedSize = ProPixelSize(64, 96)
            val alphaSize = ProPixelSize(64, 64)
            fun identity(bytes: ByteArray, size: ProPixelSize) =
                ProMaskSourceRef(NamedProjectIdentity.version(bytes), bytes.size.toLong(), size)
            val jpegIdentity = identity(jpegInput, rotatedSize)
            val pngIdentity = identity(pngInput, alphaSize)
            val photos = List(5) { index ->
                if (index % 2 == 0) CollagePhoto(jpegUri.toString(), sourceIdentity = jpegIdentity)
                else CollagePhoto(pngUri.toString(), sourceIdentity = pngIdentity)
            }

            // Expected first and second outer cells on a square artboard with exactly five photos.
            val cells = mapOf(
                CollageTemplate.GRID to (RectF(0f, 0f, 1f / 3, .5f) to RectF(1f / 3, 0f, 2f / 3, .5f)),
                CollageTemplate.SIDE_BY_SIDE to (RectF(0f, 0f, .2f, 1f) to RectF(.2f, 0f, .4f, 1f)),
                CollageTemplate.STACKED to (RectF(0f, 0f, 1f, .2f) to RectF(0f, .2f, 1f, .4f)),
                CollageTemplate.FEATURED to (RectF(0f, 0f, .59f, 1f) to RectF(.59f, 0f, .795f, .5f)),
                CollageTemplate.FILMSTRIP to (RectF(0f, 0f, 1f, .64f) to RectF(0f, .64f, .25f, 1f)),
                CollageTemplate.MAGAZINE to (RectF(0f, 0f, .5f, .53f) to RectF(.5f, 0f, 1f, .53f)),
                CollageTemplate.MOSAIC to (RectF(0f, 0f, .5f, .5f) to RectF(.5f, 0f, 1f, .5f))
            )
            assertEquals(CollageTemplate.entries.toSet(), cells.keys)
            val edge = 360
            val margin = .04f
            val content = 1f - 2f * margin
            fun fittedPixel(bitmap: Bitmap, cell: RectF, source: ProPixelSize, x: Float, y: Float): Int {
                val scale = minOf(cell.width() / source.width, cell.height() / source.height)
                val canvasX = margin + content * (cell.centerX() + (x - .5f) * source.width * scale)
                val canvasY = margin + content * (cell.centerY() + (y - .5f) * source.height * scale)
                return bitmap.getPixel((canvasX * edge).toInt(), (canvasY * edge).toInt())
            }

            val settings = ExportSettings(format = ImageExportFormat.PNG, background = ExportBackground.TRANSPARENT)
            val destination = uri(File(folder, "collage.png").apply { check(createNewFile()) })
            CollageSourceSnapshots(context).use { sources ->
                for ((template, bounds) in cells) {
                    val collage = CollageDocument(photos, CollageLayout(template = template, margin = margin,
                        gap = 0f, cornerRadius = 0f, background = CollageBackground.TRANSPARENT,
                        cellMode = CollageCellMode.FIT))
                    val rendered = runBlocking { sources.render(collage, edge, edge, preview = false) {} }
                    try {
                        val sized = ExportSizing.layout(rendered, settings)
                        try {
                            requireNotNull(resolver.openOutputStream(destination, "wt")).use { output ->
                                assertTrue("$template did not write PNG", ImageExportWriter.write(sized, settings, output))
                            }
                        } finally {
                            if (sized !== rendered) sized.recycle()
                        }
                    } finally { rendered.recycle() }

                    val exported = read(destination)
                    assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), exported.copyOf(8))
                    val output = requireNotNull(BitmapFactory.decodeByteArray(exported, 0, exported.size))
                    try {
                        assertEquals(edge, output.width)
                        assertEquals(edge, output.height)
                        assertTrue("$template lost PNG alpha", output.hasAlpha())
                        assertEquals("$template must have a transparent margin", Color.TRANSPARENT, output.getPixel(3, 3))
                        // The encoded quadrants are red/green above blue/yellow. A clockwise rotation gives blue/red above yellow/green.
                        val rotatedQuadrants = listOf(
                            Triple(.25f, .25f, Color.BLUE), Triple(.75f, .25f, Color.RED),
                            Triple(.25f, .75f, Color.YELLOW), Triple(.75f, .75f, Color.GREEN)
                        )
                        for ((x, y, expected) in rotatedQuadrants) {
                            val actual = fittedPixel(output, bounds.first, rotatedSize, x, y)
                            assertEquals("$template JPEG alpha", 255, Color.alpha(actual))
                            assertTrue("$template JPEG rotation at ($x, $y): expected $expected, got $actual",
                                abs(Color.red(actual) - Color.red(expected)) <= 12 &&
                                    abs(Color.green(actual) - Color.green(expected)) <= 12 &&
                                    abs(Color.blue(actual) - Color.blue(expected)) <= 12)
                        }
                        assertEquals("$template PNG center alpha", pigment,
                            fittedPixel(output, bounds.second, alphaSize, .5f, .5f))
                        assertEquals("$template PNG transparent corner", Color.TRANSPARENT,
                            fittedPixel(output, bounds.second, alphaSize, .2f, .2f))
                    } finally { output.recycle() }
                }
            }
            assertArrayEquals(jpegInput, read(jpegUri))
            assertArrayEquals(pngInput, read(pngUri))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun missingSourceReportsExactTileAndDoesNotSilentlyReplacePhoto() {
        val collage = CollageDocument(
            photos = listOf(
                CollagePhoto("content://ok/one"),
                CollagePhoto("content://missing/two"),
                CollagePhoto("content://ok/three")
            )
        )
        var index = 0
        try {
            CollageRaster.renderWithLoader(collage, 300, 300, true) {
                _, _, _ ->
                if (index++ == 1) throw IllegalStateException("URI permission revoked")
                colored(Color.BLUE)
            }
            throw AssertionError("Expected MissingPhoto failure")
        } catch (error: CollageRaster.MissingPhoto) {
            assertEquals(1, error.position)
            assertTrue(error.message!!.contains("Photo 2"))
        }
    }
}
