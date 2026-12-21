package com.greenezone.gzphotoeditor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowId
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.isPopupLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifPhotoFrame
import com.greenezone.gzphotoeditor.editor.GifPhotoSource
import com.greenezone.gzphotoeditor.editor.GifPhotoTrack
import com.greenezone.gzphotoeditor.editor.GifSize
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.ProjectKind
import com.greenezone.gzphotoeditor.editor.ProjectSaveIntent
import com.greenezone.gzphotoeditor.editor.ProjectSaveResult
import com.greenezone.gzphotoeditor.ui.GifRootRecoveryStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifPhotoCaptionAccessibilityTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val resolver get() = context.contentResolver
    private val rootFile get() = File(context.filesDir, "gz_gif_last_root")
    private val exportJournal get() = File(context.filesDir, "pending-exports/GIF.json")

    private data class NamedBytes(val payload: ByteArray, val identity: ByteArray)
    private data class History(val owner: String, val name: String, val route: String,
                               val selected: String, val recipe: String)
    private data class Original(val bytes: Long, val sha256: String)
    private data class Root(val bytes: ByteArray, val revision: Long, val tool: String,
                            val current: History, val saved: NamedProjectRef, val sources: Map<String, Original>,
                            val savedRecipe: String, val undo: List<History>, val redo: List<History>)

    private enum class Surface { ACTIVITY, POPUP, DIALOG }
    private enum class GifEntry { EMPTY_VIDEO, NAMED_PHOTO }

    private data class Host(
        val activity: MainActivity, val window: Window, val decor: View, val token: IBinder,
        val focus: WindowId, val frame: Rect, val densityDpi: Int
    )

    private data class NativeWindow(
        val view: View, val decor: View, val token: IBinder, val focus: WindowId, val id: Int
    )

    private data class GifEditor(
        val window: NativeWindow, val layout: LayoutInfo, val optionsId: Int, val bodyId: Int,
        val frame: Rect, val contentFrame: Rect
    )

    private data class CaptionDialog(val titleId: Int, val fieldId: Int, val captionLabelId: Int)

    private data class Target(
        val window: NativeWindow, val actionId: Int, val bounds: Rect, val labelBounds: Rect,
        val visibleFrame: Rect, val captionDialog: CaptionDialog? = null,
        val captionsGeometry: CaptionsPopupGeometry? = null
    )

    @Test
    fun compactNamedPhotoCaptionCancelPreservesOwner() {
        assertTrue("This check requires an exclusive fresh API 29 or 35 emulator",
            (Build.VERSION.SDK_INT == 29 || Build.VERSION.SDK_INT == 35) &&
                (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"))
        val automation = instrumentation.uiAutomation
        assertEquals("0", ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("am get-current-user")).bufferedReader().use { it.readText().trim() })
        assertAbsentFamily(rootFile)
        assertAbsentFamily(exportJournal)

        val name = "Caption cancel " + UUID.randomUUID().toString().take(12)
        val colors = listOf(Color.RED, Color.BLUE)
        val uris = listOf(publishPhoto("gz-recover-red.png", colors[0]), publishPhoto("gz-recover-blue.png", colors[1]))
        assertEquals("Two distinct returned original URIs", 2, uris.toSet().size)
        val originals = uris.associateWith(::readOriginal)
        val frames = uris.mapIndexed { index, uri ->
            val raw = originals.getValue(uri)
            assertDecodedPhoto(raw, colors[index])
            val source = GifPhotoSource.verify(context, uri, expected = null, checkActive = {})
            assertEquals("Exact original bytes at the verified URI", Original(raw.size.toLong(), sha(raw)),
                Original(source.bytes, source.sha256))
            assertEquals(32, source.size.width)
            assertEquals(32, source.size.height)
            GifPhotoFrame(UUID.randomUUID().toString(), uri.toString(), 450, source)
        }
        val sourceProof = originals.map { (uri, raw) -> uri.toString() to Original(raw.size.toLong(), sha(raw)) }.toMap()
        assertEquals("Distinct original PNG hashes", 2, sourceProof.values.map { it.sha256 }.toSet().size)
        val forward = GifDocument(frames = uris.map(Uri::toString), delayMs = 450,
            size = GifSize.SMALL, forever = false, photoTrack = GifPhotoTrack(frames))
        val forwardRecipe = GifStore.encodeRecovery(forward)
        val saved = synchronized(GifStore) {
            val (payload, identity) = namedPaths(name)
            assertAbsentFamily(payload)
            assertAbsentFamily(identity)
            (GifStore.saveNamed(context, ProjectSaveIntent.Create(name), forward) as ProjectSaveResult.Saved).project
        }
        assertEquals(name, saved.name)
        val originalNamed = namedBytes(saved)
        assertArrayEquals(GifStore.encode(forward).toByteArray(Charsets.UTF_8), originalNamed.payload)

        val service = requireNotNull(automation.serviceInfo)
        service.flags = service.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = service

        // The check-only, disposable guest retains the raw project and both originals through
        // Activity destruction and VM retirement, including on an incomplete action.
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            val (startHost, chooserButton) = setupClick(automation, activity,
                ActionScope(Surface.ACTIVITY, hasContentDescription("Choose editing workspace", substring = false)),
                "workspace chooser")
            val (_, chooserPopup) = setupClick(automation, activity,
                ActionScope(Surface.POPUP, exactText("GIF maker"),
                    listOf(exactText("Photo editing"), exactText("Collage maker"))),
                "GIF workspace", startHost, after = chooserButton)
            val emptyAdmission = ActionAdmission("placed compact empty GIF editor before the named Open")
            val (host, preOpen) = await(20_000, emptyAdmission) { cutoff ->
                if (!closed(automation, chooserPopup, cutoff, emptyAdmission)) return@await null
                emptyAdmission.stage = "no current focused empty GIF editor on the original Activity and viewport"
                val sameActivity = onMain(cutoff) { measureHost(activity) } ?: return@await emptyAdmission.refused()
                if (sameActivity != startHost) return@await emptyAdmission.refused("empty GIF editor changed Activity or viewport")
                val editor = measureGifEditor(automation, sameActivity, GifEntry.EMPTY_VIDEO, cutoff) ?: return@await emptyAdmission.refused()
                emptyAdmission.reached(Reached.TRANSITION_SETTLED)
                sameActivity to editor
            }
            val (_, optionsButton) = setupClick(automation, activity,
                ActionScope(Surface.ACTIVITY, hasTestTag("workspace-options")), "GIF Options before Open", host) { cutoff ->
                check(measureGifEditor(automation, host, GifEntry.EMPTY_VIDEO, cutoff) == preOpen) {
                    "The measured empty GIF editor changed before Options"
                }
            }
            val (_, openPopup) = setupClick(automation, activity,
                ActionScope(Surface.POPUP, exactText("Open project…"),
                    listOf(hasTestTag("workspace-command-open_secondary_media")),
                    row = hasTestTag("workspace-command-open_project")),
                "named Open", host, after = optionsButton) { cutoff ->
                check(attachedEditor(host, preOpen, cutoff)) { "The mounted empty GIF editor changed behind Options" }
            }
            val (_, namedShelf) = setupClick(automation, activity,
                ActionScope(
                    Surface.DIALOG, exactText(name), listOf(exactText("Saved GIF projects")),
                    namedDelete = hasContentDescription("Delete $name", substring = false)
                ),
                "exact named GIF", host, after = openPopup, priorMustClose = true) { cutoff ->
                check(attachedEditor(host, preOpen, cutoff)) { "The mounted empty GIF editor changed behind the named shelf" }
                assertCustody(saved, originalNamed, originals)
            }

            val photoAdmission = ActionAdmission("placed compact editor and acknowledged named PHOTO owner")
            val (initial, photoEditor) = await(25_000, photoAdmission) { cutoff ->
                if (!closed(automation, namedShelf, cutoff, photoAdmission)) return@await null
                photoAdmission.stage = "no current focused named PHOTO editor on the original Activity and viewport"
                val editor = measureGifEditor(automation, host, GifEntry.NAMED_PHOTO, cutoff) ?: return@await photoAdmission.refused()
                photoAdmission.reached(Reached.OWNED_COMPOSE_SURFACE)
                photoAdmission.stage = "no exact acknowledged named PHOTO owner"
                val authority = readRoot()?.takeIf {
                    it.current.recipe == forwardRecipe && it.saved == saved &&
                        it.current.route == "PHOTOS" && it.current.selected == frames.first().id
                } ?: return@await photoAdmission.refused()
                photoAdmission.reached(Reached.TRANSITION_SETTLED)
                authority to editor
            }
            assertEquals("PHOTOS", initial.current.route)
            assertEquals(name, initial.current.name)
            assertEquals(frames.first().id, initial.current.selected)
            assertEquals(forwardRecipe, initial.savedRecipe)
            assertEquals(sourceProof, initial.sources)
            assertTrue(initial.redo.isEmpty())
            assertCustody(saved, originalNamed, originals)
            assertAbsentFamily(exportJournal)

            val main = clickNative(automation, host, Surface.ACTIVITY, "Tools", expectedEditor = photoEditor,
                atAction = {
                    assertAbsentFamily(exportJournal)
                    assertCustody(saved, originalNamed, originals)
                    assertExactPhotoRoot(initial, "before Tools")
                })
            val popup = clickNative(automation, host, Surface.POPUP, "Captions", after = main,
                revealScope = ActionScope(Surface.POPUP, exactText("Captions"),
                    listOf(exactText("Photos"), exactText("Output colors")), measureCaptionsPopup = true),
                underlyingEditor = photoEditor,
                atAction = {
                    assertAbsentFamily(exportJournal)
                    assertCustody(saved, originalNamed, originals)
                    assertExactPhotoRoot(initial, "before Captions")
                })
            val captionsAdmission = ActionAdmission("popup closed and the same owner acknowledged Captions")
            val captions = await(25_000, captionsAdmission) { cutoff ->
                if (!closed(automation, popup, cutoff, captionsAdmission)) return@await null
                captionsAdmission.stage = "no focused original Activity after Tools popup retirement"
                if (!hostReady(automation, host, cutoff)) return@await captionsAdmission.refused()
                captionsAdmission.reached(Reached.OWNED_COMPOSE_SURFACE)
                captionsAdmission.stage = "no acknowledged Captions state"
                val current = readRoot()?.takeIf { it.tool == "CAPTIONS" } ?: return@await captionsAdmission.refused()
                captionsAdmission.reached(Reached.TRANSITION_SETTLED)
                current
            }
            assertEquals("Only the deck may change", initial.copy(bytes = captions.bytes, tool = "CAPTIONS"), captions)
            assertCustody(saved, originalNamed, originals)

            val add = clickNative(automation, host, Surface.ACTIVITY, "Add timed caption", after = popup,
                atAction = { assertCaptionCustody(captions, saved, originalNamed, originals) })
            val dialog = clickNative(automation, host, Surface.DIALOG, "Cancel", after = add,
                captionScope = ActionScope(Surface.DIALOG, exactText("Cancel"), timedCaption = true),
                underlyingEditor = photoEditor,
                atAction = { assertCaptionCustody(captions, saved, originalNamed, originals) })

            val restoredCaptionAction = ActionScope(Surface.ACTIVITY, exactText("Add timed caption"))
            val cancelAdmission = ActionAdmission("caption editor detached and same mounted PHOTO preview regained focus")
            await(25_000, cancelAdmission) { cutoff ->
                if (!closed(automation, dialog, cutoff, cancelAdmission)) return@await null
                cancelAdmission.stage = "waiting for the same focused named PHOTO editor"
                val restoredEditor = measureGifEditor(automation, host, GifEntry.NAMED_PHOTO, cutoff)
                if (restoredEditor == null) {
                    cancelAdmission.refused()
                    return@await null
                }
                cancelAdmission.insist("Cancel restored the original mounted PHOTO editor") { restoredEditor == photoEditor }
                cancelAdmission.reached(Reached.OWNED_COMPOSE_SURFACE)
                val ready = readScopedAction(automation, host, restoredCaptionAction, cutoff, cancelAdmission)
                    ?.visibleTarget ?: return@await null
                if (!cancelAdmission.passes("restored Add timed caption belongs to the restored editor window") {
                        ready.window == restoredEditor.window
                    }) return@await null
                if (!cancelAdmission.passes("restored Add timed caption fits the focused service window") {
                        systemFocus(automation, ready.window)?.contains(ready.bounds) == true
                    }) return@await null
                cancelAdmission.reached(Reached.SERVICE_FOCUS)
                cancelAdmission.stage = "original PHOTO owner and raw custody after Cancel"
                assertCaptionCustody(captions, saved, originalNamed, originals)
                cancelAdmission.reached(Reached.TRANSITION_SETTLED)
                Unit
            }
        }
    }

    private fun assertCaptionCustody(
        expected: Root, named: NamedProjectRef, namedBytes: NamedBytes, originals: Map<Uri, ByteArray>
    ) {
        assertAbsentFamily(exportJournal)
        assertExactPhotoRoot(expected, "across editor open and Cancel")
        assertCustody(named, namedBytes, originals)
    }

    private fun assertExactPhotoRoot(expected: Root, checkpoint: String) {
        val observed = requireNotNull(readRoot()) { "The mounted PHOTO recovery authority disappeared $checkpoint" }
        assertArrayEquals("Exact acknowledged PHOTO root $checkpoint", expected.bytes, observed.bytes)
        assertEquals(expected.copy(bytes = observed.bytes), observed)
    }

    private fun exactText(label: String) = hasText(label, substring = false)

    private data class ActionScope(
        val surface: Surface,
        val label: SemanticsMatcher,
        val anchors: List<SemanticsMatcher> = emptyList(),
        val row: SemanticsMatcher? = null,
        val timedCaption: Boolean = false,
        val namedDelete: SemanticsMatcher? = null,
        val measureCaptionsPopup: Boolean = false
    )

    private data class ActionSlot(
        val window: NativeWindow, val roleId: Int?, val labelId: Int, val actionId: Int, val scrollId: Int?
    )

    private data class ScopedGeometry(
        val row: Rect, val actionUncut: ComposeRect?, val actionClip: ComposeRect,
        val labelUncut: ComposeRect?, val labelClip: ComposeRect, val touch: ComposeRect,
        val viewport: Rect?, val reverse: Boolean?, val offset: Float?, val maximum: Float?,
        val firstFailure: String?
    ) {
        var namedSafety: String? = null

        fun describe(reason: String): String = "$reason, first geometry gate=${firstFailure ?: "passed"}, " +
            "row=$row, action uncut=$actionUncut, action clipped=$actionClip, " +
            "label uncut=$labelUncut, label clipped=$labelClip, touch=$touch, viewport=$viewport, " +
            "scroll reverse=$reverse, offset=$offset, maximum=$maximum" +
            (namedSafety?.let { ", $it" } ?: "")
    }

    private data class ScreenExtent(val left: Double, val top: Double, val right: Double, val bottom: Double) {
        val hasArea: Boolean get() = left < right && top < bottom

        fun intersect(other: ScreenExtent) = ScreenExtent(
            maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom)
        )

        fun contains(other: ScreenExtent): Boolean =
            hasArea && other.hasArea && left <= other.left && top <= other.top &&
                right >= other.right && bottom >= other.bottom

        fun enclosingRect() = Rect(kotlin.math.floor(left).toInt(), kotlin.math.floor(top).toInt(),
            kotlin.math.ceil(right).toInt(), kotlin.math.ceil(bottom).toInt())
    }

    private fun Rect.screenExtent() = ScreenExtent(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())

    private data class Api29CaptionsEnclosingBounds(
        val frame: Rect, val predictedService: Rect, val elevationPx: Float, val surfaceInsetPx: Int,
        val anchorToken: IBinder, val layoutX: Int, val layoutY: Int
    ) {
        fun describe(reported: Rect?): String =
            "raw=${reported?.toShortString()}, predicted=${predictedService.toShortString()}, " +
                "decor/root=${frame.toShortString()}, z=$elevationPx, autoInset=$surfaceInsetPx"
    }

    private data class CaptionsPopupGeometry(
        val slot: ActionSlot, val root: ViewRootForTest, val coordinates: LayoutCoordinates, val origin: Offset,
        val action: ScreenExtent, val label: ScreenExtent, val hit: ScreenExtent,
        val actionClip: ScreenExtent, val labelClip: ScreenExtent, val touchClip: ScreenExtent,
        val viewport: ScreenExtent, val providerAction: Rect? = null,
        val api29Bounds: Api29CaptionsEnclosingBounds? = null
    ) {
        val outsideHorizontally: Boolean get() = hit.left < viewport.left || hit.right > viewport.right
        val tooTall: Boolean get() = hit.bottom - hit.top > viewport.bottom - viewport.top

        fun fits(bounds: ScreenExtent): Boolean =
            bounds.contains(action) && bounds.contains(label) && bounds.contains(hit) &&
                bounds.contains(actionClip) && bounds.contains(labelClip) && bounds.contains(touchClip)

        fun gap(direction: Float): Double =
            maxOf(0.0, if (direction > 0f) hit.bottom - viewport.bottom else viewport.top - hit.top)

        private fun relativeY(bounds: ScreenExtent): ScreenExtent =
            bounds.copy(top = bounds.top - hit.top, bottom = bounds.bottom - hit.top)

        fun sameRevealSlot(other: CaptionsPopupGeometry): Boolean =
            slot == other.slot && root === other.root && coordinates === other.coordinates &&
                origin == other.origin && viewport == other.viewport &&
                relativeY(hit) == other.relativeY(other.hit) && relativeY(action) == other.relativeY(other.action) &&
                relativeY(label) == other.relativeY(other.label)

        fun revealDistance(position: Float?, maximum: Float?): Float? {
            if (slot.scrollId == null || providerAction != null || position == null || maximum == null ||
                !position.isFinite() || !maximum.isFinite() || position !in 0f..maximum ||
                maximum >= Int.MAX_VALUE.toFloat() || outsideHorizontally || tooTall) return null
            val direction = when {
                gap(-1f) > 0.0 -> -1f
                gap(1f) > 0.0 -> 1f
                else -> return null
            }
            val pixels = kotlin.math.ceil(gap(direction))
            val slack = if (direction > 0f) hit.top - viewport.top else viewport.bottom - hit.bottom
            val travel = if (direction > 0f) maximum.toDouble() - position else position.toDouble()
            if (pixels > slack || pixels > kotlin.math.floor(travel)) return null
            return direction * pixels.toFloat()
        }

        fun describe(gate: String, service: Rect? = null, nativeBounds: Rect? = null): String =
            "$gate, " + (api29Bounds?.let { it.describe(service) + ", " } ?: "") +
                "action=$action, label=$label, hit=$hit, clipped action=$actionClip, " +
                "clipped label=$labelClip, clipped touch=$touchClip, popup viewport=$viewport, service=$service, " +
                "expected Android action=$providerAction, sampled Android bounds=$nativeBounds"
    }

    private fun CaptionsPopupGeometry.fitsService(reported: Rect): Boolean {
        if (Build.VERSION.SDK_INT != 29) return fits(reported.screenExtent())
        val measured = api29Bounds ?: return false
        return reported == measured.predictedService && fits(measured.frame.screenExtent())
    }

    private data class NamedShelfCheck(
        val refusal: String?, val geometry: String? = null,
        val reveal: NamedShelfReveal? = null, val visibilityFailure: String? = null
    )

    private data class NamedShelfReveal(
        val target: ComposeRect, val screenOrigin: Offset,
        val left: Double, val top: Double, val right: Double, val bottom: Double
    ) {
        val isEmpty: Boolean get() = left >= right || top >= bottom
        val tooTall: Boolean get() = target.bottom.toDouble() - target.top > bottom - top
        val outsideHorizontally: Boolean get() = target.left < left || target.right > right

        fun gap(direction: Float): Double =
            maxOf(0.0, if (direction > 0f) target.bottom.toDouble() - bottom else top - target.top)

        fun oppositeSlack(direction: Float): Double =
            if (direction > 0f) target.top.toDouble() - top else bottom - target.bottom

        fun fits(): Boolean = !outsideHorizontally && gap(-1f) == 0.0 && gap(1f) == 0.0

        fun sameSlot(other: NamedShelfReveal): Boolean =
            screenOrigin == other.screenOrigin && left == other.left && top == other.top &&
                right == other.right && bottom == other.bottom && target.left == other.target.left && target.right == other.target.right &&
                target.height == other.target.height

        fun distance(position: Float?, maximum: Float?): Float? {
            if (position == null || maximum == null || !position.isFinite() || !maximum.isFinite() ||
                position !in 0f..maximum || maximum >= Int.MAX_VALUE.toFloat() || tooTall || outsideHorizontally) return null
            val direction = when {
                gap(-1f) > 0.0 -> -1f
                gap(1f) > 0.0 -> 1f
                else -> return null
            }
            val pixels = kotlin.math.ceil(gap(direction))
            if (pixels > oppositeSlack(direction)) return null
            val travel = if (direction > 0f) maximum.toDouble() - position else position.toDouble()
            val amount = minOf(pixels, kotlin.math.floor(travel))
            return if (amount > 0.0) direction * amount.toFloat() else null
        }
    }

    private data class MeasuredAction(
        val slot: ActionSlot, val row: Rect, val viewport: Rect, val scroll: Float?, val maxScroll: Float?,
        val visibleTarget: Target?, val captions: CaptionsPopupGeometry? = null
    ) {
        // Diagnostics must not participate in the existing action/reveal equality checks.
        lateinit var geometry: ScopedGeometry
        var namedShelfReveal: NamedShelfReveal? = null

        fun sameRevealSlot(other: MeasuredAction): Boolean {
            val popup = captions
            if (popup != null) return other.captions != null &&
                maxScroll == other.maxScroll && popup.sameRevealSlot(other.captions)
            return other.captions == null && slot == other.slot && viewport == other.viewport && maxScroll == other.maxScroll &&
                row.left == other.row.left && row.right == other.row.right && row.height() == other.row.height() &&
                sameNamedRevealSlot(other.namedShelfReveal)
        }

        private fun sameNamedRevealSlot(other: NamedShelfReveal?): Boolean {
            val named = namedShelfReveal
            return if (named == null || other == null) named == other else named.sameSlot(other)
        }

        fun sameActionSample(other: MeasuredAction): Boolean =
            this == other && namedShelfReveal == other.namedShelfReveal

        fun revealAdvanceTo(other: MeasuredAction, direction: Float): Double {
            val popup = captions
            if (popup != null) return (popup.hit.top - requireNotNull(other.captions).hit.top) * direction
            val named = namedShelfReveal ?: return ((row.top - other.row.top) * direction).toDouble()
            return (named.target.top.toDouble() - requireNotNull(other.namedShelfReveal).target.top) * direction
        }

        fun revealGap(direction: Float): Double = captions?.gap(direction) ?: namedShelfReveal?.gap(direction) ?: gap(direction).toDouble()

        fun eligibleRevealDistance(): Float? {
            val popup = captions
            if (popup != null) return popup.revealDistance(scroll, maxScroll)
            val named = namedShelfReveal ?: return revealDistance()
            return if (visibleTarget == null) named.distance(scroll, maxScroll) else null
        }

        fun gap(direction: Float): Int =
            (if (direction > 0f) row.bottom - viewport.bottom else viewport.top - row.top).coerceAtLeast(0)

        fun revealDistance(): Float? {
            val position = scroll ?: return null
            val maximum = maxScroll ?: return null
            if (visibleTarget != null || !position.isFinite() || !maximum.isFinite() || position !in 0f..maximum ||
                row.height() > viewport.height() || row.left < viewport.left || row.right > viewport.right) return null
            return when {
                gap(-1f) > 0 && position > 0f -> -minOf(gap(-1f).toFloat(), position)
                gap(1f) > 0 && position < maximum -> minOf(gap(1f).toFloat(), maximum - position)
                else -> null
            }
        }

        fun describe(reason: String): String {
            val popup = captions ?: return geometry.describe(reason)
            return popup.describe("$reason, scroll=$scroll, maximum=$maxScroll")
        }

        fun revealRefusal(reason: String, expectedDirection: Float? = null): String {
            val popup = captions
            if (popup != null) {
                val gate = when {
                    popup.outsideHorizontally -> "horizontal overflow"
                    popup.tooTall -> "row exceeds the viewport height"
                    slot.scrollId == null -> "no current vertical scroll container"
                    else -> "unavailable measured directional travel or opposite-edge slack"
                }
                return describe("$reason, insufficiency=$gate, gap above=${popup.gap(-1f)}, " +
                    "gap below=${popup.gap(1f)}, required direction=$expectedDirection")
            }
            val position = scroll
            val maximum = maxScroll
            val named = namedShelfReveal
            val upwardGap = revealGap(-1f)
            val downwardGap = revealGap(1f)
            val insufficiency = when {
                visibleTarget != null -> "row is already fully visible"
                slot.scrollId == null -> "no vertical scroll container"
                position == null || maximum == null -> "vertical range unavailable"
                !position.isFinite() || !maximum.isFinite() || position !in 0f..maximum -> "invalid vertical range"
                named != null && maximum >= Int.MAX_VALUE.toFloat() -> "vertical range is not measured"
                (named?.tooTall ?: (row.height() > viewport.height())) -> "row is taller than the viewport"
                (named?.outsideHorizontally ?: (row.left < viewport.left || row.right > viewport.right)) ->
                    "row exceeds the horizontal viewport"
                upwardGap == 0.0 && downwardGap == 0.0 -> "zero vertical row gap at the failed geometry gate"
                upwardGap > 0.0 && position <= 0f -> "upper clip at the start of the scroll range"
                downwardGap > 0.0 && position >= maximum -> "lower clip at the end of the scroll range"
                named != null && kotlin.math.ceil(maxOf(upwardGap, downwardGap)) >
                    named.oppositeSlack(if (upwardGap > 0.0) -1f else 1f) -> "no whole-pixel reveal without opposite-edge clipping"
                named != null && (if (upwardGap > 0.0) position.toDouble() else maximum.toDouble() - position) < 1.0 ->
                    "less than one pixel remains in the required scroll direction"
                expectedDirection != null -> "only the opposite reveal direction is eligible"
                else -> "no eligible vertical reveal"
            }
            return geometry.describe(
                "$reason, insufficiency=$insufficiency, gap above=$upwardGap, gap below=$downwardGap, " +
                    "required direction=$expectedDirection"
            )
        }
    }

    private data class Reveal(val before: MeasuredAction, val distance: Float, var progress: MeasuredAction? = null) {
        val direction = if (distance > 0f) 1f else -1f
    }

    private enum class Reached {
        PREDECESSOR_RETIRED, OWNED_COMPOSE_SURFACE, EXACT_COMPOSE_LABEL, COMPOSE_ACTION,
        REVEAL_PROGRESS, MEASURED_COMPOSE_TARGET, SERVICE_FOCUS, NATIVE_ROOT, NATIVE_TREE,
        VISIBLE_NATIVE_LABEL, NATIVE_ACTION, NATIVE_PROVIDER, PREDISPATCH_GUARD,
        CURRENT_COMPOSE_TARGET, CURRENT_NATIVE_LABEL, CURRENT_NATIVE_ANCESTRY,
        CURRENT_NATIVE_ACTION, CURRENT_NATIVE_ROOT, ACTION_ACCEPTED, TRANSITION_SETTLED
    }

    private data class Attempt(val phase: Int, val ordinal: Int, val text: String) {
        fun atLeast(other: Attempt) = phase > other.phase || (phase == other.phase && ordinal >= other.ordinal)
    }

    private class ActionAdmission(private val description: String) {
        @Volatile private var active = Attempt(0, 0, "awaiting the first surface observation")
        @Volatile private var lastRefusal: Attempt? = null
        @Volatile private var furthestAttempt: Attempt? = null
        @Volatile private var furthestRefusal: Attempt? = null
        @Volatile private var furthestCompleted: Reached? = null
        private var phase = 0
        private var ordinal = 0
        var reveal: Reveal? = null

        var stage: String
            get() = active.text
            set(value) {
                val next = Attempt(phase, ++ordinal, value)
                active = next
                val previous = furthestAttempt
                if (previous == null || next.atLeast(previous)) furthestAttempt = next
            }

        fun beginPoll() {
            phase = 0
            ordinal = 0
            active = Attempt(0, 0, "starting the next observation")
        }

        fun reached(point: Reached) {
            if (point.ordinal > (furthestCompleted?.ordinal ?: -1)) furthestCompleted = point
            val next = point.ordinal + 1
            if (next > phase) {
                phase = next
                ordinal = 0
            }
        }

        fun refused(reason: String = stage): Nothing? {
            val failed = active.copy(text = reason)
            active = failed
            lastRefusal = failed
            val attempted = furthestAttempt
            if (attempted == null || failed.atLeast(attempted)) furthestAttempt = failed
            val previous = furthestRefusal
            if (previous == null || failed.atLeast(previous)) furthestRefusal = failed
            return null
        }

        fun passes(gate: String, read: () -> Boolean): Boolean {
            stage = gate
            val accepted = read()
            if (!accepted) refused()
            return accepted
        }

        fun <T : Any> sample(gate: String, read: () -> T?): T? {
            stage = gate
            return read() ?: refused()
        }

        fun insist(gate: String, read: () -> Boolean) {
            check(passes(gate, read)) { status() }
        }

        fun status() = "$description (active: $stage; latest refusal: ${lastRefusal?.text ?: "none"}; " +
            "furthest attempted: ${furthestAttempt?.text ?: "none"}; furthest refusal: ${furthestRefusal?.text ?: "none"}; " +
            "furthest completed: ${furthestCompleted?.name ?: "none"})"
    }

    private fun placed(node: SemanticsNode): Boolean =
        node.layoutInfo.isAttached && node.layoutInfo.isPlaced && !node.layoutInfo.isDeactivated &&
            node.layoutInfo.coordinates.isAttached

    private fun uncutBounds(node: SemanticsNode): ComposeRect? {
        val position = node.positionInRoot
        val size = node.size
        if (!position.x.isFinite() || !position.y.isFinite() || size.width <= 0 || size.height <= 0) return null
        return ComposeRect(position.x, position.y, position.x + size.width, position.y + size.height)
    }

    private fun touchEnvelope(node: SemanticsNode, uncut: ComposeRect): ComposeRect? {
        val layout = node.layoutInfo
        val coordinates = layout.coordinates
        val size = node.size
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        // These shelf buttons have no transform. Confirm the public layout is the same
        // translation-only click coordinator before expanding its uncut bounds.
        if (coordinates.size != size ||
            coordinates.localToRoot(Offset.Zero) != uncut.topLeft ||
            coordinates.localToRoot(Offset(width, 0f)) != uncut.topRight ||
            coordinates.localToRoot(Offset(0f, height)) != uncut.bottomLeft ||
            coordinates.localToRoot(Offset(width, height)) != uncut.bottomRight) return null
        val minimum = with(layout.density) { layout.viewConfiguration.minimumTouchTargetSize.toSize() }
        if (!minimum.width.isFinite() || !minimum.height.isFinite() ||
            minimum.width < 0f || minimum.height < 0f) return null
        val horizontal = maxOf(0f, (minimum.width - width) / 2f)
        val vertical = maxOf(0f, (minimum.height - height) / 2f)
        return ComposeRect(
            uncut.left - horizontal, uncut.top - vertical,
            uncut.right + horizontal, uncut.bottom + vertical
        )
    }

    private fun ComposeRect.enclosesTouch(other: ComposeRect): Boolean =
        other.isEmpty || (left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom)

    private fun verifiedShelfScreenOrigin(
        rootCoordinates: LayoutCoordinates, view: View
    ): Offset? {
        if (!rootCoordinates.isAttached) return null
        val size = rootCoordinates.size
        if (size.width <= 0 || size.height <= 0 || size.width != view.width || size.height != view.height) return null
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        val screenOrigin = rootCoordinates.localToScreen(Offset.Zero)
        if (screenOrigin == Offset.Unspecified || !screenOrigin.x.isFinite() || !screenOrigin.y.isFinite()) return null
        val corners = listOf(Offset(width, 0f), Offset(0f, height), Offset(width, height))
        // The current shared root supplies the actual translation, including fractional pixels.
        if (corners.any { point ->
                val actual = rootCoordinates.localToScreen(point)
                actual == Offset.Unspecified || !actual.x.isFinite() || !actual.y.isFinite() ||
                    actual != screenOrigin + point
            }) return null
        return screenOrigin
    }

    private fun ComposeRect.hasFiniteEdges(): Boolean =
        left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()

    private fun api29CaptionsEnclosingBounds(
        host: Host, window: NativeWindow, surface: ScreenExtent, admission: ActionAdmission
    ): Api29CaptionsEnclosingBounds? {
        val decor = window.decor
        val view = window.view
        admission.stage = "API29 Captions uses the owning stock PopupLayout subpanel"
        if (decor === host.decor) return admission.refused(
            "API29 Captions decor expected a separate popup, actual Activity decor"
        )
        val contentParent = view.parent
        if (contentParent !== decor) return admission.refused(
            "API29 Captions content parent expected popup decor, actual ${if (contentParent == null) "absent" else "different"}"
        )
        if (view.rootView !== decor) return admission.refused(
            "API29 Captions content root expected popup decor, actual different root"
        )
        if (decor.rootView !== decor) return admission.refused(
            "API29 Captions popup decor expected top-level root, actual nested root"
        )
        if (!isPopupLayout(decor)) return admission.refused(
            "API29 Captions decor expected Compose PopupLayout, actual different layout"
        )
        val viewOwner = view.findViewTreeLifecycleOwner()
        if (viewOwner !== host.activity) return admission.refused(
            "API29 Captions content owner expected owning Activity, actual ${if (viewOwner == null) "absent" else "different"}"
        )
        val decorOwner = decor.findViewTreeLifecycleOwner()
        if (decorOwner !== host.activity) return admission.refused(
            "API29 Captions decor owner expected owning Activity, actual ${if (decorOwner == null) "absent" else "different"}"
        )
        if (!view.isAttachedToWindow) return admission.refused("API29 Captions content attached expected true, actual false")
        if (!decor.isAttachedToWindow) return admission.refused("API29 Captions decor attached expected true, actual false")
        if (!view.isShown) return admission.refused("API29 Captions content shown expected true, actual false")
        if (!decor.isShown) return admission.refused("API29 Captions decor shown expected true, actual false")
        if (!view.hasWindowFocus()) return admission.refused("API29 Captions content focus expected true, actual false")
        if (!decor.hasWindowFocus()) return admission.refused("API29 Captions decor focus expected true, actual false")
        val viewToken = view.windowToken
        if (viewToken !== window.token) return admission.refused(
            "API29 Captions content token expected measured popup, actual ${if (viewToken == null) "absent" else "different"}"
        )
        val decorToken = decor.windowToken
        if (decorToken !== window.token) return admission.refused(
            "API29 Captions decor token expected measured popup, actual ${if (decorToken == null) "absent" else "different"}"
        )
        if (window.token === host.token) return admission.refused(
            "API29 Captions window token expected separate popup, actual Activity token"
        )
        val decorWindowId = decor.windowId
        if (decorWindowId != window.focus) return admission.refused(
            "API29 Captions decor window identity expected measured popup, actual ${if (decorWindowId == null) "absent" else "different"}"
        )
        val viewWindowId = view.windowId
        if (viewWindowId != window.focus) return admission.refused(
            "API29 Captions content window identity expected measured popup, actual ${if (viewWindowId == null) "absent" else "different"}"
        )
        val decorDisplay = decor.display?.displayId
        if (decorDisplay != Display.DEFAULT_DISPLAY) return admission.refused(
            "API29 Captions decor display expected ${Display.DEFAULT_DISPLAY}, actual ${decorDisplay ?: "absent"}"
        )
        val viewDisplay = view.display?.displayId
        if (viewDisplay != Display.DEFAULT_DISPLAY) return admission.refused(
            "API29 Captions content display expected ${Display.DEFAULT_DISPLAY}, actual ${viewDisplay ?: "absent"}"
        )
        if (host.activity.isInMultiWindowMode) return admission.refused(
            "API29 Captions owning Activity multi-window mode expected false, actual true"
        )
        if (host.activity.isInPictureInPictureMode) return admission.refused(
            "API29 Captions owning Activity picture-in-picture mode expected false, actual true"
        )

        val decorParams = decor.layoutParams ?: return admission.refused(
            "API29 Captions decor layout parameters expected present, actual absent"
        )
        val params = decorParams as? WindowManager.LayoutParams ?: return admission.refused(
            "API29 Captions decor layout parameters expected window parameters, actual different kind"
        )
        val anchorToken = host.decor.applicationWindowToken ?: return admission.refused(
            "API29 Captions Activity anchor token expected present, actual absent"
        )
        val popupAnchor = params.token
        if (popupAnchor !== anchorToken) return admission.refused(
            "API29 Captions popup anchor expected Activity application token, actual ${if (popupAnchor == null) "absent" else "different"}"
        )
        val hostToken = host.decor.windowToken
        if (hostToken !== host.token) return admission.refused(
            "API29 Captions Activity token expected measured host, actual ${if (hostToken == null) "absent" else "different"}"
        )
        val type = params.type
        if (type != WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL) return admission.refused(
            "API29 Captions window type expected ${WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL}, actual $type"
        )
        val format = params.format
        if (format != PixelFormat.TRANSLUCENT) return admission.refused(
            "API29 Captions window format expected ${PixelFormat.TRANSLUCENT}, actual $format"
        )
        val gravity = params.gravity
        val expectedGravity = Gravity.START or Gravity.TOP
        if (gravity != expectedGravity) return admission.refused(
            "API29 Captions window gravity expected $expectedGravity, actual $gravity"
        )
        val flags = params.flags
        val unsupportedFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_SCALED
        val unsupported = flags and unsupportedFlags
        if (unsupported != 0) return admission.refused(
            "API29 Captions unsupported window flags expected 0, actual $unsupported, flags=$flags, mask=$unsupportedFlags"
        )
        val horizontalMargin = params.horizontalMargin
        if (horizontalMargin != 0f) return admission.refused(
            "API29 Captions horizontal window margin expected 0.0, actual $horizontalMargin"
        )
        val verticalMargin = params.verticalMargin
        if (verticalMargin != 0f) return admission.refused(
            "API29 Captions vertical window margin expected 0.0, actual $verticalMargin"
        )

        val screen = IntArray(2).also(decor::getLocationOnScreen)
        val decorLocal = IntArray(2).also(decor::getLocationInWindow)
        val viewLocal = IntArray(2).also(view::getLocationInWindow)
        val frame = Rect(screen[0], screen[1], screen[0] + decor.width, screen[1] + decor.height)
        if (!decor.matrix.isIdentity) return admission.refused(
            "API29 Captions decor matrix expected identity, actual nonidentity, root=$surface, decor=${frame.toShortString()}"
        )
        if (!view.matrix.isIdentity) return admission.refused(
            "API29 Captions content matrix expected identity, actual nonidentity, root=$surface, decor=${frame.toShortString()}"
        )
        if (frame.isEmpty) return admission.refused(
            "API29 Captions decor frame expected positive area, actual ${frame.toShortString()}, root=$surface"
        )
        if (surface != frame.screenExtent()) return admission.refused(
            "API29 Captions unscaled decor frame expected Compose root=$surface, actual decor=${frame.toShortString()}"
        )
        if (decorLocal.any { it != 0 }) return admission.refused(
            "API29 Captions decor location in window expected [0, 0], actual ${decorLocal.contentToString()}"
        )
        if (viewLocal.any { it != 0 }) return admission.refused(
            "API29 Captions content location in window expected [0, 0], actual ${viewLocal.contentToString()}"
        )
        val density = decor.resources.displayMetrics.density
        if (!density.isFinite()) return admission.refused("API29 Captions decor density expected finite, actual $density")
        val expectedDensity = host.densityDpi.toFloat() / android.util.DisplayMetrics.DENSITY_DEFAULT
        if (density != expectedDensity) return admission.refused(
            "API29 Captions decor density expected $expectedDensity, actual $density"
        )
        val z = decor.z
        if (!z.isFinite()) return admission.refused("API29 Captions decor Z expected finite, actual $z")
        val elevation = decor.elevation
        val expectedElevation = 8f * density
        if (elevation != expectedElevation) return admission.refused(
            "API29 Captions decor elevation expected $expectedElevation px, actual $elevation px, density=$density"
        )
        val translationZ = decor.translationZ
        if (translationZ != 0f) return admission.refused(
            "API29 Captions decor translation Z expected 0.0 px, actual $translationZ px"
        )
        if (z != elevation) return admission.refused(
            "API29 Captions decor Z expected measured elevation $elevation px, actual $z px"
        )
        // Compose UI 1.11 PopupLayout sets elevation before adding its own top-level view.
        // Android 10 allocates ceil(2 * Z) auto insets and applies the surface origin to
        // the accessibility enclosing rectangle. Predict it from the view, never from the raw delta.
        val inset = kotlin.math.ceil(2.0 * z).toInt()
        if (inset <= 0) return admission.refused("API29 Captions popup has no positive automatic surface inset")
        val predictedService = Rect(frame).apply { offset(-inset, -inset) }
        return Api29CaptionsEnclosingBounds(frame, predictedService, z, inset, anchorToken, params.x, params.y)
    }

    private fun measureCaptionsPopup(
        root: ViewRootForTest, window: NativeWindow, host: Host, sampled: ScopedNodes, admission: ActionAdmission
    ): MeasuredAction? {
        val (roleId, label, action, scroll, _, offset, maximum) = sampled
        val coordinates = action.layoutInfo.coordinates.findRootCoordinates()
        admission.stage = "Captions action, label and scroll viewport share the attached popup root"
        if (root.view !== window.view || action.root !== root || label.root !== root ||
            label.layoutInfo.coordinates.findRootCoordinates() !== coordinates ||
            scroll != null && (scroll.root !== root || scroll.layoutInfo.coordinates.findRootCoordinates() !== coordinates)) {
            return admission.refused()
        }
        admission.stage = "Captions popup root projects by a finite screen translation"
        val origin = verifiedShelfScreenOrigin(coordinates, window.view) ?: return admission.refused()
        fun screen(bounds: ComposeRect) = ScreenExtent(
            origin.x.toDouble() + bounds.left, origin.y.toDouble() + bounds.top,
            origin.x.toDouble() + bounds.right, origin.y.toDouble() + bounds.bottom
        )
        val windowFrame = Rect().also(window.decor::getWindowVisibleDisplayFrame)
        val scrollClip = scroll?.boundsInRoot
        val actionUncut = uncutBounds(action)
        val labelUncut = uncutBounds(label)
        val actionClip = action.boundsInRoot
        val labelClip = label.boundsInRoot
        val touch = action.touchBoundsInRoot
        admission.stage = "Captions uncut action, label and viewport are finite and placed"
        if (actionUncut == null || labelUncut == null || actionUncut.isEmpty || labelUncut.isEmpty ||
            listOf(actionUncut, labelUncut, actionClip, labelClip, touch).any { !it.hasFiniteEdges() } ||
            scrollClip?.hasFiniteEdges() == false) return admission.refused()
        val minimum = with(action.layoutInfo.density) { action.layoutInfo.viewConfiguration.minimumTouchTargetSize.toSize() }
        if (!minimum.width.isFinite() || minimum.width < 0f ||
            !minimum.height.isFinite() || minimum.height < 0f) return admission.refused()
        val extraX = maxOf(0f, (minimum.width - actionUncut.width) / 2f)
        val extraY = maxOf(0f, (minimum.height - actionUncut.height) / 2f)
        // The action semantics coordinator supplies uncut geometry even when its current clip is empty.
        val fullTouch = ComposeRect(
            actionUncut.left - extraX, actionUncut.top - extraY,
            actionUncut.right + extraX, actionUncut.bottom + extraY
        )
        val rootSize = coordinates.size
        val surface = screen(ComposeRect(0f, 0f, rootSize.width.toFloat(), rootSize.height.toFloat()))
        var viewport = surface.intersect(windowFrame.screenExtent()).intersect(host.frame.screenExtent())
        if (scrollClip != null) viewport = viewport.intersect(screen(scrollClip))
        val slot = ActionSlot(window, roleId, label.id, action.id, scroll?.id)
        val proof = CaptionsPopupGeometry(
            slot, root, coordinates, origin, screen(actionUncut), screen(labelUncut), screen(fullTouch),
            screen(actionClip), screen(labelClip), screen(touch), viewport
        )
        if (!viewport.hasArea || !fullTouch.hasFiniteEdges() ||
            !proof.hit.contains(proof.action) || !proof.hit.contains(proof.label)) {
            return admission.refused(proof.describe("Captions has no usable viewport or full action/label target"))
        }
        val visible = viewport.contains(proof.hit)
        val current = if (visible) {
            if (!proof.fits(viewport) || !proof.actionClip.contains(proof.action) ||
                !proof.labelClip.contains(proof.label) || !proof.touchClip.contains(proof.hit) ||
                !proof.touchClip.contains(proof.actionClip) || !proof.touchClip.contains(proof.labelClip)) {
                return admission.refused(proof.describe("the fitting Captions row has unexplained action, label or touch clipping"))
            }
            // Provider equality uses its independently rounded root region. Physical fit uses the exact extents above.
            val first = coordinates.localToScreen(Offset(touch.left.roundToInt().toFloat(), touch.top.roundToInt().toFloat()))
            val last = coordinates.localToScreen(Offset(touch.right.roundToInt().toFloat(), touch.bottom.roundToInt().toFloat()))
            if (first == Offset.Unspecified || last == Offset.Unspecified ||
                !first.x.isFinite() || !first.y.isFinite() || !last.x.isFinite() || !last.y.isFinite() ||
                first.x >= last.x || first.y >= last.y) {
                return admission.refused(proof.describe("Captions provider projection has no finite nonempty region"))
            }
            val api29Bounds = if (Build.VERSION.SDK_INT == 29) {
                api29CaptionsEnclosingBounds(host, window, surface, admission) ?: return null
            } else null
            proof.copy(providerAction = Rect(
                kotlin.math.floor(first.x).toInt(), kotlin.math.floor(first.y).toInt(),
                kotlin.math.ceil(last.x).toInt(), kotlin.math.ceil(last.y).toInt()
            ), api29Bounds = api29Bounds)
        } else {
            fun agreesWithViewport(full: ScreenExtent, observed: ScreenExtent): Boolean {
                val expected = full.intersect(viewport)
                return if (expected.hasArea) full.contains(observed) && observed.contains(expected)
                else !observed.intersect(viewport).hasArea
            }
            if (!agreesWithViewport(proof.action, proof.actionClip) || !agreesWithViewport(proof.label, proof.labelClip) ||
                !agreesWithViewport(proof.hit, proof.touchClip)) {
                return admission.refused(proof.describe("Captions clipping disagrees with the placed row and its viewport"))
            }
            proof
        }
        val target = current.providerAction?.let { provider ->
            Target(window, action.id, provider, current.labelClip.enclosingRect(), viewport.enclosingRect(), captionsGeometry = current)
        }
        val measured = MeasuredAction(slot, current.hit.enclosingRect(), viewport.enclosingRect(), offset, maximum, target, current)
        if (target == null) {
            admission.refused(measured.describe("full Captions action, label and touch exceed the live viewport"))
        } else {
            admission.stage = measured.describe("full Captions action, label and touch fit the live viewport")
            admission.reached(Reached.MEASURED_COMPOSE_TARGET)
        }
        return measured
    }

    private fun namedShelfCheck(
        scoped: List<SemanticsNode>, matcher: SemanticsMatcher, action: SemanticsNode,
        openUncut: ComposeRect?, actionClip: ComposeRect, labelUncut: ComposeRect?, labelClip: ComposeRect,
        openTouch: ComposeRect, windowAndHost: Rect, scrollClip: ComposeRect?,
        rootCoordinates: LayoutCoordinates, screenOrigin: Offset
    ): NamedShelfCheck {
        val matches = scoped.filter { matcher.matches(it) }
        if (matches.size != 1) return NamedShelfCheck(
            if (matches.isEmpty()) "same-project Delete is missing" else "same-project Delete is ambiguous"
        )
        val delete = matches.single()
        val rowParent = action.layoutInfo.parentInfo
        if (delete.id == action.id || rowParent == null || delete.layoutInfo.parentInfo !== rowParent ||
            !placed(delete) || !isEnabled().matches(delete) ||
            delete.config.getOrNull(SemanticsActions.OnClick)?.action == null) {
            return NamedShelfCheck("same-project Delete is not the current actionable sibling")
        }
        if (delete.root !== action.root || delete.layoutInfo.coordinates.findRootCoordinates() !== rootCoordinates) {
            return NamedShelfCheck("same-project Delete has a different Compose root")
        }
        if (openUncut == null || labelUncut == null) return NamedShelfCheck("uncut named Open action or label is unavailable")
        val openEnvelope = touchEnvelope(action, openUncut)
            ?: return NamedShelfCheck("uncut Open touch bounds are unavailable")
        val deleteEnvelope = uncutBounds(delete)?.let { touchEnvelope(delete, it) }
            ?: return NamedShelfCheck("uncut Delete touch bounds are unavailable")
        val deleteTouch = delete.touchBoundsInRoot
        val minimum = with(action.layoutInfo.density) { 48.dp.toPx() }
        if (!minimum.isFinite() || minimum <= 0f) return NamedShelfCheck("Open target density is unavailable")
        if (!openTouch.hasFiniteEdges() || !deleteTouch.hasFiniteEdges() || !actionClip.hasFiniteEdges() ||
            !labelClip.hasFiniteEdges() || !openEnvelope.hasFiniteEdges() || !deleteEnvelope.hasFiniteEdges() ||
            scrollClip?.hasFiniteEdges() == false) return NamedShelfCheck("named shelf bounds are not finite")
        // Keep the native window intersection and the unrounded scroll clip in the same root space.
        val reveal = NamedShelfReveal(
            openEnvelope, screenOrigin,
            maxOf(windowAndHost.left.toDouble() - screenOrigin.x, scrollClip?.left?.toDouble() ?: Double.NEGATIVE_INFINITY),
            maxOf(windowAndHost.top.toDouble() - screenOrigin.y, scrollClip?.top?.toDouble() ?: Double.NEGATIVE_INFINITY),
            minOf(windowAndHost.right.toDouble() - screenOrigin.x, scrollClip?.right?.toDouble() ?: Double.POSITIVE_INFINITY),
            minOf(windowAndHost.bottom.toDouble() - screenOrigin.y, scrollClip?.bottom?.toDouble() ?: Double.POSITIVE_INFINITY)
        )
        val usableWidth = minOf(openTouch.right.toDouble(), reveal.right) - maxOf(openTouch.left.toDouble(), reveal.left)
        val usableHeight = minOf(openTouch.bottom.toDouble(), reveal.bottom) - maxOf(openTouch.top.toDouble(), reveal.top)
        val dimensions = "root pixels, screen origin=$screenOrigin, minimum Open=$minimum, " +
            "usable Open=$usableWidth × $usableHeight, unrounded target and viewport=$reveal, " +
            "Delete envelope=$deleteEnvelope, Delete touch=$deleteTouch"
        val refusal = when {
            reveal.isEmpty -> "named shelf unrounded effective viewport is unavailable"
            !openEnvelope.enclosesTouch(openTouch) || !deleteEnvelope.enclosesTouch(deleteTouch) ->
                "clipped touch exceeds its independently measured envelope"
            openEnvelope.width < minimum || openEnvelope.height < minimum -> "uncut Open target is below 48 dp"
            openEnvelope.overlaps(deleteEnvelope) -> "Open and same-project Delete targets overlap"
            !openEnvelope.enclosesTouch(labelUncut) -> "uncut label exceeds the full Open target"
            else -> null
        }
        val visibilityFailure = when {
            !reveal.fits() -> "full Open target exceeds the unrounded viewport"
            !actionClip.enclosesTouch(openUncut) -> "Open action is clipped"
            !labelClip.enclosesTouch(labelUncut) -> "Open label is clipped"
            !openTouch.enclosesTouch(openEnvelope) || !openTouch.enclosesTouch(labelUncut) -> "Open touch or label is clipped"
            usableWidth < minimum || usableHeight < minimum -> "effective Open target is below 48 dp in the current viewport"
            else -> null
        }
        return NamedShelfCheck(refusal, dimensions, reveal, visibilityFailure)
    }

    private data class ScopedNodes(
        val roleId: Int?, val label: SemanticsNode, val action: SemanticsNode, val scroll: SemanticsNode?,
        val reverse: Boolean?, val offset: Float?, val maximum: Float?,
        val scoped: List<SemanticsNode>
    )

    private fun readScopedNodes(root: ViewRootForTest, scope: ActionScope, admission: ActionAdmission): ScopedNodes? {
        val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
        admission.stage = "no unique expected window role in the focused Compose root"
        val role = when (scope.surface) {
            Surface.ACTIVITY -> null
            Surface.POPUP -> nodes.singleOrNull { isPopup().matches(it) } ?: return admission.refused()
            Surface.DIALOG -> nodes.singleOrNull { isDialog().matches(it) } ?: return admission.refused()
        }
        val scoped = nodes.filter { node ->
            if (role != null) generateSequence(node) { it.parent }.any { it.id == role.id }
            else !(hasAnyAncestor(isPopup()) or hasAnyAncestor(isDialog())).matches(node)
        }
        admission.stage = "expected surface anchors are missing or ambiguous"
        if (scope.anchors.any { anchor -> scoped.count { anchor.matches(it) } != 1 }) return admission.refused()
        admission.reached(Reached.OWNED_COMPOSE_SURFACE)
        val matches = scoped.filter { scope.label.matches(it) }
        admission.stage = when (matches.size) {
            0 -> "exact row is missing on the current surface"
            1 -> "exact row lacks the current action matcher"
            else -> "duplicate exact rows on the current surface"
        }
        val label = matches.singleOrNull() ?: return admission.refused()
        admission.reached(Reached.EXACT_COMPOSE_LABEL)
        admission.stage = "exact row lacks the current action matcher"
        val identities = scoped.mapTo(mutableSetOf()) { it.id }
        val ancestry = generateSequence(label) { it.parent }.takeWhile { it.id in identities }.toList()
        val action = ancestry.firstOrNull { it.config.contains(SemanticsActions.OnClick) } ?: return admission.refused()
        if (scope.row != null && !scope.row.matches(action)) return admission.refused()
        admission.stage = "exact current row is disabled"
        if (!isEnabled().matches(action)) return admission.refused()
        admission.reached(Reached.COMPOSE_ACTION)
        admission.stage = "current scroll container uses the supported direction"
        val scroll = ancestry.dropWhile { it.id != action.id }.drop(1).firstOrNull {
            it.config.contains(SemanticsActions.ScrollBy) &&
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
        }
        val range = scroll?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val reverse = range?.reverseScrolling
        if (reverse == true) return admission.refused(
            "reversed vertical scroll, offset and maximum unevaluated, geometry unevaluated"
        )
        val offset = range?.value?.invoke()
        val maximum = range?.maxValue?.invoke()

        admission.stage = "exact action or label is not laid out in its current viewport"
        if (!placed(action) || !placed(label) || (scroll != null && !placed(scroll))) return admission.refused()
        return ScopedNodes(role?.id, label, action, scroll, reverse, offset, maximum, scoped)
    }

    private fun readScopedAction(
        automation: UiAutomation, host: Host, scope: ActionScope, cutoff: Long, admission: ActionAdmission,
        after: NativeWindow? = null, dispatch: ((MeasuredAction, SemanticsNode, SemanticsNode?) -> Unit)? = null
    ): MeasuredAction? {
        admission.stage = "no unique focused default-display app window"
        val activeId = withWindows(automation) { windows ->
            val focused = windows.singleOrNull { it.isFocused } ?: return@withWindows null
            focused.id.takeIf { it >= 0 && focused.isActive && focused.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        } ?: return admission.refused()
        val roots = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes(false)
            .mapNotNull { it.root as? ViewRootForTest }.distinct()
        return onMain(cutoff) {
            admission.stage = "original Activity or viewport is unavailable"
            if (measureHost(host.activity) != host) return@onMain admission.refused()
            admission.stage = "no unique current Compose root for the focused service window"
            val (root, window) = roots.mapNotNull { candidate ->
                val native = focusedWindow(candidate.view) ?: return@mapNotNull null
                if (native.id == activeId && native.view.findViewTreeLifecycleOwner() === host.activity &&
                    configMatches(native.view, host)) candidate to native else null
            }.singleOrNull() ?: return@onMain admission.refused()
            admission.stage = "focused root has the wrong surface, predecessor identity or unfinished layout"
            val activitySurface = window.decor === host.decor && window.token === host.token && window.focus == host.focus
            if (activitySurface != (scope.surface == Surface.ACTIVITY) ||
                after != null && (window.id == after.id || window.decor === after.decor || window.token === after.token) ||
                root.hasPendingMeasureOrLayout) return@onMain admission.refused()
            if (scope.surface == Surface.DIALOG) {
                val dialog = generateSequence(window.view) { it.parent as? View }
                    .filterIsInstance<DialogWindowProvider>().singleOrNull()
                if (dialog?.window?.decorView !== window.decor) return@onMain admission.refused()
            }
            val sampled = readScopedNodes(root, scope, admission) ?: return@onMain null
            val (roleId, label, action, scroll, reverse, offset, maximum) = sampled
            if (scope.measureCaptionsPopup) {
                val measured = measureCaptionsPopup(root, window, host, sampled, admission) ?: return@onMain null
                checkTime(cutoff, admission.status())
                dispatch?.invoke(measured, action, scroll)
                return@onMain measured
            }
            val scoped = sampled.scoped
            val origin = IntArray(2).also(window.view::getLocationOnScreen)
            fun fromRoot(bounds: androidx.compose.ui.geometry.Rect) = Rect(
                origin[0] + bounds.left.roundToInt(), origin[1] + bounds.top.roundToInt(),
                origin[0] + bounds.right.roundToInt(), origin[1] + bounds.bottom.roundToInt()
            )
            val coordinates = action.layoutInfo.coordinates
            val position = coordinates.localToRoot(Offset.Zero)
            if (!position.x.isFinite() || !position.y.isFinite()) return@onMain admission.refused()
            val left = origin[0] + position.x.roundToInt()
            val top = origin[1] + position.y.roundToInt()
            val rowBounds = Rect(left, top, left + coordinates.size.width, top + coordinates.size.height)
            val windowViewport = Rect().also(window.decor::getWindowVisibleDisplayFrame)
            val viewport = Rect(windowViewport)
            val hasWindowViewport = viewport.intersect(host.frame)
            val scrollClip = if (hasWindowViewport) scroll?.boundsInRoot else null
            val hasViewport = hasWindowViewport && (scrollClip == null || viewport.intersect(fromRoot(scrollClip)))
            val touchInRoot = action.touchBoundsInRoot
            val actionClip = action.boundsInRoot
            val labelClip = label.boundsInRoot
            val hit = fromRoot(touchInRoot)
            val labelBounds = fromRoot(labelClip)
            val slot = ActionSlot(window, roleId, label.id, action.id, scroll?.id)
            val firstFailure = when {
                !hasViewport -> "window, host and scroll viewport do not intersect"
                rowBounds.isEmpty -> "action row is empty"
                !viewport.contains(rowBounds) -> "action row is outside the viewport"
                hit.isEmpty -> "action touch bounds are empty"
                !viewport.contains(hit) -> "action touch bounds are outside the viewport"
                labelBounds.isEmpty -> "clipped label bounds are empty"
                !hit.contains(labelBounds) -> "label bounds are outside the action touch target"
                !(actionClip.width + 1f >= action.size.width) -> "clipped action width is below the uncut width"
                !(actionClip.height + 1f >= action.size.height) -> "clipped action height is below the uncut height"
                !(labelClip.width + 1f >= label.size.width) -> "clipped label width is below the uncut width"
                !(labelClip.height + 1f >= label.size.height) -> "clipped label height is below the uncut height"
                else -> null
            }
            val rootOrigin = Offset(origin[0].toFloat(), origin[1].toFloat())
            val actionUncut = uncutBounds(action)
            val labelUncut = uncutBounds(label)
            val geometry = ScopedGeometry(
                rowBounds, actionUncut?.translate(rootOrigin), actionClip.translate(rootOrigin),
                labelUncut?.translate(rootOrigin), labelClip.translate(rootOrigin), touchInRoot.translate(rootOrigin),
                viewport.takeIf { hasViewport }, reverse, offset, maximum, firstFailure
            )
            if (!hasViewport || rowBounds.isEmpty) return@onMain admission.refused(
                geometry.describe("action or label placement is unavailable")
            )
            val namedSafety = if (scope.namedDelete != null) {
                val rootCoordinates = coordinates.findRootCoordinates()
                if (action.root !== root || root.view !== window.view ||
                    scroll != null && (scroll.root !== root ||
                        scroll.layoutInfo.coordinates.findRootCoordinates() !== rootCoordinates)) {
                    return@onMain admission.refused("named shelf action and viewport do not share the current root")
                }
                val screenOrigin = verifiedShelfScreenOrigin(rootCoordinates, window.view)
                    ?: return@onMain admission.refused("named shelf root-to-screen translation did not verify")
                val windowAndHost = Rect(windowViewport).apply { intersect(host.frame) }
                val safety = namedShelfCheck(
                    scoped, scope.namedDelete, action, actionUncut, actionClip, labelUncut, labelClip,
                    touchInRoot, windowAndHost, scrollClip, rootCoordinates, screenOrigin
                )
                geometry.namedSafety = safety.geometry?.let {
                    "named visibility gate=${safety.visibilityFailure ?: "passed"}, $it"
                }
                if (safety.refusal != null) return@onMain admission.refused(geometry.describe(safety.refusal))
                safety
            } else null
            val visible = if (namedSafety == null) firstFailure == null else namedSafety.visibilityFailure == null
            val captionDialog = if (scope.timedCaption) {
                admission.stage = "the focused dialog lacks a unique Timed caption title and its tagged Caption text editor"
                val title = scoped.singleOrNull { exactText("Timed caption").matches(it) } ?: return@onMain admission.refused()
                val tag = scoped.singleOrNull { hasTestTag("gif-timed-caption-text").matches(it) } ?: return@onMain admission.refused()
                val taggedField = scoped.filter { node -> generateSequence(node) { it.parent }.any { it.id == tag.id } }
                val field = taggedField.singleOrNull { it.config.contains(SemanticsActions.SetText) } ?: return@onMain admission.refused()
                val captionLabel = taggedField.singleOrNull { exactText("Caption text").matches(it) } ?: return@onMain admission.refused()
                if (!isEnabled().matches(field) || listOf(title, tag, field, captionLabel).any { !placed(it) }) {
                    return@onMain admission.refused()
                }
                CaptionDialog(title.id, field.id, captionLabel.id)
            } else null
            val target = if (visible) Target(window, action.id, hit, labelBounds, viewport, captionDialog) else null
            val measured = MeasuredAction(slot, rowBounds, viewport, offset, maximum, target).also {
                it.geometry = geometry
                it.namedShelfReveal = namedSafety?.reveal
            }
            if (visible) {
                admission.stage = "live exact row is fully visible"
                admission.reached(Reached.MEASURED_COMPOSE_TARGET)
            } else {
                admission.refused(geometry.describe("live exact row failed the measured visibility gate"))
            }
            checkTime(cutoff, admission.status())
            dispatch?.invoke(measured, action, scroll)
            measured
        }
    }

    private fun admitScopedAction(
        automation: UiAutomation, host: Host, scope: ActionScope, cutoff: Long, admission: ActionAdmission,
        after: NativeWindow? = null
    ): MeasuredAction? {
        val measured = readScopedAction(automation, host, scope, cutoff, admission, after) ?: return null
        val previous = admission.reveal
        if (previous != null) {
            val before = previous.before
            val direction = previous.direction
            check(measured.sameRevealSlot(before)) {
                val reason = "The focused surface, exact row or viewport changed during reveal"
                if (measured.captions == null) reason else measured.describe(reason)
            }
            val scroll = requireNotNull(measured.scroll)
            val baseline = requireNotNull(before.scroll)
            val axisAdvance = (scroll - baseline) * direction
            val rowAdvance = before.revealAdvanceTo(measured, direction)
            val currentGap = measured.revealGap(direction)
            val priorProgress = previous.progress
            check(axisAdvance >= 0f && rowAdvance >= 0.0 && axisAdvance <= kotlin.math.abs(previous.distance) &&
                measured.revealGap(-direction) == 0.0) { "The exact reveal reversed direction or overshot the viewport" }
            if (priorProgress != null) {
                check((scroll - requireNotNull(priorProgress.scroll)) * direction >= 0f &&
                    priorProgress.revealAdvanceTo(measured, direction) >= 0.0) {
                    "The exact reveal regressed after measured progress"
                }
            }
            if (measured.captions != null && rowAdvance != axisAdvance.toDouble()) {
                return admission.refused(measured.describe(
                    "Captions row movement differs from the measured scroll advance, " +
                        "direction=$direction, axis advance=$axisAdvance, row advance=$rowAdvance"
                ))
            }
            if (axisAdvance == 0f || rowAdvance == 0.0 || currentGap >= before.revealGap(direction)) {
                return admission.refused(measured.describe("reveal has no measured progress toward full visibility"))
            }
            admission.reached(Reached.REVEAL_PROGRESS)
            if (measured.visibleTarget != null) return measured
            val remaining = measured.eligibleRevealDistance()
            check(remaining != null && remaining * direction > 0f) {
                measured.revealRefusal("The exact row remains clipped with no scroll left toward it", direction)
            }
            // A still-moving reveal gets the next existing sample. Only settled partial progress permits another request.
            previous.progress = measured
            if (priorProgress == null || !measured.sameActionSample(priorProgress)) {
                admission.stage = "reveal made partial progress toward the same row"
                return null
            }
        } else if (measured.visibleTarget != null) {
            return measured
        }

        if (measured.eligibleRevealDistance() == null) {
            return admission.refused(measured.revealRefusal("exact row has no eligible scroll in the required direction"))
        }
        readScopedAction(automation, host, scope, cutoff, admission, after) { fresh, _, scroll ->
            check(fresh.sameRevealSlot(measured)) { "The exact row or scroll container changed before reveal" }
            if ((previous != null || fresh.captions != null) && !fresh.sameActionSample(measured)) {
                admission.refused(fresh.describe("latest scroll sample changed before the next reveal"))
                return@readScopedAction
            }
            val amount = fresh.eligibleRevealDistance() ?: run {
                admission.refused(fresh.revealRefusal("the latest sample no longer needs an eligible reveal"))
                return@readScopedAction
            }
            check(previous == null || amount * previous.direction > 0f) { "Another reveal would reverse direction" }
            val perform = requireNotNull(scroll?.config?.getOrNull(SemanticsActions.ScrollBy)?.action)
            admission.reveal = Reveal(fresh, amount)
            admission.insist("exact scroll container accepts row reveal") { perform(0f, amount) }
            checkTime(cutoff, admission.status())
        }
        return null
    }

    private fun setupClick(
        automation: UiAutomation, activity: MainActivity, scope: ActionScope, description: String,
        boundHost: Host? = null, after: NativeWindow? = null, priorMustClose: Boolean = false,
        beforeClick: (Long) -> Unit = {}
    ): Pair<Host, NativeWindow> {
        val admission = ActionAdmission(description)
        return await(20_000, admission) { cutoff ->
            if (priorMustClose && !closed(automation, requireNotNull(after), cutoff, admission)) return@await null
            admission.stage = "current setup Activity and viewport are available"
            val host = boundHost ?: onMain(cutoff) { measureHost(activity) } ?: return@await admission.refused()
            val accepted = admitScopedAction(automation, host, scope, cutoff, admission, after) ?: return@await null
            admission.stage = "existing setup predispatch guard"
            beforeClick(cutoff)
            admission.reached(Reached.PREDISPATCH_GUARD)
            val clicked = readScopedAction(automation, host, scope, cutoff, admission, after) { fresh, action, _ ->
                admission.insist("exact setup row is unchanged and fully visible") {
                    fresh.sameActionSample(accepted) && fresh.visibleTarget != null
                }
                admission.reached(Reached.CURRENT_COMPOSE_TARGET)
                val perform = requireNotNull(admission.sample("exact setup row still supplies its own click") {
                    action.config.getOrNull(SemanticsActions.OnClick)?.action
                }) { admission.status() }
                admission.insist("exact setup row accepts its only activation") { perform() }
                admission.reached(Reached.ACTION_ACCEPTED)
                checkTime(cutoff, admission.status())
            }
            checkNotNull(clicked) { admission.status() }
            host to clicked.slot.window
        }
    }

    private fun attachedEditor(host: Host, editor: GifEditor, cutoff: Long): Boolean = onMain(cutoff) {
        val view = editor.window.view
        measureHost(host.activity) == host && view.isAttachedToWindow && view.rootView === host.decor &&
            view.windowToken === host.token && view.findViewTreeLifecycleOwner() === host.activity &&
            editor.layout.isAttached && editor.layout.isPlaced && editor.layout.coordinates.isAttached
    }

    private fun <T : Any> await(
        milliseconds: Long, admission: ActionAdmission, read: (Long) -> T?
    ): T {
        val cutoff = SystemClock.elapsedRealtime() + milliseconds
        try {
            while (true) {
                checkTime(cutoff, admission.status())
                admission.beginPoll()
                val value = read(cutoff)
                checkTime(cutoff, admission.status())
                if (value != null) return value
                // Direct Main/Android actions do not advance the test clock while a popup is retiring.
                check(Looper.myLooper() !== Looper.getMainLooper())
                onMain(cutoff) { rule.mainClock.advanceTimeByFrame() }
                checkTime(cutoff, admission.status())
                SystemClock.sleep(minOf(40L, cutoff - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            }
        } catch (failure: Throwable) {
            failure.addSuppressed(IllegalStateException(admission.status()))
            throw failure
        }
    }

    private fun checkTime(cutoff: Long, stage: String) {
        check(SystemClock.elapsedRealtime() < cutoff) { "Deadline expired during $stage" }
    }

    private fun <T> onMain(cutoff: Long, read: () -> T): T {
        checkTime(cutoff, "mounted window observation")
        val task = FutureTask {
            checkTime(cutoff, "main-thread window observation")
            read()
        }
        check(Handler(Looper.getMainLooper()).post(task))
        try {
            val value = task.get((cutoff - SystemClock.elapsedRealtime()).coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            checkTime(cutoff, "completed window observation")
            return value
        } catch (failure: ExecutionException) {
            throw (failure.cause ?: failure)
        } finally {
            if (!task.isDone) task.cancel(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun measureHost(activity: MainActivity): Host? {
        if (activity.isDestroyed || activity.isFinishing || activity.lifecycle.currentState != Lifecycle.State.RESUMED) return null
        val window = activity.window
        val decor = window.decorView
        val token = decor.windowToken ?: return null
        val focus = decor.windowId ?: return null
        if (!decor.isAttachedToWindow || !decor.isShown || decor.width <= 0 || decor.height <= 0) return null
        check(decor.display?.displayId == Display.DEFAULT_DISPLAY) { "MainActivity moved from the default display" }
        val size = Point()
        activity.windowManager.defaultDisplay.getRealSize(size)
        val origin = IntArray(2).also(decor::getLocationOnScreen)
        val frame = Rect(origin[0], origin[1], origin[0] + decor.width, origin[1] + decor.height)
        val configuration = activity.resources.configuration
        val densityDpi = configuration.densityDpi
        check(densityDpi == 320 && configuration.fontScale == 2f && configuration.screenWidthDp == 320 &&
            configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
            size.x == 640 && size.y == 720 && frame == Rect(0, 0, size.x, size.y)) {
            "Expected actual full native 320x360dp / 200% frame; decor=$frame display=$size " +
                "widthDp=${configuration.screenWidthDp} densityDpi=$densityDpi fontScale=${configuration.fontScale}"
        }
        return Host(activity, window, decor, token, focus, frame, densityDpi)
    }

    private fun configMatches(view: View, host: Host): Boolean {
        val config = view.resources.configuration
        return config.screenWidthDp == 320 && config.densityDpi == host.densityDpi && config.fontScale == 2f &&
            config.orientation == Configuration.ORIENTATION_PORTRAIT
    }

    private fun focusedWindow(view: View): NativeWindow? {
        val decor = view.rootView
        val token = view.windowToken ?: return null
        val focus = decor.windowId ?: return null
        if (!view.isAttachedToWindow || !view.isShown || !view.hasWindowFocus() || !view.matrix.isIdentity ||
            !decor.isAttachedToWindow || !decor.isShown || !decor.hasWindowFocus() || !focus.isFocused ||
            decor.windowToken !== token || view.windowId != focus || decor.display?.displayId != Display.DEFAULT_DISPLAY) return null
        val info = decor.createAccessibilityNodeInfo() ?: return null
        val id = try { info.windowId } finally { info.recycle() }
        return if (id >= 0) NativeWindow(view, decor, token, focus, id) else null
    }

    private fun <T> withWindows(
        automation: UiAutomation, read: (List<AccessibilityWindowInfo>) -> T
    ): T {
        val windows = if (Build.VERSION.SDK_INT >= 30) {
            automation.windowsOnAllDisplays[Display.DEFAULT_DISPLAY].orEmpty()
        } else {
            // API 29's public list describes the default display.
            automation.windows.orEmpty()
        }
        return try { read(windows) } finally { windows.forEach(AccessibilityWindowInfo::recycle) }
    }

    private fun systemFocus(automation: UiAutomation, expected: NativeWindow): Rect? = withWindows(automation) { windows ->
        val active = windows.singleOrNull { it.isFocused } ?: return@withWindows null
        if (!active.isActive || active.type != AccessibilityWindowInfo.TYPE_APPLICATION || active.id != expected.id) {
            return@withWindows null
        }
        Rect().also(active::getBoundsInScreen).takeUnless { it.isEmpty }
    }

    private fun hostReady(automation: UiAutomation, host: Host, cutoff: Long): Boolean {
        val native = onMain(cutoff) {
            if (measureHost(host.activity) != host) null else focusedWindow(host.decor)
        } ?: return false
        return systemFocus(automation, native) != null
    }

    private fun measureGifEditor(
        automation: UiAutomation, host: Host, entry: GifEntry, cutoff: Long
    ): GifEditor? {
        val optionsMatcher = hasTestTag("workspace-options")
        val bodyMatcher = when (entry) {
            GifEntry.EMPTY_VIDEO -> hasText("Select one video to turn into a GIF", substring = false)
            GifEntry.NAMED_PHOTO -> hasContentDescription("Animated GIF frame preview", substring = false)
        }
        val roots = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes(false)
            .mapNotNull { it.root as? ViewRootForTest }.distinct()
        val sampled = onMain(cutoff) {
            if (measureHost(host.activity) != host) return@onMain null
            val (root, native) = roots.mapNotNull { candidate ->
                val window = focusedWindow(candidate.view) ?: return@mapNotNull null
                if (window.decor === host.decor && window.token === host.token && window.focus == host.focus &&
                    window.view.findViewTreeLifecycleOwner() === host.activity && configMatches(window.view, host)) {
                    candidate to window
                } else null
            }.singleOrNull() ?: return@onMain null
            if (root.hasPendingMeasureOrLayout) return@onMain null

            val inModal = hasAnyAncestor(isPopup()) or hasAnyAncestor(isDialog())
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
                .filterNot(inModal::matches)
            val anchor = nodes.singleOrNull { optionsMatcher.matches(it) } ?: return@onMain null
            if (!isEnabled().matches(anchor)) return@onMain null
            val content = nodes.singleOrNull { bodyMatcher.matches(it) } ?: return@onMain null
            val screenOrigin = IntArray(2).also(native.view::getLocationOnScreen)
            val visible = Rect().also(native.decor::getWindowVisibleDisplayFrame)
            if (!visible.intersect(host.frame)) return@onMain null
            fun shown(node: SemanticsNode): Boolean {
                val bounds = node.boundsInRoot
                if (bounds.isEmpty || listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).any { !it.isFinite() }) {
                    return false
                }
                val screen = Rect(
                    screenOrigin[0] + bounds.left.roundToInt(), screenOrigin[1] + bounds.top.roundToInt(),
                    screenOrigin[0] + bounds.right.roundToInt(), screenOrigin[1] + bounds.bottom.roundToInt()
                )
                return !screen.isEmpty && Rect.intersects(visible, screen)
            }
            if (!shown(anchor) || !shown(content)) return@onMain null
            val contentChain = generateSequence(content.layoutInfo) { it.parentInfo }.toList()
            val common = generateSequence(anchor.layoutInfo) { it.parentInfo }
                .firstOrNull { candidate -> contentChain.any { it === candidate } } ?: return@onMain null

            // In VIDEO the workspace Column wraps the shared header/body Column and its footer.
            // Its parent is the editor BoxWithConstraints, whose content applies safe drawing insets.
            // In PHOTO the header and the full preview share the editor BoxWithConstraints directly.
            val workspace = if (entry == GifEntry.EMPTY_VIDEO) common.parentInfo ?: return@onMain null else common
            val editor = if (entry == GifEntry.EMPTY_VIDEO) workspace.parentInfo ?: return@onMain null else workspace
            if (listOf(anchor.layoutInfo, content.layoutInfo, common, workspace, editor).any {
                    !it.isAttached || !it.isPlaced || it.isDeactivated
                }) return@onMain null
            val outline = editor.getModifierInfo().firstOrNull()?.coordinates ?: return@onMain null
            if (!outline.isAttached || !editor.coordinates.isAttached || !workspace.coordinates.isAttached) return@onMain null
            val frame = inWindow(outline)
            val inner = inWindow(editor.coordinates)
            val laidOutWorkspace = inWindow(workspace.coordinates)
            val expected = Rect(0, 0, 640, 720)
            val expectedInner = if (entry == GifEntry.EMPTY_VIDEO) {
                safeDrawingInWindow(native.decor) ?: return@onMain null
            } else expected
            check(editor.width == 640 && editor.height == 720 && outline.size.width == 640 && outline.size.height == 720 &&
                frame == expected && frame.contains(inner) && !inner.isEmpty &&
                laidOutWorkspace == inner && inner == expectedInner &&
                editor.density.density == 2f && editor.density.fontScale == 2f) {
                "Wrong placed GIF editor for $entry: editor=${editor.width}x${editor.height} frame=$frame " +
                    "content=$inner workspace=$laidOutWorkspace expectedContent=$expectedInner density=${editor.density.density} fontScale=${editor.density.fontScale}"
            }
            GifEditor(native, editor, anchor.id, content.id, frame, inner)
        } ?: return null
        return sampled.takeIf { systemFocus(automation, it.window) != null }
    }

    private fun safeDrawingInWindow(decor: View): Rect? {
        val rootInsets = ViewCompat.getRootWindowInsets(decor) ?: return null
        val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or
            WindowInsetsCompat.Type.displayCutout()
        val insets = rootInsets.getInsets(types)
        val origin = IntArray(2).also(decor::getLocationInWindow)
        return Rect(
            origin[0] + insets.left, origin[1] + insets.top,
            origin[0] + decor.width - insets.right, origin[1] + decor.height - insets.bottom
        ).takeUnless { it.isEmpty }
    }

    private fun inWindow(coordinates: LayoutCoordinates): Rect = coordinates.boundsInWindow().let { bounds ->
        Rect(bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt())
    }

    private fun closed(
        automation: UiAutomation, window: NativeWindow, cutoff: Long, admission: ActionAdmission
    ): Boolean {
        val (decorAttached, composeAttached) = onMain(cutoff) {
            window.decor.isAttachedToWindow to window.view.isAttachedToWindow
        }
        val (serviceListed, serviceFocused) = withWindows(automation) { windows ->
            val old = windows.filter { it.id == window.id }
            old.isNotEmpty() to old.any { it.isFocused }
        }
        admission.stage = "old decor attached=$decorAttached, old Compose attached=$composeAttached, " +
            "old service ID listed=$serviceListed, old service ID focused=$serviceFocused"
        val retired = !decorAttached && !composeAttached && !serviceListed
        if (retired) admission.reached(Reached.PREDECESSOR_RETIRED) else admission.refused()
        return retired
    }

    private fun labelMatcher(label: String, surface: Surface): SemanticsMatcher {
        val labelNode = hasText(label, substring = false) or hasContentDescription(label, substring = false)
        return when (surface) {
            Surface.ACTIVITY -> labelNode and !(hasAnyAncestor(isPopup()) or hasAnyAncestor(isDialog()))
            Surface.POPUP -> labelNode and hasAnyAncestor(isPopup())
            Surface.DIALOG -> labelNode and hasAnyAncestor(isDialog())
        }
    }

    private fun localTarget(
        host: Host, surface: Surface, label: String, cutoff: Long, admission: ActionAdmission
    ): Target? {
        val matcher = labelMatcher(label, surface)
        admission.stage = "searching the exact Compose label"
        val candidates = rule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes(false)
        val initial = candidates.singleOrNull() ?: return admission.refused(
            if (candidates.isEmpty()) "exact Compose label missing" else "exact Compose label is ambiguous"
        )
        return onMain(cutoff) {
            if (!admission.passes("original Activity and viewport") { measureHost(host.activity) == host }) return@onMain null
            val root = admission.sample("exact label has its mounted Compose root") { initial.root as? ViewRootForTest }
                ?: return@onMain null
            val view = root.view
            val native = admission.sample("mounted Compose window is focused and current") { focusedWindow(view) }
                ?: return@onMain null
            if (!admission.passes("Compose window belongs to the original lifecycle owner") {
                    view.findViewTreeLifecycleOwner() === host.activity
                }) return@onMain null
            if (!admission.passes("Compose window has the original viewport configuration") { configMatches(view, host) }) {
                return@onMain null
            }
            if (surface == Surface.ACTIVITY) {
                if (!admission.passes("Compose row is in the original Activity window") {
                        native.decor === host.decor && native.token === host.token && native.focus == host.focus
                    }) return@onMain null
            } else {
                if (!admission.passes("Compose row is in its separate surface window") {
                        native.decor !== host.decor && native.token !== host.token
                    }) return@onMain null
            }
            if (surface == Surface.DIALOG) {
                admission.stage = "looking up the current Compose dialog window"
                val provider = generateSequence(view) { it.parent as? View }.filterIsInstance<DialogWindowProvider>().singleOrNull()
                if (!admission.passes("Compose dialog decor matches the focused native decor") {
                        provider?.window?.decorView === native.decor
                    }) return@onMain null
            }
            admission.reached(Reached.OWNED_COMPOSE_SURFACE)
            admission.stage = "reading live Compose semantics in the joined window"
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false, skipDeactivatedNodes = true)
            val text = admission.sample("exact Compose label is still mounted on the same node") {
                nodes.singleOrNull { it.id == initial.id && matcher.matches(it) }
            } ?: return@onMain null
            admission.reached(Reached.EXACT_COMPOSE_LABEL)
            val action = admission.sample("exact Compose label has its current click action") {
                generateSequence(text) { it.parent }.firstOrNull { it.config.contains(SemanticsActions.OnClick) }
            } ?: return@onMain null
            if (!admission.passes("current Compose click action is enabled") { isEnabled().matches(action) }) return@onMain null
            admission.reached(Reached.COMPOSE_ACTION)
            admission.stage = "measuring current Compose action and label"
            val point = IntArray(2).also(view::getLocationOnScreen)
            val actionLayout = action.boundsInRoot
            val textLayout = text.boundsInRoot
            if (!admission.passes("current Compose action layout is not clipped") {
                    !(actionLayout.width + 1f < action.size.width || actionLayout.height + 1f < action.size.height)
                }) return@onMain null
            if (!admission.passes("current Compose label layout is not clipped") {
                    !(textLayout.width + 1f < text.size.width || textLayout.height + 1f < text.size.height)
                }) return@onMain null
            val touch = action.touchBoundsInRoot
            val bounds = Rect(point[0] + touch.left.roundToInt(), point[1] + touch.top.roundToInt(),
                point[0] + touch.right.roundToInt(), point[1] + touch.bottom.roundToInt())
            val textBounds = Rect(point[0] + textLayout.left.roundToInt(), point[1] + textLayout.top.roundToInt(),
                point[0] + textLayout.right.roundToInt(), point[1] + textLayout.bottom.roundToInt())
            val visible = Rect().also(native.decor::getWindowVisibleDisplayFrame)
            if (!admission.passes("visible window intersects the host viewport") { visible.intersect(host.frame) }) return@onMain null
            if (!admission.passes("measured Compose action has nonempty bounds") { !bounds.isEmpty }) return@onMain null
            if (!admission.passes("measured Compose label has nonempty bounds") { !textBounds.isEmpty }) return@onMain null
            if (!admission.passes("measured Compose action fits the current window") { visible.contains(bounds) }) return@onMain null
            if (!admission.passes("measured Compose label fits its action") { bounds.contains(textBounds) }) return@onMain null
            admission.reached(Reached.MEASURED_COMPOSE_TARGET)
            Target(native, action.id, bounds, textBounds, visible)
        }
    }

    private fun AccessibilityNodeInfo.inWindow(host: Host, window: NativeWindow): Boolean =
        windowId == window.id && packageName?.toString() == host.activity.packageName

    private fun AccessibilityNodeInfo.hasExactLabel(label: String): Boolean =
        text?.toString() == label || contentDescription?.toString() == label

    private fun AccessibilityNodeInfo.canClick(): Boolean =
        isVisibleToUser && isEnabled && isClickable && actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    private data class ProviderMatch(val captions: CaptionsPopupGeometry? = null)

    private fun rejoinCaptionsAtProvider(
        host: Host, scope: ActionScope, target: Target, admission: ActionAdmission
    ): MeasuredAction? {
        val window = target.window
        val root = requireNotNull(target.captionsGeometry).root
        admission.stage = "final Captions sample still belongs to the measured Activity and popup root"
        if (host.activity.lifecycle.currentState != Lifecycle.State.RESUMED || host.activity.isFinishing ||
            host.activity.isDestroyed || host.activity.window !== host.window || !host.decor.isAttachedToWindow ||
            host.decor.windowToken !== host.token || root.view !== window.view || root.hasPendingMeasureOrLayout ||
            root.view.findViewTreeLifecycleOwner() !== host.activity || !configMatches(root.view, host)) {
            return admission.refused()
        }
        val hostOrigin = IntArray(2).also(host.decor::getLocationOnScreen)
        val hostFrame = Rect(hostOrigin[0], hostOrigin[1], hostOrigin[0] + host.decor.width, hostOrigin[1] + host.decor.height)
        if (hostFrame != host.frame) return admission.refused("final Captions host frame=$hostFrame, initial host frame=${host.frame}")
        val sampled = readScopedNodes(root, scope, admission) ?: return null
        return measureCaptionsPopup(root, window, host, sampled, admission)
    }

    private fun providerMatches(
        target: Target, androidNode: AccessibilityNodeInfo, cutoff: Long, admission: ActionAdmission,
        rejoinCaptions: (() -> MeasuredAction?)? = null
    ): ProviderMatch? = onMain(cutoff) {
        if (!admission.passes("provider's Compose window is still current") {
                focusedWindow(target.window.view) == target.window
            }) return@onMain null
        val node = admission.sample("provider exposes the exact Compose action node") {
            target.window.view.accessibilityNodeProvider?.createAccessibilityNodeInfo(target.actionId)
        } ?: return@onMain null
        try {
            if (!admission.passes("native action is the provider's exact node") { androidNode == node } ||
                !admission.passes("provider node is visible, enabled and advertises click") { node.canClick() }) {
                return@onMain null
            }
            val providerBounds = Rect().also(node::getBoundsInScreen)
            val initial = target.captionsGeometry
            val boundsGate = "provider node bounds equal measured Compose bounds"
            if (!admission.passes(initial?.describe(boundsGate, nativeBounds = providerBounds) ?: boundsGate) {
                    providerBounds == target.bounds
                }) return@onMain null
            if (rejoinCaptions == null) return@onMain ProviderMatch()
            val current = rejoinCaptions() ?: return@onMain null
            val proof = current.visibleTarget?.captionsGeometry
            val gate = current.describe("final Captions full geometry and identities equal the initial provider target") +
                ", " + requireNotNull(initial).describe("initial measured geometry", nativeBounds = providerBounds)
            if (!admission.passes(gate) { proof != null && current.visibleTarget == target && proof.providerAction == providerBounds }) {
                return@onMain null
            }
            ProviderMatch(proof)
        } finally {
            node.recycle()
        }
    }

    private fun captionDialogMatches(
        host: Host, target: Target, nodes: List<AccessibilityNodeInfo>, cutoff: Long
    ): Boolean {
        val caption = target.captionDialog ?: return false
        val title = nodes.singleOrNull { it.inWindow(host, target.window) && it.hasExactLabel("Timed caption") }
            ?: return false
        if (!title.refresh() || !title.inWindow(host, target.window) ||
            !title.hasExactLabel("Timed caption") || !title.isVisibleToUser) return false
        val field = onMain(cutoff) {
            if (focusedWindow(target.window.view) != target.window) return@onMain null
            val provider = target.window.view.accessibilityNodeProvider ?: return@onMain null
            val expectedTitle = provider.createAccessibilityNodeInfo(caption.titleId) ?: return@onMain null
            try {
                if (expectedTitle != title || !expectedTitle.inWindow(host, target.window)) return@onMain null
            } finally {
                expectedTitle.recycle()
            }
            val expectedField = provider.createAccessibilityNodeInfo(caption.fieldId) ?: return@onMain null
            try {
                nodes.singleOrNull { it == expectedField && it.inWindow(host, target.window) }
            } finally {
                expectedField.recycle()
            }
        } ?: return false
        if (!field.refresh() || !field.inWindow(host, target.window) || !field.isVisibleToUser ||
            !field.isEnabled || !field.isEditable ||
            field.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return false
        val fieldBounds = Rect().also(field::getBoundsInScreen)
        return !fieldBounds.isEmpty && Rect.intersects(target.visibleFrame, fieldBounds)
    }

    private fun clickNative(
        automation: UiAutomation, host: Host, surface: Surface, label: String,
        after: NativeWindow? = null, expectedEditor: GifEditor? = null, revealScope: ActionScope? = null,
        captionScope: ActionScope? = null, underlyingEditor: GifEditor? = null,
        admission: ActionAdmission = ActionAdmission("one native $surface ACTION_CLICK on $label"),
        atAction: () -> Unit = {}
    ): NativeWindow = await(20_000, admission) { cutoff ->
        if (underlyingEditor != null) {
            admission.insist("mounted PHOTO editor remains attached behind the active surface") {
                attachedEditor(host, underlyingEditor, cutoff)
            }
        }
        val scope = revealScope ?: captionScope
        val scoped = when {
            revealScope != null -> admitScopedAction(automation, host, revealScope, cutoff, admission, after)
            captionScope != null -> readScopedAction(automation, host, captionScope, cutoff, admission, after)
            else -> null
        }
        val target = (if (scope == null) localTarget(host, surface, label, cutoff, admission) else scoped?.visibleTarget)
            ?: return@await null
        if (after != null && !admission.passes("current native target differs from the predecessor window") {
                !(target.window.id == after.id || target.window.decor === after.decor)
            }) return@await null
        val focus = admission.sample("service input focus belongs to the current target window") {
            systemFocus(automation, target.window)
        } ?: return@await null
        val popup = target.captionsGeometry
        val focusedContainment = "focused service window contains the measured target"
        if (!admission.passes(popup?.describe(focusedContainment, service = focus) ?: focusedContainment) {
                popup?.fitsService(focus) ?: focus.contains(target.bounds)
            }) return@await null
        admission.reached(Reached.SERVICE_FOCUS)
        val root = admission.sample("Android active root is available") { automation.rootInActiveWindow } ?: return@await null
        val nodes = mutableListOf(root)
        val parents = mutableListOf(-1)
        try {
            if (!admission.passes("Android active root refreshes") { root.refresh() }) return@await null
            if (!admission.passes("refreshed Android root belongs to the target window") { root.inWindow(host, target.window) }) {
                return@await null
            }
            admission.reached(Reached.NATIVE_ROOT)
            var index = 0
            while (index < nodes.size) {
                val parent = nodes[index]
                admission.stage = "reading native children of the joined Android root"
                repeat(parent.childCount) { childIndex ->
                    val child = admission.sample("native child is available") { parent.getChild(childIndex) } ?: return@await null
                    if (!admission.passes("native traversal remains within the node cap") { nodes.size < 512 } ||
                        !admission.passes("native traversal has no repeated child") { child !in nodes } ||
                        !admission.passes("native child belongs to the target window") { child.inWindow(host, target.window) }) {
                        child.recycle()
                        return@await null
                    }
                    nodes.add(child)
                    parents.add(index)
                }
                index++
            }
            admission.reached(Reached.NATIVE_TREE)
            admission.stage = "finding the exact visible native label in the joined window"
            var sawExactLabel = false
            var visibleLabels = 0
            val labelIndex = nodes.indices.singleOrNull { i ->
                val node = nodes[i]
                if (!node.hasExactLabel(label)) false else {
                    sawExactLabel = true
                    node.isVisibleToUser.also { if (it) visibleLabels++ }
                }
            } ?: return@await admission.refused(when {
                visibleLabels > 1 -> "visible native label is ambiguous"
                sawExactLabel -> "exact native label is not visible"
                else -> "exact native label is missing"
            })
            val nativeLabelBounds = Rect().also(nodes[labelIndex]::getBoundsInScreen)
            val nativeLabelArea = "exact native label has nonempty bounds"
            if (!admission.passes(popup?.describe(nativeLabelArea, focus, nativeLabelBounds) ?: nativeLabelArea) {
                    !nativeLabelBounds.isEmpty
                }) return@await null
            val nativeLabelContainment = "exact native label fits the measured target"
            if (!admission.passes(popup?.describe(nativeLabelContainment, focus, nativeLabelBounds) ?: nativeLabelContainment) {
                    target.bounds.contains(nativeLabelBounds)
                }) return@await null
            admission.reached(Reached.VISIBLE_NATIVE_LABEL)
            val ancestry = generateSequence(labelIndex) { parents[it].takeIf { parent -> parent >= 0 } }
            val clickIndex = admission.sample("visible label has an enabled native ACTION_CLICK ancestor") {
                ancestry.firstOrNull { nodes[it].canClick() }
            } ?: return@await null
            val click = nodes[clickIndex]
            if (!admission.passes("native click bounds equal the measured target") {
                    val observed = Rect().also(click::getBoundsInScreen)
                    if (popup != null) admission.stage = popup.describe(admission.stage, focus, observed)
                    observed == target.bounds
                }) return@await null
            admission.reached(Reached.NATIVE_ACTION)
            if (providerMatches(target, click, cutoff, admission) == null) return@await null
            admission.reached(Reached.NATIVE_PROVIDER)
            if (captionScope != null && !admission.passes("exact native Timed caption title and tagged field provider") {
                    captionDialogMatches(host, target, nodes, cutoff)
                }) return@await null

            if (expectedEditor != null) {
                admission.stage = "measuring the named PHOTO editor before activation"
                val currentEditor = measureGifEditor(automation, host, GifEntry.NAMED_PHOTO, cutoff)
                admission.insist("named PHOTO editor and target are unchanged") {
                    currentEditor == expectedEditor && target.window == expectedEditor.window
                }
            }
            admission.stage = "original PHOTO owner and raw custody before native activation"
            atAction()
            admission.reached(Reached.PREDISPATCH_GUARD)
            val currentTarget = if (scope == null) {
                localTarget(host, surface, label, cutoff, admission)
            } else {
                val fresh = readScopedAction(automation, host, scope, cutoff, admission, after)
                if (fresh != scoped) {
                    if (fresh != null) {
                        val gate = "measured action surface changed before activation"
                        admission.refused(if (popup == null) gate else fresh.describe(gate) +
                            ", " + popup.describe("initial measured geometry"))
                    }
                    error(admission.status())
                }
                admission.insist("mounted PHOTO editor still owns the action surface") {
                    underlyingEditor != null && attachedEditor(host, underlyingEditor, cutoff)
                }
                fresh?.visibleTarget
            }
            if (currentTarget != target) {
                if (currentTarget != null) admission.refused("current Compose action differs from the original measured target")
                error(admission.status())
            }
            admission.reached(Reached.CURRENT_COMPOSE_TARGET)
            val currentLabel = nodes[labelIndex]
            admission.insist("final native label refresh") { currentLabel.refresh() }
            admission.insist("refreshed native label belongs to the target window") { currentLabel.inWindow(host, target.window) }
            admission.insist("refreshed native label is exact") { currentLabel.hasExactLabel(label) }
            admission.insist("refreshed native label is visible") { currentLabel.isVisibleToUser }
            admission.insist("refreshed native label bounds remain inside its action") {
                val observed = Rect().also(currentLabel::getBoundsInScreen)
                if (popup != null) admission.stage = popup.describe(admission.stage, focus, observed)
                !observed.isEmpty && target.bounds.contains(observed)
            }
            admission.reached(Reached.CURRENT_NATIVE_LABEL)
            var descendant = labelIndex
            while (descendant != clickIndex) {
                val expectedParent = parents[descendant]
                admission.insist("exact native label still has recorded action ancestry") { expectedParent >= 0 }
                val actualParent = requireNotNull(admission.sample("refreshed native ancestor exists") { nodes[descendant].parent }) {
                    admission.status()
                }
                try {
                    admission.insist("refreshed native ancestor is the recorded node") { actualParent == nodes[expectedParent] }
                    admission.insist("refreshed native ancestor belongs to the target window") {
                        actualParent.inWindow(host, target.window)
                    }
                } finally {
                    actualParent.recycle()
                }
                descendant = expectedParent
            }
            admission.reached(Reached.CURRENT_NATIVE_ANCESTRY)
            if (captionScope != null) {
                admission.insist("final exact Timed caption title and tagged field provider") {
                    captionDialogMatches(host, target, nodes, cutoff)
                }
            }
            admission.insist("final native action refresh") { click.refresh() }
            admission.insist("refreshed native action belongs to the target window") { click.inWindow(host, target.window) }
            admission.insist("refreshed native action is visible") { click.isVisibleToUser }
            admission.insist("refreshed native action is enabled") { click.isEnabled }
            admission.insist("refreshed native node is clickable") { click.isClickable }
            admission.insist("refreshed native node advertises ACTION_CLICK") {
                click.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            }
            admission.insist("refreshed native action bounds match the measured target") {
                val observed = Rect().also(click::getBoundsInScreen)
                if (popup != null) admission.stage = popup.describe(admission.stage, focus, observed)
                observed == target.bounds
            }
            val rejoin: (() -> MeasuredAction?)? = if (popup == null) null else {
                { rejoinCaptionsAtProvider(host, requireNotNull(scope), target, admission) }
            }
            val finalProvider = requireNotNull(providerMatches(target, click, cutoff, admission, rejoin)) { admission.status() }
            admission.insist("final service focus is the original target window and bounds") {
                val currentFocus = systemFocus(automation, target.window)
                val fresh = finalProvider.captions
                if (fresh != null) admission.stage = fresh.describe(admission.stage, service = currentFocus)
                currentFocus == focus && (popup == null || currentFocus?.let { fresh?.fitsService(it) } == true)
            }
            admission.reached(Reached.CURRENT_NATIVE_ACTION)
            val active = requireNotNull(admission.sample("final Android active root is available") { automation.rootInActiveWindow }) {
                admission.status()
            }
            try {
                admission.insist("final Android active root refresh") { active.refresh() }
                admission.insist("final Android root belongs to the target window") { active.inWindow(host, target.window) }
                admission.insist("final Android root is the earlier joined root") { active == root }
            } finally {
                active.recycle()
            }
            admission.reached(Reached.CURRENT_NATIVE_ROOT)
            admission.stage = "dispatching the single native ACTION_CLICK"
            checkTime(cutoff, admission.status())
            admission.insist("Android accepts the single native ACTION_CLICK") {
                click.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            admission.reached(Reached.ACTION_ACCEPTED)
            checkTime(cutoff, admission.status())
            target.window
        } finally {
            nodes.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    /** Only the exact bytes already committed to the base are parsed. No recovering reader is used. */
    private fun readRoot(): Root? = synchronized(GifRootRecoveryStore) {
        if (Files.notExists(rootFile.toPath(), NOFOLLOW_LINKS)) return@synchronized null
        val bytes = settledBytes(rootFile, 12_000_000L)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        val identities = json.getJSONArray("identity")
        val recipes = json.getJSONArray("recipes")
        val owner = identities.getJSONObject(json.getInt("owner"))
        val ownerId = owner.getString("id")
        val active = recipes.getString(json.getInt("active"))
        val activeFrames = JSONObject(active).getJSONObject("photoTrack").getJSONArray("frames")
        val current = History(ownerId, owner.getString("name"), json.getString("route"),
            activeFrames.getJSONObject(json.getInt("photo")).getString("id"), active)
        fun history(rows: JSONArray): List<History> = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            History(identities.getJSONObject(row.getInt("owner")).getString("id"),
                row.getString("name"), row.getString("route"), row.getString("selected"), recipes.getString(row.getInt("doc")))
        }
        val sourceRows = json.getJSONArray("sources")
        val sources = buildMap {
            repeat(sourceRows.length()) { index ->
                val row = sourceRows.getJSONObject(index)
                if (row.getString("owner") == ownerId) {
                    val previous = put(row.getString("uri"), Original(row.getLong("bytes"), row.getString("sha256")))
                    assertNull("Duplicate current-owner source in raw recovery", previous)
                }
            }
        }
        Root(bytes, json.getLong("revision"), json.getString("tool"), current,
            NamedProjectRef(ProjectKind.GIF, owner.getString("project"), owner.getString("name"), owner.getString("version")),
            sources, recipes.getString(owner.getInt("saved")), history(json.getJSONArray("undo")), history(json.getJSONArray("redo")))
    }

    private fun namedPaths(name: String): Pair<File, File> {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
        return File(context.filesDir, "gz_gif_projects/" + key + ".gzgif") to
            File(context.filesDir, "named-project-identities/gif/" + key + ".id")
    }

    private fun namedBytes(saved: NamedProjectRef): NamedBytes = synchronized(GifStore) {
        val (payloadPath, identityPath) = namedPaths(saved.name)
        val payload = settledBytes(payloadPath, 12_000_000L)
        val identity = settledBytes(identityPath, 64L)
        assertEquals(saved.id, identity.toString(Charsets.UTF_8))
        assertEquals(saved.version, sha(payload))
        NamedBytes(payload, identity)
    }

    private fun assertCustody(saved: NamedProjectRef, before: NamedBytes, originals: Map<Uri, ByteArray>) {
        val named = namedBytes(saved)
        assertArrayEquals("Named GIF payload", before.payload, named.payload)
        assertArrayEquals("Named GIF identity", before.identity, named.identity)
        for ((uri, bytes) in originals) assertArrayEquals("GIF original bytes", bytes, readOriginal(uri))
    }

    private fun settledBytes(file: File, limit: Long): ByteArray {
        assertClean(file)
        assertTrue("Unexpected raw file " + file.name,
            Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 1L..limit)
        return file.readBytes().also { assertClean(file) }
    }

    private fun assertAbsentFamily(file: File) {
        assertTrue("Fresh guest already has " + file.name, Files.notExists(file.toPath(), NOFOLLOW_LINKS))
        assertClean(file)
    }

    private fun assertClean(file: File) {
        val families = listOf("", ".save-pending", ".save-previous")
        for (family in families) {
            for (suffix in listOf("", ".new", ".bak")) {
                if (family.isEmpty() && suffix.isEmpty()) continue
                val path = File(file.path + family + suffix).toPath()
                assertTrue("Unsettled raw authority " + path.fileName, Files.notExists(path, NOFOLLOW_LINKS))
            }
        }
    }

    private fun publishPhoto(name: String, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            requireNotNull(resolver.openOutputStream(uri)).use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally {
            bitmap.recycle()
        }
        assertEquals(1, resolver.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null))
        return uri
    }

    private fun assertDecodedPhoto(raw: ByteArray, color: Int) {
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(raw, 0, raw.size))
        try {
            assertEquals(32, bitmap.width)
            assertEquals(32, bitmap.height)
            val pixels = IntArray(32 * 32)
            bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32)
            val actual = ByteBuffer.allocate(pixels.size * Int.SIZE_BYTES)
            actual.asIntBuffer().put(pixels)
            val expected = ByteBuffer.allocate(actual.capacity())
            repeat(pixels.size) { expected.putInt(color) }
            assertEquals("Independent decoded original ARGB SHA-256", sha(expected.array()), sha(actual.array()))
        } finally {
            bitmap.recycle()
        }
    }

    private fun readOriginal(uri: Uri): ByteArray =
        requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
