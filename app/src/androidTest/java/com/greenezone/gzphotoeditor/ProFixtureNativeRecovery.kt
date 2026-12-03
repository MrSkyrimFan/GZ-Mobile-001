package com.greenezone.gzphotoeditor

import android.content.Context
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import com.greenezone.gzphotoeditor.editor.NamedProjectRef
import com.greenezone.gzphotoeditor.editor.NativeWorkCatalog
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkLoaded
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.ProDocument
import com.greenezone.gzphotoeditor.editor.ProSaveTarget
import kotlinx.coroutines.runBlocking

/** A fixture may release only a standalone root it observed owning one of its named projects. */
internal class ProFixtureNativeRecovery(context: Context) {
    private data class ObservedTarget(val ownerId: String, val target: ProSaveTarget)

    private val store = NativeWorkStore(context)
    private val owners = mutableMapOf<String, ObservedTarget>()

    fun observe(project: NamedProjectRef): NativeWorkLoaded? = runBlocking {
        val loaded = load(readCatalog()) ?: return@runBlocking null
        val pro = loaded.state.pro ?: return@runBlocking null
        if (loaded.state.mode != NativeWorkMode.PRO || loaded.state.regular != null || loaded.state.link != null ||
            pro.saveTarget.savedRef != project) return@runBlocking null
        owners[loaded.ref.id] = ObservedTarget(pro.ownerId, pro.saveTarget)
        loaded
    }

    fun observeUnboundAfterDelete(deleted: NamedProjectRef, document: ProDocument): NativeWorkLoaded? = runBlocking {
        val loaded = load(readCatalog()) ?: return@runBlocking null
        val prior = owners[loaded.ref.id] ?: return@runBlocking null
        val state = loaded.state
        val pro = state.pro ?: return@runBlocking null
        if (state.mode != NativeWorkMode.PRO || state.regular != null || state.link != null ||
            pro.ownerId != prior.ownerId || prior.target.savedRef != deleted || pro.document != document ||
            pro.saveTarget != prior.target.copy(name = null, savedRef = null)) return@runBlocking null
        owners[loaded.ref.id] = ObservedTarget(pro.ownerId, pro.saveTarget)
        loaded
    }

    fun describeActive(): String = runBlocking {
        val catalog = readCatalog()
        val active = load(catalog)
        val pro = active?.state?.pro
        "route=${catalog.route}, active=${catalog.active?.ref}, activePro=${pro?.ownerId}, " +
            "saved=${pro?.saveTarget?.savedRef}, clean=${pro?.let { it.baselines[it.saveTarget.workId]?.savedDocument == it.document }}"
    }

    fun retireActive() {
        if (owners.isEmpty()) return
        runBlocking {
            repeat(3) {
                val catalog = readCatalog()
                val ref = catalog.active?.ref ?: return@runBlocking
                val observed = owners[ref.id] ?: return@runBlocking
                val loaded = load(catalog) ?: return@repeat
                val state = loaded.state
                val pro = state.pro ?: return@runBlocking
                if (state.mode != NativeWorkMode.PRO || state.regular != null || state.link != null ||
                    pro.ownerId != observed.ownerId || pro.saveTarget != observed.target) return@runBlocking
                when (val retired = store.delete(catalog.revision, loaded.ref, clearRoute = true)) {
                    is NativeWorkResult.Ok -> return@runBlocking
                    is NativeWorkResult.Failed -> check(retired.reason == NativeWorkFailure.STALE) {
                        "Failed to retire the fixture's native root ${loaded.ref}: ${retired.reason}"
                    }
                }
            }
            error("The fixture's native root kept changing during retirement.")
        }
    }

    private suspend fun readCatalog(): NativeWorkCatalog = when (val result = store.recover()) {
        is NativeWorkResult.Ok -> result.value
        is NativeWorkResult.Failed -> error("Could not read native recovery: ${result.reason}")
    }

    private suspend fun load(catalog: NativeWorkCatalog): NativeWorkLoaded? {
        val ref = catalog.active?.ref ?: return null
        return when (val result = store.load(ref)) {
            is NativeWorkResult.Ok -> result.value
            is NativeWorkResult.Failed -> {
                check(result.reason == NativeWorkFailure.STALE) { "Could not read native root $ref: ${result.reason}" }
                null
            }
        }
    }
}

internal val fixtureWorkspaceChooser: SemanticsMatcher =
    hasContentDescription("Choose editing workspace", substring = false) and hasClickAction() and isEnabled()

internal fun ComposeContentTestRule.awaitFixtureWorkspaceChooser(): SemanticsNodeInteraction {
    val chooser = onNode(fixtureWorkspaceChooser)
    try {
        waitUntil("the mounted workspace chooser", 15_000) {
            onAllNodes(fixtureWorkspaceChooser).fetchSemanticsNodes().size == 1 && chooser.isDisplayed()
        }
    } catch (timeout: ComposeTimeoutException) {
        Log.i("GzNamedPro", "Workspace chooser unavailable. Dialogs: ${fixtureDialogText()}")
        throw timeout
    }
    return chooser
}

internal fun ComposeContentTestRule.fixtureDialogText(): List<String> = runCatching {
    onAllNodes(hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        .map { it.text }.distinct().take(16)
}.getOrElse { listOf("Dialog snapshot unavailable (${it.javaClass.simpleName})") }
