package com.greenezone.gzphotoeditor.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Link-only Pro projects carry native records and verified references, with no original media payload. */
internal object LinkedProProjectFile {
    const val MIME = "application/vnd.greenezone.pro+gzprolink"
    private val grants = ProLinkGrantLeases()

    data class Slot(
        val source: ProMaskSourceRef,
        val currentNames: List<String>,
        val resetNames: List<String>
    ) {
        val key: String get() = source.sha256
    }

    class Plan internal constructor(
        val slots: List<Slot>,
        val selectedLayerId: String?,
        private val bind: (Map<String, String>) -> ProStore.SavedProject
    ) {
        fun resolve(context: Context, choices: Map<String, Uri>, checkActive: () -> Unit): Verified {
            if (choices.keys != slots.mapTo(mutableSetOf()) { it.key } || choices.values.toSet().size != choices.size) {
                throw IOException("Choose the matching original for every source.")
            }
            // Refresh every source before acquiring any persistent permission.
            for (slot in slots) verify(context, slot, choices.getValue(slot.key), checkActive)
            val project = bind(choices.mapValues { it.value.toString() })
            if (!ProMath.valid(project.document) || (project.resetDocument.layers.isNotEmpty() &&
                    !ProMath.valid(project.resetDocument))) {
                throw IOException("The linked originals cannot be attached to these layers.")
            }
            val acquired = mutableListOf<ProLinkGrantLeases.Lease>()
            try {
                for (uri in choices.values.distinct()) keepReadable(context, uri, checkActive)?.let(acquired::add)
                // A provider may have changed between the original selection and persistent grant.
                for (slot in slots) verify(context, slot, choices.getValue(slot.key), checkActive)
                checkActive()
                return Verified(project, selectedLayerId, acquired.toList())
            } catch (problem: Throwable) {
                acquired.forEach { it.close() }
                throw problem
            }
        }
    }

    class Verified internal constructor(
        val project: ProStore.SavedProject,
        val selectedLayerId: String?,
        private val acquired: List<ProLinkGrantLeases.Lease>
    ) : Closeable {
        fun adopted() = acquired.forEach { it.adopted() }

        override fun close() = acquired.forEach { it.close() }
    }

    fun write(
        context: Context, project: ProStore.SavedProject, selectedLayerId: String?,
        output: OutputStream, checkActive: () -> Unit
    ) = EmbeddedProProjectFile.writeLink(context, project, selectedLayerId, output, checkActive)

    fun read(context: Context, input: InputStream, checkActive: () -> Unit): Plan {
        val archive = EmbeddedProProjectFile.readLink(context, input, checkActive)
        val slots = archive.originals.map { source ->
            val (current, reset) = archive.usesOf(source)
            Slot(source, current, reset)
        }
        return Plan(slots, archive.selectedLayerId, archive::bindLinks)
    }

    /** Relink the exact selected binding's URI; share only aliases already bound to this same source. */
    fun mounted(project: ProStore.SavedProject, selectedId: String, expected: ProMaskSourceRef): Plan? {
        val selected = project.document.layers.getOrNull(project.document.indexOfLayerId(selectedId))
            ?.takeIf { it.originalIdentity == expected && it.kind == ProLayerKind.IMAGE } ?: return null
        fun matches(layer: ProLayer) = layer.kind == ProLayerKind.IMAGE &&
            layer.uri == selected.uri && layer.originalIdentity == expected
        val slot = Slot(expected, project.document.layers.filter(::matches).map { it.name },
            project.resetDocument.layers.filter(::matches).map { it.name })
        return Plan(listOf(slot), selectedId) { mapped ->
            val uri = mapped.getValue(slot.key)
            fun remap(document: ProDocument) = document.copy(layers = document.layers.map { layer ->
                if (matches(layer)) layer.copy(uri = uri) else layer
            })
            ProStore.SavedProject(remap(project.document), remap(project.resetDocument))
        }
    }

    fun verify(context: Context, slot: Slot, uri: Uri, checkActive: () -> Unit) =
        EmbeddedProProjectFile.verifyLinkOriginal(context, uri, slot.source, checkActive)

    private fun keepReadable(
        context: Context, uri: Uri, checkActive: () -> Unit
    ): ProLinkGrantLeases.Lease? {
        checkActive()
        if (uri.authority == context.packageName + ".nativework") {
            if (ProOraSourceStore.requireSource(context, uri) || EmbeddedCollageFile.requireSource(context, uri) ||
                EmbeddedProSources.isAcceptedSource(context, uri)) return null
            throw IOException("This app source is unavailable for a permanent link.")
        }
        if (ownedMedia(context, uri)) return null

        val resolver = context.contentResolver
        fun alreadyHeld() = resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri }
        fun release() {
            try {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
        }
        return grants.hold(context.packageName + "|" + uri, ::alreadyHeld, acquire = {
            checkActive()
            var acquiredHere = false
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                acquiredHere = true
                if (!alreadyHeld()) throw IOException("This provider did not keep the original available.")
            } catch (failure: Throwable) {
                if (acquiredHere) release()
                if (failure is SecurityException) {
                    throw IOException("Choose an original that this provider lets Pro keep available.", failure)
                }
                throw failure
            }
        }, release = ::release)
    }

    private fun ownedMedia(context: Context, uri: Uri): Boolean {
        if (uri.authority != MediaStore.AUTHORITY || uri.lastPathSegment?.toLongOrNull() == null ||
            uri.query != null || uri.fragment != null) return false
        return try {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
                null, null, null)?.use { cursor ->
                cursor.moveToFirst() && cursor.getString(0) == context.packageName
            } == true
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

}
