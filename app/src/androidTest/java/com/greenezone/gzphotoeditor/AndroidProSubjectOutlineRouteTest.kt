package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.greenezone.gzphotoeditor.editor.*
import com.greenezone.gzphotoeditor.ui.ProWorkspaceScreenContent
import com.greenezone.gzphotoeditor.ui.ProWorkspaceSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AndroidProSubjectOutlineRouteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = rule.activity
    private val resolver get() = context.contentResolver
    private val size = ProPixelSize(64, 64)

    private class Work(initial: ProDocument) {
        val document = mutableStateOf(initial)
        val session = mutableStateOf(ProWorkspaceSession(documentEstablished = true, entryDocument = initial, resetDocument = initial))
        val mounted = mutableStateOf(true)
        val generation = mutableIntStateOf(0)
    }

    @Test
    fun vectorNodesAndLinkedSubjectOutlineSurviveAtomicUndoAndNativeReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-subject-outline-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        var uri: Uri? = null
        var mounted: Work? = null
        try {
            val photoUri = source().also { uri = it }
            val originalBytes = bytes(photoUri)
            val photo = ProImageGeometry.recordImport(ProLayer(photoUri.toString(), name = "Subject photo", layerId = id(1)),
                size, placementId = id(5))
            val knots = listOf(ProGeometryPoint(.15, .15), ProGeometryPoint(.85, .15),
                ProGeometryPoint(.85, .85), ProGeometryPoint(.15, .85)).mapIndexed { index, point ->
                ProCubicNode(id(11 + index), point)
            }
            val guide = ProCubicPath(id(3), id(2), size, listOf(ProCubicContour(id(4), true, knots)),
                ProVectorStyle(fillArgb = Color.BLUE))
            val guideLayer = ProLayer("", name = "Tracing guide", kind = ProLayerKind.SHAPE, layerId = id(2), cubicPath = guide)
            val initial = ProDocument(listOf(photo, guideLayer), background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(initial).also { mounted = it }
            mount(work, storage)

            rule.selectProLayer("Tracing guide")
            rule.openProTool("Shapes")
            tag("pro-cubic-edit-nodes")
            tag("pro-cubic-split-next")
            rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath?.contours?.single()?.nodes?.size == 5 }
            val split = rule.runOnIdle { requireNotNull(work.document.value.layers.last().cubicPath) }
            assertEquals(guide.id, split.id)
            assertEquals(knots.map { it.id }, split.contours.single().nodes.filter { it.id in knots.map { node -> node.id } }.map { it.id })
            assertEquals(ProGeometryPoint(.5, .15), split.contours.single().nodes[1].anchor)
            assertEquals(listOf(Color.GREEN, Color.BLUE), samples(storage, rule.runOnIdle { work.document.value }))

            tag("pro-cubic-remove-node")
            rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath == guide }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value.layers.last().cubicPath == split }

            rule.selectProLayer("Subject photo")
            rule.openProTool("Subject")
            waitEnabled("pro-subject-outline-open")
            tag("pro-subject-outline-open")
            waitText("Trace subject with a path")
            tag("pro-subject-outline-guide-${id(2)}")
            waitEnabled("pro-subject-outline-apply")
            val before = rule.runOnIdle { work.document.value to work.session.value.history }
            touch("Cancel")
            assertEquals(before.first, rule.runOnIdle { work.document.value })
            assertEquals(before.second, rule.runOnIdle { work.session.value.history })

            tag("pro-subject-outline-open")
            tag("pro-subject-outline-guide-${id(2)}")
            waitEnabled("pro-subject-outline-apply")
            tag("pro-subject-outline-apply", scroll = false)
            waitText("Linked outline mask applied.")
            val committed = rule.runOnIdle { work.document.value to work.session.value.history }
            assertEquals(before.second.undo.size + 1, committed.second.undo.size)
            assertEquals(before.first, committed.second.undo.last().document)
            val subject = committed.first.layers.first()
            assertEquals(photo, subject.copy(compoundMask = null))
            assertEquals(id(1), subject.compoundMask?.attachment?.layerId)
            assertEquals(photo.nativePlacementId, subject.compoundMask?.attachment?.placementId)
            assertEquals(split, committed.first.layers.last().cubicPath)
            assertFalse(committed.first.layers.last().visible)
            assertEquals(listOf(Color.TRANSPARENT, Color.GREEN), samples(storage, committed.first))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == before.first }
            assertEquals(listOf(Color.GREEN, Color.BLUE), samples(storage, rule.runOnIdle { work.document.value }))
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == committed.first }
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextReplacement("Subject outline fixture")
            touch("Save")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, "Subject outline fixture"))
            assertEquals(committed.first, saved.content.document)

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            touch("Subject outline fixture", scroll = true)
            rule.waitUntil(15_000) { work.document.value == committed.first }
            assertEquals(listOf(Color.TRANSPARENT, Color.GREEN), samples(storage, rule.runOnIdle { work.document.value }))
            rule.openProTool("Subject")
            tag("pro-subject-outline-open")
            tag("pro-subject-outline-guide-${id(2)}")
            waitText("This outline is already applied.")
            rule.onNodeWithTag("pro-subject-outline-apply").assertIsNotEnabled()
            touch("Cancel")
            assertEquals(committed.first, rule.runOnIdle { work.document.value })
            assertArrayEquals(originalBytes, bytes(photoUri))
        } finally {
            mounted?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            uri?.let { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun linkedSubjectOutlineOwnsItsBackgroundThroughUndoAndNamedReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-outline-background-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var mounted: Work? = null
        try {
            val photoUri = source().also(owned::add)
            val original = bytes(photoUri)
            val sentinel = byteArrayOf(19, 41, 83)
            val output = media("moved-outline-out") { it.write(sentinel) }.also(owned::add)
            val photo = ProImageGeometry.recordImport(
                ProLayer(photoUri.toString(), name = "Subject photo", layerId = id(1)), size, placementId = id(5))
            val outline = listOf(ProGeometryPoint(.15, .15), ProGeometryPoint(.85, .15),
                ProGeometryPoint(.85, .85), ProGeometryPoint(.15, .85)).mapIndexed { index, point ->
                ProCubicNode(id(11 + index), point)
            }
            val guide = ProLayer("", name = "Tracing guide", kind = ProLayerKind.SHAPE, layerId = id(2),
                cubicPath = ProCubicPath(id(3), id(2), size, listOf(ProCubicContour(id(4), true, outline)),
                    ProVectorStyle(fillArgb = Color.BLUE)))
            val initial = ProDocument(listOf(photo, guide), background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(initial).also { mounted = it }
            mount(work, storage, destination(output))

            rule.selectProLayer("Subject photo")
            rule.openProTool("Subject")
            waitEnabled("pro-subject-outline-open")
            tag("pro-subject-outline-open")
            tag("pro-subject-outline-guide-${id(2)}")
            waitEnabled("pro-subject-outline-apply")
            tag("pro-subject-outline-apply", scroll = false)
            waitText("Linked outline mask applied.")
            val (cutout, cutoutHistory) = rule.runOnIdle { work.document.value to work.session.value.history }
            val subject = cutout.layers.first()
            assertEquals(photo, subject.copy(compoundMask = null))
            assertEquals(photo.nativePlacementId, subject.compoundMask?.attachment?.placementId)
            assertEquals(guide.copy(visible = false), cutout.layers.last())
            assertEquals(listOf(Color.TRANSPARENT, Color.GREEN), samples(storage, cutout))

            tag("pro-subject-background-open")
            rule.onNodeWithTag("pro-subject-background-cutout").assertDoesNotExist()
            tag("pro-subject-background-solid")
            tag("pro-subject-background-close")
            rule.runOnIdle {
                assertEquals(cutout, work.document.value)
                assertEquals(cutoutHistory, work.session.value.history)
            }

            tag("pro-subject-background-open")
            tag("pro-subject-background-solid")
            rule.onNodeWithTag("pro-subject-background-colors").performScrollTo().assertIsDisplayed()
            rule.onNodeWithContentDescription("Blue", substring = false).performScrollTo()
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            waitText("Background color set.")
            val backed = rule.runOnIdle {
                val document = work.document.value
                assertEquals(cutout.layers, document.layers.drop(1))
                assertEquals(subject.layerId, document.layers[work.session.value.selectedLayer].layerId)
                assertEquals(cutoutHistory.undo.size + 1, work.session.value.history.undo.size)
                assertEquals(cutout, work.session.value.history.undo.last().document)
                document
            }
            val backedPixels = listOf(0xff368fff.toInt(), Color.GREEN)
            assertEquals(listOf(backedPixels[0], Color.GREEN, Color.GREEN),
                samples(storage, backed, listOf(4 to 4, 24 to 32, 36 to 32)))
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == cutout }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == backed }

            rule.openProTool("Subject")
            tag("pro-subject-outline-open")
            tag("pro-subject-outline-guide-${id(2)}")
            waitText("This outline is already applied.")
            rule.onNodeWithTag("pro-subject-outline-apply").assertIsNotEnabled()
            touch("Cancel")

            val beforeMove = rule.runOnIdle { work.session.value }
            rule.openProTool("Transform")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
                val edge = minOf(width, height).toFloat()
                swipe(center, center + Offset(.19f * edge, 0f), durationMillis = 350)
            }
            rule.waitUntil(15_000) {
                work.document.value.layers.getOrNull(1)?.x?.let { it in 0.66f..0.72f } == true &&
                    work.session.value.contentRevision > beforeMove.contentRevision
            }
            val moved = rule.runOnIdle {
                val movedDocument = work.document.value
                val movedPhoto = movedDocument.layers[1]
                assertEquals(subject.copy(x = movedPhoto.x), movedPhoto)
                assertEquals(listOf(backed.layers.first(), movedPhoto, backed.layers.last()), movedDocument.layers)
                assertEquals(beforeMove.contentRevision + 1, work.session.value.contentRevision)
                assertEquals(beforeMove.sourceRevision, work.session.value.sourceRevision)
                assertEquals(beforeMove.history.undo.size + 1, work.session.value.history.undo.size)
                assertEquals(backed, work.session.value.history.undo.last().document)
                movedDocument
            }
            history("Undo")
            rule.waitUntil(15_000) { work.document.value == backed }
            history("Redo")
            rule.waitUntil(15_000) { work.document.value == moved }

            val project = "Outline with backdrop"
            option("Save project")
            rule.onNode(hasSetTextAction()).performTextReplacement(project)
            touch("Save")
            waitText("Editable Pro project saved")
            val saved = requireNotNull(ProStore.loadNamed(storage, project))
            assertEquals(moved, saved.content.document)
            assertEquals(moved, ProStore.decode(ProStore.encode(moved)))

            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            touch(project, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == moved && work.session.value.saveTarget.savedRef == saved.project
            }
            option("Export image…")
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
            touch("Save PNG")
            rule.waitUntil(15_000) {
                val delivered = bytes(output)
                delivered.size > sentinel.size && delivered.takeLast(PNG_END.size) == PNG_END &&
                    PendingExportJournal(storage.filesDir).read(ExportWorkspace.PRO) == null
            }
            val delivered = bytes(output)
            val png = requireNotNull(BitmapFactory.decodeByteArray(delivered, 0, delivered.size))
            try {
                assertEquals(size.width, png.width)
                assertEquals(size.height, png.height)
                // The neutral vector guide spans 65% of the canvas. Its .15 left edge projects
                // to x=17.44, then moves at least 10.24 px. Pixel 24 changes from green to blue.
                assertEquals(backedPixels[0], png.getPixel(4, 4))
                assertEquals(backedPixels[0], png.getPixel(24, 32))
                assertEquals(Color.GREEN, png.getPixel(36, 32))
            } finally { png.recycle() }

            rule.selectProLayer("Tracing guide")
            rule.openProTool("Subject")
            rule.onNodeWithTag("pro-subject-background-open").assertDoesNotExist()
            assertEquals(moved, rule.runOnIdle { work.document.value })
            rule.selectProLayer("Subject photo")
            rule.openProTool("Subject")
            tag("pro-subject-background-open")
            tag("pro-subject-background-remove")
            waitText("Background layer removed.")
            val movedCutout = cutout.copy(layers = moved.layers.drop(1))
            assertEquals(movedCutout, rule.runOnIdle { work.document.value })
            assertEquals(listOf(Color.TRANSPARENT, Color.GREEN),
                samples(storage, movedCutout, listOf(24 to 32, 36 to 32)))

            tag("pro-subject-background-close")
            assertEquals(moved, requireNotNull(ProStore.loadNamed(storage, project)).content.document)
            assertArrayEquals(original, bytes(photoUri))

            history("Undo")
            rule.waitUntil(15_000) { work.document.value == moved }
            val corrected = paintOutlineAndEditBackground(work, storage, moved, original)
            verifyCorrectedOutlineDelivery(work, storage, project, corrected, output, delivered)
            assertArrayEquals(original, bytes(photoUri))
        } finally {
            mounted?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    private fun paintOutlineAndEditBackground(
        work: Work, storage: Context, moved: ProDocument, original: ByteArray
    ): ProDocument {
        val photo = moved.layers[1]
        val linked = requireNotNull(photo.compoundMask)
        val blue = 0xff368fff.toInt()
        val points = listOf(4 to 4, 24 to 32, 40 to 32, 52 to 32)
        fun withPhoto(layer: ProLayer) = moved.copy(layers = listOf(moved.layers.first(), layer, moved.layers.last()))
        fun completedEdit(before: ProDocument, session: ProWorkspaceSession) = rule.runOnIdle {
            val current = work.session.value
            assertEquals(session.contentRevision + 1, current.contentRevision)
            assertEquals(session.sourceRevision, current.sourceRevision)
            assertEquals(session.history.undo.size + 1, current.history.undo.size)
            assertEquals(before, current.history.undo.last().document)
            assertEquals(photo.layerId, work.document.value.layers[current.selectedLayer].layerId)
            work.document.value
        }

        rule.openProTool("Mask")
        waitEnabled("pro-compound-mask-paint")
        val beforeConversion = rule.runOnIdle { work.session.value }
        tag("pro-compound-mask-paint")
        rule.waitUntil(15_000) { work.document.value.layers[1].paintedMask?.linkedSelection == linked }
        val converted = completedEdit(moved, beforeConversion)
        val mask = requireNotNull(converted.layers[1].paintedMask)
        assertEquals(withPhoto(photo.copy(compoundMask = null, paintedMask = mask)), converted)
        assertEquals(photo.layerId, mask.layerId)
        assertEquals(photo.nativePlacementId, mask.placementId)
        assertEquals(ProMaskSourceRef(NamedProjectIdentity.version(original), original.size.toLong(), size), mask.source)
        assertEquals(listOf(blue, blue, Color.GREEN, Color.GREEN), samples(storage, converted, points))
        rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()

        fun setProgress(tag: String, value: Float) {
            rule.onNodeWithTag(tag).performScrollTo().assertIsEnabled()
                .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
        }
        setProgress("pro-mask-brush-radius", .075f)
        tag("pro-mask-adjust-softness")
        setProgress("pro-mask-brush-softness", 0f)
        tag("pro-mask-brush-mode-conceal")
        rule.onNodeWithTag("pro-mask-brush-mode-conceal").assertIsSelected()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val beforePaint = rule.runOnIdle { work.session.value }
        val dab = Offset(40.5f / size.width - .5f, 32.5f / size.height - .5f)
        rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
            val edge = minOf(width, height).toFloat()
            click(center + dab * edge)
        }
        rule.waitUntil(15_000) { work.document.value.layers[1].paintedMask?.coverage?.strokes?.size == 1 }
        val corrected = completedEdit(converted, beforePaint)
        val editedPhoto = corrected.layers[1]
        val correctedMask = requireNotNull(editedPhoto.paintedMask)
        assertEquals(mask.copy(coverage = correctedMask.coverage), correctedMask)
        assertEquals(0, correctedMask.coverage.strokes.single().target)
        assertEquals(withPhoto(converted.layers[1].copy(paintedMask = correctedMask)), corrected)
        assertEquals(listOf(blue, blue, blue, Color.GREEN), samples(storage, corrected, points))
        assertNull(ProSubjectBackground.cutoutState(editedPhoto.copy(paintedMask = correctedMask.copy(linkedSelection = null))))
        assertNull(ProSubjectBackground.cutoutState(editedPhoto.copy(layerId = id(77))))
        val wire = ProStore.encode(corrected)
        assertEquals(90, org.json.JSONObject(wire).getInt("version"))
        assertEquals(corrected, ProStore.decode(wire))

        rule.openProTool("Subject")
        tag("pro-subject-background-open")
        val staleShow = requireNotNull(rule.onNodeWithTag("pro-subject-background-cutout")
            .performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val beforeShow = rule.runOnIdle { work.session.value }
        tag("pro-subject-background-solid")
        tag("pro-subject-background-close")
        tag("pro-subject-background-open")
        rule.runOnIdle { staleShow() }
        rule.runOnIdle {
            assertEquals(corrected, work.document.value)
            assertEquals(beforeShow.history, work.session.value.history)
            assertEquals(beforeShow.contentRevision, work.session.value.contentRevision)
        }

        tag("pro-subject-background-cutout")
        waitText("Original photo shown.")
        val shown = completedEdit(corrected, beforeShow)
        assertEquals(withPhoto(editedPhoto.copy(paintedMask = correctedMask.copy(enabled = false))), shown)
        assertEquals(listOf(blue, Color.GREEN, Color.GREEN, Color.GREEN), samples(storage, shown, points))
        val beforeRestore = rule.runOnIdle { work.session.value }
        tag("pro-subject-background-cutout")
        waitText("Subject cutout restored.")
        assertEquals(corrected, completedEdit(shown, beforeRestore))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == shown }
        history("Redo")
        rule.waitUntil(15_000) { work.document.value == corrected }

        tag("pro-subject-background-open")
        tag("pro-subject-background-solid")
        val beforeColor = rule.runOnIdle { work.session.value }
        rule.onNodeWithContentDescription("White", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        waitText("Background color set.")
        val white = completedEdit(corrected, beforeColor)
        assertEquals(corrected.layers.first().layerId, white.layers.first().layerId)
        assertEquals(corrected.layers.drop(1), white.layers.drop(1))
        assertEquals(listOf(Color.WHITE, Color.WHITE, Color.WHITE, Color.GREEN), samples(storage, white, points))
        history("Undo")
        rule.waitUntil(15_000) { work.document.value == corrected }
        return corrected
    }

    private fun verifyCorrectedOutlineDelivery(
        work: Work, storage: Context, project: String, corrected: ProDocument, output: Uri, previousPng: ByteArray
    ) {
        option("Save project")
        waitText("Editable Pro project saved")
        val saved = requireNotNull(ProStore.loadNamed(storage, project))
        assertEquals(corrected, saved.content.document)
        rule.runOnIdle {
            work.document.value = ProDocument()
            work.session.value = ProWorkspaceSession()
            work.generation.intValue++
        }
        option("Open project…")
        touch(project, scroll = true)
        rule.waitUntil(15_000) { work.document.value == corrected && work.session.value.saveTarget.savedRef == saved.project }
        rule.selectProLayer("Subject photo")
        rule.openProTool("Subject")
        tag("pro-subject-background-open")
        rule.onNodeWithText("Show original photo").performScrollTo().assertIsDisplayed().assertIsEnabled()
        tag("pro-subject-background-close")
        option("Export image…")
        touch("JPEG · JPG  ▾")
        touch("PNG · Lossless")
        touch("Save PNG")
        rule.waitUntil(15_000) {
            val result = bytes(output)
            result.size > PNG_END.size && !result.contentEquals(previousPng) && result.takeLast(PNG_END.size) == PNG_END &&
                PendingExportJournal(storage.filesDir).read(ExportWorkspace.PRO) == null
        }
        val result = bytes(output)
        val png = requireNotNull(BitmapFactory.decodeByteArray(result, 0, result.size))
        try {
            assertEquals(size.width, png.width)
            assertEquals(size.height, png.height)
            val blue = 0xff368fff.toInt()
            assertEquals(blue, png.getPixel(4, 4))
            assertEquals(blue, png.getPixel(24, 32))
            assertEquals(blue, png.getPixel(40, 32))
            assertEquals(Color.GREEN, png.getPixel(52, 32))
            val expected = ProRaster.renderBoundSources(storage, corrected, size.width, size.height, preview = false)
            try {
                fun pixels(bitmap: Bitmap) = IntArray(size.width * size.height).also {
                    bitmap.getPixels(it, 0, size.width, 0, 0, size.width, size.height)
                }
                assertArrayEquals(pixels(expected), pixels(png))
            } finally { expected.recycle() }
        } finally { png.recycle() }
    }

    @Test
    fun nativeGuidedStrandSurvivesNamedReopenAndAnOwnedMaskCorrection() {
        verifyNativeGuidedStrand(ProPixelSize(1200, 900))
    }

    @Test
    fun nativeGuidedStrandNearThreeMegapixelsReopensAndExportsTheAuthoredMask() {
        verifyNativeGuidedStrand(ProPixelSize(1728, 1728))
    }

    private fun verifyNativeGuidedStrand(native: ProPixelSize) {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-native-guided-strand-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var mounted: Work? = null
        try {
            val body = Color.rgb(224, 32, 64)
            val strand = Color.argb(128, 224, 32, 64)
            val input = source(dimensions = native) { x, y ->
                when {
                    x in 180..500 && y in 230..650 -> body
                    x in 501..840 && y == 450 -> strand
                    x in 501..875 && y in 410..490 -> Color.TRANSPARENT
                    else -> Color.GREEN
                }
            }.also(owned::add)
            val sentinel = byteArrayOf(31, 47, 59, 71)
            val output = media("native-guided-strand-out") { it.write(sentinel) }.also(owned::add)
            val original = bytes(input)
            val originalHash = MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }
            val photo = ProImageGeometry.recordImport(
                ProLayer(input.toString(), name = "Native strand photo", layerId = id(61)), native, placementId = id(62))
            val initial = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = native)
            val work = Work(initial).also { mounted = it }
            mount(work, storage, destination(output))

            fun stroke(x: Int, y: Int, endX: Int = x) {
                rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
                    val scale = minOf(width.toFloat() / native.width, height.toFloat() / native.height)
                    fun point(column: Int) = center + Offset(
                        (column + .5f - native.width / 2f) * scale,
                        (y + .5f - native.height / 2f) * scale
                    )
                    if (x == endX) click(point(x)) else swipe(point(x), point(endX))
                }
            }

            rule.openProTool("Subject")
            waitEnabled("pro-subject-keep")
            stroke(260, 520, 430)
            waitEnabled("pro-subject-undo-guide")
            stroke(620, 450, 820)
            tag("pro-subject-remove")
            stroke(610, 535, 830)
            waitEnabled("pro-subject-run")
            tag("pro-subject-run")
            waitEnabled("pro-subject-apply", 30_000)
            tag("pro-subject-apply")
            rule.waitUntil(20_000) {
                work.document.value.layers.single().paintedMask?.subject?.mask?.sampleSize == native &&
                    work.session.value.history.undo.lastOrNull()?.document == initial
            }
            val applied = rule.runOnIdle { work.document.value }
            val appliedMask = requireNotNull(applied.layers.single().paintedMask)
            val matte = requireNotNull(appliedMask.subject)
            assertEquals(photo.layerId, matte.mask.basis.layerId)
            assertEquals(photo.nativePlacementId, matte.mask.basis.placementId)
            assertEquals(native, matte.mask.basis.source.size)
            assertEquals(original.size.toLong(), matte.mask.basis.source.bytes)
            assertEquals(originalHash, matte.mask.basis.source.sha256)
            assertEquals(
                listOf(ProSubjectHintKind.KEEP, ProSubjectHintKind.KEEP, ProSubjectHintKind.REMOVE),
                matte.guidance.hints.map { it.kind }
            )
            assertEquals(255, matte.mask.coverageAt(740, 450))
            assertEquals(0, matte.mask.coverageAt(740, 449))
            assertEquals(0, matte.mask.coverageAt(740, 535))
            assertEquals(255, matte.mask.coverageAt(290, 520))
            assertEquals(255, matte.mask.coverageAt(390, 520))

            val encoded = org.json.JSONObject(ProStore.encode(applied))
            assertEquals(81, encoded.getInt("version"))
            assertEquals(applied, ProStore.decode(encoded.toString()))
            assertEquals(null, ProStore.decode(encoded.put("version", 80).toString()))
            val ordinary = org.json.JSONObject(ProStore.encode(initial))
            assertEquals(null, ProStore.decode(ordinary.put("version", 81).toString()))

            val name = "Native guided strand"
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(20_000) { work.session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(storage, name))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            touch(name, scroll = true)
            rule.waitUntil(20_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }

            rule.openProTool("Mask")
            waitEnabled("pro-mask-target-mask")
            tag("pro-mask-target-mask")
            waitEnabled("pro-mask-brush-mode-conceal")
            tag("pro-mask-brush-mode-conceal")
            // The reopened document and Mask controls can publish before the image canvas is ready for input.
            rule.waitUntil(20_000) {
                rule.onAllNodesWithContentDescription("Pro editable composition", substring = false)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("pro-mask-target-mask").assertIsSelected()
            rule.onNodeWithTag("pro-mask-brush-mode-conceal").assertIsSelected()
            val priorUndoSize = rule.runOnIdle { work.session.value.history.undo.size }
            stroke(390, 520)
            rule.waitUntil(20_000) {
                work.document.value.layers.single().paintedMask?.coverage?.strokes?.size == 1 &&
                    work.session.value.history.undo.size == priorUndoSize + 1
            }
            val corrected = rule.runOnIdle { work.document.value }
            val correctedMask = requireNotNull(corrected.layers.single().paintedMask)
            assertEquals(appliedMask.id, correctedMask.id)
            assertEquals(matte, correctedMask.subject)
            assertEquals(0, correctedMask.coverage.strokes.single().target)
            assertEquals(applied, rule.runOnIdle { work.session.value.history.undo.last().document })

            option("Export image…")
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
            touch("Save PNG")
            rule.waitUntil(25_000) {
                val data = bytes(output)
                data.size > sentinel.size && data.takeLast(PNG_END.size) == PNG_END &&
                    PendingExportJournal(storage.filesDir).read(ExportWorkspace.PRO) == null
            }
            val export = bytes(output)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(export, 0, export.size))
            try {
                assertEquals(native.width, decoded.width)
                assertEquals(native.height, decoded.height)
                val retainedStrand = decoded.getPixel(740, 450)
                assertEquals(128, Color.alpha(retainedStrand))
                assertEquals(224.0, Color.red(retainedStrand).toDouble(), 1.0)
                assertEquals(32.0, Color.green(retainedStrand).toDouble(), 1.0)
                assertEquals(64.0, Color.blue(retainedStrand).toDouble(), 1.0)
                assertEquals(0, Color.alpha(decoded.getPixel(740, 449)))
                assertEquals(0, Color.alpha(decoded.getPixel(740, 535)))
                assertEquals(body, decoded.getPixel(290, 520))
                assertEquals(0, Color.alpha(decoded.getPixel(390, 520)))
            } finally { decoded.recycle() }

            rule.openProTool("Subject")
            waitEnabled("pro-subject-matte-refine-open", 30_000)
            tag("pro-subject-matte-refine-open")
            tag("pro-subject-matte-refine-feather")
            waitEnabled("pro-subject-matte-refine-apply", 30_000)
            tag("pro-subject-matte-refine-apply")
            val feather = ProSubjectMatteRefinement(ProSubjectMatteOperation.FEATHER, 1)
            rule.waitUntil(20_000) {
                work.document.value.layers.single().paintedMask?.subject?.refinement == feather
            }
            waitEnabled("pro-subject-defringe-open", 30_000)
            tag("pro-subject-defringe-open")
            waitEnabled("pro-subject-defringe-apply", 30_000)
            tag("pro-subject-defringe-apply")
            val cleanup = ProSubjectDefringe()
            rule.waitUntil(20_000) {
                work.document.value.layers.single().paintedMask?.subject?.defringe == cleanup
            }
            val refined = rule.runOnIdle { work.document.value }
            assertEquals(correctedMask.copy(subject = matte.copy(refinement = feather, defringe = cleanup)),
                refined.layers.single().paintedMask)
            assertEquals(refined, ProStore.decode(ProStore.encode(refined)))
            assertEquals(saved, ProStore.loadNamed(storage, name))
            assertArrayEquals(original, bytes(input))
        } finally {
            mounted?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun guidedCutoutRetainsAnUnmarkedTranslucentStrandAndHoleThroughNamedReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-guided-strand-").toFile()
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = folder
        }
        val owned = mutableListOf<Uri>()
        var mounted: Work? = null
        try {
            val body = Color.rgb(224, 32, 64)
            val strand = Color.argb(128, 224, 32, 64)
            val backdrop = Color.GREEN
            val input = source { x, y ->
                when {
                    x in 20..24 && y in 24..28 -> Color.TRANSPARENT
                    x in 8..29 && y in 18..46 -> body
                    x in 30..45 && y == 32 -> strand
                    else -> backdrop
                }
            }.also(owned::add)
            val sentinel = byteArrayOf(31, 47, 59, 71)
            val output = media("guided-strand-out") { it.write(sentinel) }.also(owned::add)
            val original = bytes(input)
            val decodedSource = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
            try {
                assertEquals(128, Color.alpha(decodedSource.getPixel(42, 32)))
                assertEquals(backdrop, decodedSource.getPixel(42, 31))
                assertEquals(0, Color.alpha(decodedSource.getPixel(22, 26)))
                assertEquals(body, decodedSource.getPixel(16, 36))
            } finally { decodedSource.recycle() }
            val photo = ProImageGeometry.recordImport(
                ProLayer(input.toString(), name = "Strand photo", layerId = id(31)), size, placementId = id(32))
            val initial = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
            val work = Work(initial).also { mounted = it }
            mount(work, storage, destination(output))

            rule.openProTool("Subject")
            waitEnabled("pro-subject-keep")
            fun guide(from: Int, to: Int, row: Int) {
                rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
                    val edge = minOf(width, height).toFloat()
                    fun position(x: Int) = center + Offset(
                        ((x + .5f) / size.width - .5f) * edge,
                        ((row + .5f) / size.height - .5f) * edge
                    )
                    swipe(position(from), position(to))
                }
            }
            guide(12, 22, 36)
            waitEnabled("pro-subject-undo-guide")
            tag("pro-subject-remove")
            guide(51, 59, 32)
            waitEnabled("pro-subject-run")
            tag("pro-subject-run")
            waitEnabled("pro-subject-apply")
            tag("pro-subject-before")
            rule.onNodeWithTag("pro-subject-before").assertIsSelected()
            // Before renders asynchronously. Use the After button only once its preview is ready.
            waitEnabled("pro-subject-after")
            tag("pro-subject-after")
            rule.onNodeWithTag("pro-subject-after").assertIsSelected()
            waitEnabled("pro-subject-apply")
            tag("pro-subject-apply")
            rule.waitUntil(15_000) {
                work.document.value.layers.single().paintedMask?.subject != null &&
                    work.session.value.history.undo.lastOrNull()?.document == initial
            }
            val applied = rule.runOnIdle { work.document.value }
            val matte = requireNotNull(applied.layers.single().paintedMask?.subject)
            assertEquals(photo.layerId, matte.mask.basis.layerId)
            assertEquals(photo.nativePlacementId, matte.mask.basis.placementId)
            assertEquals(size, matte.mask.sampleSize)
            assertEquals(listOf(ProSubjectHintKind.KEEP, ProSubjectHintKind.REMOVE), matte.guidance.hints.map { it.kind })
            val (keep, remove) = matte.guidance.hints
            assertTrue(keep.radius < .05f && keep.points.all { it.x < .45f && it.y > .50f })
            assertTrue(remove.radius < .05f && remove.points.all { it.x > .75f })
            // The guide lies inside the body. The solver supplies the distant 1-pixel strand and the hole.
            assertEquals(255, matte.mask.coverageAt(42, 32))
            assertEquals(0, matte.mask.coverageAt(42, 31))
            assertEquals(0, matte.mask.coverageAt(22, 26))
            assertEquals(255, matte.mask.coverageAt(16, 36))
            assertEquals(original.size.toLong(), matte.mask.basis.source.bytes)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(original)
                .joinToString("") { "%02x".format(it) }, matte.mask.basis.source.sha256)

            val name = "Guided translucent strand"
            option("Save project")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
            rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
            rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == name }
            val saved = requireNotNull(ProStore.loadNamed(storage, name))
            assertEquals(applied, saved.content.document)
            rule.runOnIdle {
                work.document.value = ProDocument()
                work.session.value = ProWorkspaceSession()
                work.generation.intValue++
            }
            option("Open project…")
            touch(name, scroll = true)
            rule.waitUntil(15_000) {
                work.document.value == applied && work.session.value.saveTarget.savedRef == saved.project
            }

            option("Export image…")
            touch("JPEG · JPG  ▾")
            touch("PNG · Lossless")
            touch("Save PNG")
            rule.waitUntil(15_000) {
                val data = bytes(output)
                data.size > sentinel.size && data.takeLast(PNG_END.size) == PNG_END &&
                    PendingExportJournal(storage.filesDir).read(ExportWorkspace.PRO) == null
            }
            val export = bytes(output)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(export, 0, export.size))
            try {
                assertEquals(size.width, decoded.width)
                assertEquals(size.height, decoded.height)
                val strandPixel = decoded.getPixel(42, 32)
                assertEquals(128, Color.alpha(strandPixel))
                assertEquals(224.0, Color.red(strandPixel).toDouble(), 1.0)
                assertEquals(32.0, Color.green(strandPixel).toDouble(), 1.0)
                assertEquals(64.0, Color.blue(strandPixel).toDouble(), 1.0)
                assertEquals(0, Color.alpha(decoded.getPixel(42, 31)))
                assertEquals(0, Color.alpha(decoded.getPixel(22, 26)))
                assertEquals(body, decoded.getPixel(16, 36))
            } finally { decoded.recycle() }

            for ((background, expected) in listOf(
                ProBackground.BLACK to Color.rgb(112, 16, 32),
                ProBackground.WHITE to Color.rgb(239, 143, 159)
            )) {
                val rendered = ProRaster.renderBoundSources(storage, applied.copy(background = background),
                    size.width, size.height, preview = false)
                try {
                    val pixel = rendered.getPixel(42, 32)
                    assertEquals(255, Color.alpha(pixel))
                    assertEquals(Color.red(expected).toDouble(), Color.red(pixel).toDouble(), 1.0)
                    assertEquals(Color.green(expected).toDouble(), Color.green(pixel).toDouble(), 1.0)
                    assertEquals(Color.blue(expected).toDouble(), Color.blue(pixel).toDouble(), 1.0)
                    assertEquals(background.argb, rendered.getPixel(42, 31))
                    assertEquals(background.argb, rendered.getPixel(22, 26))
                } finally { rendered.recycle() }
            }
            assertArrayEquals(original, bytes(input))
        } finally {
            mounted?.let { work ->
                rule.runOnIdle { work.mounted.value = false }
                rule.waitForIdle()
            }
            owned.forEach { resolver.delete(it, null, null) }
            folder.deleteRecursively()
        }
    }

    @Test
    fun guidedEqualColorGlassRefinesAndDefringesAnOpaqueHoleThroughNamedReopen() {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "pro-guided-glass-").toFile()
        val owned = mutableListOf<Uri>()
        var mounted: Work? = null
        var outputFolder: File? = null
        Closeable {
            try {
                outputFolder?.let { check(it.deleteRecursively()) { "Could not remove the owned glass output." } }
            } finally {
                check(folder.deleteRecursively()) { "Could not remove the isolated glass fixture." }
            }
        }.use {
            Closeable { owned.forEach { resolver.delete(it, null, null) } }.use {
                Closeable {
                    mounted?.let { work ->
                        rule.runOnIdle { work.mounted.value = false }
                        rule.waitForIdle()
                    }
                }.use {
                    val storage = object : ContextWrapper(context) {
                        private val files = File(folder, "files").apply { check(mkdir()) }
                        override fun getFilesDir() = files
                        override fun getCacheDir() = folder
                    }
                    val background = Color.rgb(120, 120, 120)
                    val glass = Color.argb(128, 120, 120, 120)
                    val rim = Color.rgb(80, 120, 160)
                    val input = source(pendingDownloads = true) { x, y ->
                        when {
                            x in 17..22 && y in 20..26 -> background
                            x in 27..31 && y in 12..51 -> rim
                            x in 8..32 && y in 12..51 -> glass
                            else -> background
                        }
                    }.also(owned::add)
                    val sentinel = byteArrayOf(19, 31, 43, 57)
                    val outputRoot = File(context.filesDir, "collage-package-sources-v1")
                    check(outputRoot.mkdirs() || outputRoot.isDirectory)
                    val outputDirectory = Files.createTempDirectory(outputRoot.toPath(), "pro-guided-glass-").toFile()
                        .also { outputFolder = it }
                    val outputFile = File.createTempFile("gz-glass-edge-out-", ".png", outputDirectory)
                    val output = FileProvider.getUriForFile(context, context.packageName + ".nativework", outputFile)
                    requireNotNull(resolver.openOutputStream(output, "wt")).use { it.write(sentinel) }
                    assertArrayEquals(sentinel, bytes(output))
                    val original = bytes(input)
                    val fixture = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
                    try {
                        assertEquals(glass, fixture.getPixel(11, 35))
                        assertEquals(background, fixture.getPixel(19, 23))
                        assertEquals(background, fixture.getPixel(44, 32))
                        assertEquals(rim, fixture.getPixel(31, 32))
                        assertEquals(glass, fixture.getPixel(32, 32))
                    } finally { fixture.recycle() }
                    val photo = ProImageGeometry.recordImport(
                        ProLayer(input.toString(), name = "Neutral glass", layerId = id(41)), size, placementId = id(42))
                    val initial = ProDocument(listOf(photo), background = ProBackground.TRANSPARENT, canvasSize = size)
                    val work = Work(initial).also { mounted = it }
                    mount(work, storage, destination(output))

                    fun matte() = requireNotNull(work.document.value.layers.single().paintedMask?.subject)
                    fun guide(column: Int, firstRow: Int, lastRow: Int) {
                        rule.onNodeWithTag("pro-canvas").assertIsDisplayed().performTouchInput {
                            val edge = minOf(width, height).toFloat()
                            fun position(row: Int) = center + Offset(
                                ((column + .5f) / size.width - .5f) * edge,
                                ((row + .5f) / size.height - .5f) * edge
                            )
                            if (firstRow == lastRow) click(position(firstRow))
                            else swipe(position(firstRow), position(lastRow))
                        }
                    }
                    rule.openProTool("Subject")
                    waitEnabled("pro-subject-keep")
                    guide(14, 32, 43)
                    waitEnabled("pro-subject-undo-guide")
                    guide(28, 25, 39)
                    tag("pro-subject-remove")
                    guide(36, 25, 39)
                    guide(19, 23, 23)
                    waitEnabled("pro-subject-run")
                    tag("pro-subject-run")
                    waitEnabled("pro-subject-apply")
                    tag("pro-subject-apply")
                    rule.waitUntil(15_000) { work.document.value.layers.single().paintedMask?.subject != null }
                    val extracted = rule.runOnIdle { matte() }
                    assertEquals(photo.layerId, extracted.mask.basis.layerId)
                    assertEquals(photo.nativePlacementId, extracted.mask.basis.placementId)
                    assertEquals(ProMaskSourceRef(NamedProjectIdentity.version(original),
                        original.size.toLong(), size), extracted.mask.basis.source)
                    val (bodyGuide, rimGuide, outsideGuide, holeGuide) = extracted.guidance.hints
                    assertEquals(listOf(ProSubjectHintKind.KEEP, ProSubjectHintKind.KEEP,
                        ProSubjectHintKind.REMOVE, ProSubjectHintKind.REMOVE), extracted.guidance.hints.map { it.kind })
                    for ((hint, column) in listOf(bodyGuide to 14, rimGuide to 28, outsideGuide to 36, holeGuide to 19)) {
                        assertTrue(hint.points.all { kotlin.math.abs(it.x * 64 - (column + .5f)) < .5f })
                    }

                    // The guides are equidistant from the glass edge. Its premultiplied RGB is
                    // (60, 60, 60); both opaque neighbors have the same channel sum.
                    // The identical alpha plus color crossing costs give a 128 tie.
                    for (row in 31..33) {
                        assertEquals(255, extracted.mask.coverageAt(31, row))
                        assertEquals(128, extracted.mask.coverageAt(32, row))
                        assertEquals(0, extracted.mask.coverageAt(33, row))
                    }
                    assertEquals(255, extracted.mask.coverageAt(11, 35))
                    assertEquals(0, extracted.mask.coverageAt(19, 23))
                    assertEquals(0, extracted.mask.coverageAt(44, 32))

                    rule.openProTool("Subject")
                    waitEnabled("pro-subject-matte-refine-open")
                    tag("pro-subject-matte-refine-open")
                    tag("pro-subject-matte-refine-feather")
                    waitText("Radius · 1 source px")
                    waitEnabled("pro-subject-matte-refine-apply")
                    tag("pro-subject-matte-refine-apply")
                    val feather = ProSubjectMatteRefinement(ProSubjectMatteOperation.FEATHER, 1)
                    rule.waitUntil(15_000) { matte().refinement == feather }
                    assertEquals(extracted.copy(refinement = feather), rule.runOnIdle { matte() })
                    waitEnabled("pro-subject-defringe-open")
                    tag("pro-subject-defringe-open")
                    waitEnabled("pro-subject-defringe-apply")
                    tag("pro-subject-defringe-apply")
                    rule.waitUntil(15_000) { matte().defringe == ProSubjectDefringe() }
                    assertEquals(extracted.copy(refinement = feather, defringe = ProSubjectDefringe()),
                        rule.runOnIdle { matte() })
                    val edited = rule.runOnIdle { work.document.value }

                    val name = "Guided neutral glass"
                    option("Save project")
                    rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(name)
                    rule.onNode(hasText("Save", substring = false) and hasAnyAncestor(isDialog()))
                        .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
                    rule.waitUntil(15_000) { work.session.value.saveTarget.savedRef?.name == name }
                    val saved = requireNotNull(ProStore.loadNamed(storage, name))
                    assertEquals(edited, saved.content.document)
                    rule.runOnIdle {
                        work.document.value = ProDocument()
                        work.session.value = ProWorkspaceSession()
                        work.generation.intValue++
                    }
                    option("Open project…")
                    touch(name, scroll = true)
                    rule.waitUntil(15_000) {
                        work.document.value == edited && work.session.value.saveTarget.savedRef == saved.project
                    }
                    option("Export image…")
                    touch("JPEG · JPG  ▾")
                    touch("PNG · Lossless")
                    touch("Save PNG")
                    rule.waitUntil(15_000) {
                        val data = bytes(output)
                        data.size > sentinel.size && data.takeLast(PNG_END.size) == PNG_END &&
                            PendingExportJournal(storage.filesDir).read(ExportWorkspace.PRO) == null
                    }
                    val decoded = requireNotNull(resolver.openInputStream(output)?.use(BitmapFactory::decodeStream))
                    try {
                        assertEquals(size.width, decoded.width)
                        assertEquals(size.height, decoded.height)
                        assertEquals(glass, decoded.getPixel(11, 35))
                        assertEquals(0, decoded.getPixel(19, 23))
                        assertEquals(0, decoded.getPixel(44, 32))
                        // Feather gives (255 + 2*255 + 128)/4 = 223 at the opaque rim.
                        assertEquals(223, Color.alpha(decoded.getPixel(31, 32)))
                        // The center stays at matte 128. Source alpha 128 is applied once.
                        val cleaned = decoded.getPixel(32, 32)
                        assertEquals(64, Color.alpha(cleaned))
                        assertEquals(80.0, Color.red(cleaned).toDouble(), 2.0)
                        assertEquals(120.0, Color.green(cleaned).toDouble(), 2.0)
                        assertEquals(160.0, Color.blue(cleaned).toDouble(), 2.0)
                    } finally { decoded.recycle() }
                    assertArrayEquals(original, bytes(input))
                }
            }
        }
    }

    private fun mount(work: Work, environment: Context, picker: ActivityResultRegistryOwner? = null) {
        val registryOwner = picker ?: rule.activity
        rule.setContent {
            if (work.mounted.value) key(work.generation.intValue) {
                CompositionLocalProvider(LocalContext provides environment,
                    LocalActivityResultRegistryOwner provides registryOwner) {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        ProWorkspaceScreenContent(
                            document = work.document.value, onDocument = { work.document.value = it },
                            onBack = {}, onSwitch = {}, session = work.session.value,
                            onSession = { work.session.value = it }
                        )
                    }
                }
            }
        }
    }

    private fun source(
        pendingDownloads: Boolean = false, dimensions: ProPixelSize = size, pixel: ((Int, Int) -> Int)? = null
    ): Uri = media("source", pendingDownloads) { stream ->
        val image = Bitmap.createBitmap(dimensions.width, dimensions.height, Bitmap.Config.ARGB_8888)
        try {
            if (pixel == null) image.eraseColor(Color.GREEN)
            else {
                val row = IntArray(dimensions.width)
                for (y in 0 until dimensions.height) {
                    for (x in row.indices) row[x] = pixel(x, y)
                    image.setPixels(row, 0, dimensions.width, 0, y, dimensions.width, 1)
                }
            }
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
        } finally { image.recycle() }
    }

    private fun media(role: String, pendingDownloads: Boolean = false, write: (OutputStream) -> Unit): Uri {
        val collection = if (pendingDownloads) MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-outline-$role-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
            if (!pendingDownloads) assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun destination(uri: Uri) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.StartActivityForResult)
                val request = input as Intent
                check(request.action == Intent.ACTION_CREATE_DOCUMENT && request.type == "image/png")
                dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
    }

    private fun bytes(uri: Uri) = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun samples(
        env: Context, doc: ProDocument, points: List<Pair<Int, Int>> = listOf(4 to 4, 32 to 32)
    ): List<Int> {
        val image = ProRaster.renderBoundSources(env, doc, size.width, size.height, preview = false)
        val png = try {
            ByteArrayOutputStream().also { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { image.recycle() }
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        return try { points.map { (x, y) -> decoded.getPixel(x, y) } } finally { decoded.recycle() }
    }

    private fun waitEnabled(value: String, timeoutMillis: Long = 15_000) {
        rule.waitUntil(timeoutMillis) {
            rule.onAllNodesWithTag(value).fetchSemanticsNodes().singleOrNull()?.let {
                !it.config.contains(SemanticsProperties.Disabled)
            } == true
        }
    }

    private fun history(label: String) =
        rule.onNodeWithContentDescription(label).assertIsEnabled().performTouchInput { click(center) }

    private fun option(label: String) {
        touch("Options")
        touch(label, scroll = true)
    }

    private fun tag(value: String, scroll: Boolean = true) {
        val item = rule.onNodeWithTag(value)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun touch(label: String, scroll: Boolean = false) {
        val item = rule.onNodeWithText(label)
        if (scroll) item.performScrollTo()
        item.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    private fun waitText(value: String) =
        rule.waitUntil(15_000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }

    private fun id(n: Int) = "80000000-0000-4000-8000-" + n.toString().padStart(12, '0')

    private companion object {
        val PNG_END = byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126).toList()
    }
}
