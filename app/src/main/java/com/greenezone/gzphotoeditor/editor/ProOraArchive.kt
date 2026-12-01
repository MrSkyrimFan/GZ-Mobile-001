package com.greenezone.gzphotoeditor.editor

import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.ZipOutputStream

/** Checked OpenRaster resources only. Publication of the staged stream belongs to the caller. */
internal object ProOraArchive {
    val mimeType: String get() = ProOraLimits.MIME
    private val fixedNames = setOf(ProOraLimits.MIME_PATH, ProOraLimits.STACK_PATH,
        ProOraLimits.MERGED_PATH, ProOraLimits.PREVIEW_PATH)

    fun read(input: InputStream, checkActive: () -> Unit = {}): ProOraPackage {
        try {
            val entries = ProOraZip.read(input, checkActive)
            val xml = entries[ProOraLimits.STACK_PATH] ?: throw ProOraRejected("The OpenRaster layer stack is missing.")
            val parsed = ProOraStackXml.read(xml, checkActive)
            val leaves = layers(parsed.roots)
            val images = linkedMapOf<String, ProOraPng>()
            var pixels = 0L
            for (leaf in leaves) {
                checkActive()
                val image = images[leaf.source] ?: run {
                    val bytes = entries[leaf.source] ?: throw ProOraRejected("The pixel resource for ${leaf.name} is missing.", leaf.id)
                    try {
                        ProOraPngCodec.inspect(bytes, checkActive).also { images[leaf.source] = it }
                    } catch (problem: ProOraRejected) {
                        throw ProOraRejected("Layer ${leaf.name}: ${problem.message}", leaf.id)
                    }
                }
                pixels += image.size.pixelCount
                rejectUnless(pixels <= ProOraLimits.MAX_RASTER_PIXELS, "The OpenRaster layers exceed the total pixel budget.")
            }
            val merged = requiredPng(entries, ProOraLimits.MERGED_PATH, checkActive)
            val thumbnail = requiredPng(entries, ProOraLimits.PREVIEW_PATH, checkActive)
            val notes = parsed.notes.toMutableList()
            val opaque = linkedMapOf<String, ProOraOpaqueFile>()
            for ((path, bytes) in entries) {
                if (path in fixedNames || path in images) continue
                rejectUnless(bytes.size <= ProOraLimits.MAX_OPAQUE_BYTES, "An unreferenced OpenRaster resource exceeds the opaque preservation budget.")
                opaque[path] = ProOraOpaqueFile(bytes)
                notes += ProOraRecordNote(null, path, "Unreferenced file retained without interpreting its contents.")
            }
            return ProOraPackage(parsed.name, parsed.size, parsed.roots, images, merged, thumbnail,
                parsed.xResolution, parsed.yResolution, parsed.metadata, opaque, notes, version = parsed.version)
                .also(::validate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (declined: ProOraRejected) {
            throw declined
        } catch (_: OutOfMemoryError) {
            throw ProOraRejected("There is not enough memory to stage this OpenRaster file.")
        } catch (_: Exception) {
            throw ProOraRejected("The OpenRaster ZIP, layer stack or pixel resources could not be read.")
        }
    }

    /** Validate and encode without closing the caller's destination or replacing any project file. */
    fun write(project: ProOraPackage, output: OutputStream, checkActive: () -> Unit = {}) {
        checkActive()
        validate(project)
        val xml = ProOraStackXml.write(project, checkActive)
        val expanded = xml.size.toLong() + ProOraLimits.MIME.length + project.merged.byteCount + project.thumbnail.byteCount +
            project.images.values.sumOf { it.byteCount.toLong() } + project.opaqueFiles.values.sumOf { it.byteCount.toLong() }
        rejectUnless(expanded <= ProOraLimits.MAX_ARCHIVE_BYTES - 24_576L,
            "The complete OpenRaster package exceeds the byte budget.")
        val shield = object : FilterOutputStream(output) {
            override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
            override fun close() = flush()
        }
        ZipOutputStream(shield, Charsets.UTF_8).use { zip ->
            ProOraZip.writeBytes(zip, ProOraLimits.MIME_PATH, ProOraLimits.MIME.toByteArray(Charsets.US_ASCII))
            ProOraZip.writeBytes(zip, ProOraLimits.STACK_PATH, xml)
            for ((path, png) in project.images.toSortedMap()) {
                checkActive()
                ProOraZip.write(zip, path, png.byteCount, png::updateCrc, png::writeTo)
            }
            checkActive()
            ProOraZip.write(zip, ProOraLimits.MERGED_PATH, project.merged.byteCount, project.merged::updateCrc, project.merged::writeTo)
            ProOraZip.write(zip, ProOraLimits.PREVIEW_PATH, project.thumbnail.byteCount,
                project.thumbnail::updateCrc, project.thumbnail::writeTo)
            for ((path, file) in project.opaqueFiles.toSortedMap()) {
                checkActive()
                ProOraZip.write(zip, path, file.byteCount, file::updateCrc, file::writeTo)
            }
            checkActive()
            zip.finish()
        }
    }

    fun layers(nodes: List<ProOraNode>): List<ProOraNode.Layer> = buildList {
        fun append(values: List<ProOraNode>) {
            for (node in values) when (node) {
                is ProOraNode.Layer -> add(node)
                is ProOraNode.Group -> append(node.children)
            }
        }
        append(nodes)
    }

    private fun requiredPng(entries: Map<String, ByteArray>, path: String, checkActive: () -> Unit): ProOraPng =
        ProOraPngCodec.inspect(entries[path] ?: throw ProOraRejected("Required OpenRaster PNG is missing ($path)."), checkActive)

    private fun validate(project: ProOraPackage) {
        rejectUnless(ProOraLimits.supports(project.size) && ProOraLimits.text(project.name, ProOraLimits.MAX_NAME),
            "The OpenRaster image record exceeds its bounds.")
        rejectUnless((project.xResolution == null) == (project.yResolution == null) &&
            (project.xResolution ?: 1) >= 1 && (project.yResolution ?: 1) >= 1, "Invalid OpenRaster resolution pair.")
        rejectUnless(project.merged.size == project.size && project.merged.bitDepth in setOf(8, 16),
            "Merged OpenRaster pixels do not match the image dimensions or depth.")
        rejectUnless(project.thumbnail.size.edge <= 256 && !project.thumbnail.interlaced && project.thumbnail.bitDepth == 8,
            "The OpenRaster thumbnail must be a non-interlaced 8-bit PNG at most 256 pixels per edge.")
        rejectUnless(project.images.size + project.opaqueFiles.size + fixedNames.size <= ProOraLimits.MAX_ENTRIES &&
            project.opaqueFiles.keys.none { it in fixedNames || it in project.images || !ProOraLimits.safePath(it) },
            "The OpenRaster package has conflicting or excessive resources.")
        rejectUnless(project.opaqueFiles.values.all { it.byteCount <= ProOraLimits.MAX_OPAQUE_BYTES },
            "An opaque OpenRaster resource exceeds its preservation budget.")
        val ids = mutableSetOf<String>()
        val sources = mutableSetOf<String>()
        var layerCount = 0
        var groupCount = 0
        var totalPixels = 0L
        fun walk(nodes: List<ProOraNode>, depth: Int) {
            for (node in nodes) {
                rejectUnless(ProMath.validId(node.id) && ids.add(node.id) && node.opacity in 0f..1f &&
                    ProOraLimits.text(node.name, ProOraLimits.MAX_NAME), "An OpenRaster layer or group record is invalid.")
                ProOraLimits.blend(node.blend, node.id)
                validateMetadata(node.metadata, if (node is ProOraNode.Layer) setOf("id", "background")
                    else setOf("id", "edit-locked"))
                when (node) {
                    is ProOraNode.Layer -> {
                        val image = project.images[node.source]
                            ?: throw ProOraRejected("An OpenRaster layer resource is missing for ${node.name}.", node.id)
                        totalPixels += image.size.pixelCount
                        rejectUnless(++layerCount <= ProOraLimits.MAX_LAYERS && totalPixels <= ProOraLimits.MAX_RASTER_PIXELS &&
                            node.source !in fixedNames && ProOraLimits.safePath(node.source) &&
                            node.source.endsWith(".png", ignoreCase = true) &&
                            node.x in -ProOraLimits.MAX_OFFSET..ProOraLimits.MAX_OFFSET &&
                            node.y in -ProOraLimits.MAX_OFFSET..ProOraLimits.MAX_OFFSET, "An OpenRaster raster layer exceeds its bounds.")
                        sources += node.source
                    }
                    is ProOraNode.Group -> {
                        rejectUnless(++groupCount <= ProOraLimits.MAX_GROUPS && depth < ProOraLimits.MAX_DEPTH,
                            "The OpenRaster group tree exceeds its bounds.")
                        walk(node.children, depth + 1)
                    }
                }
            }
        }
        validateMetadata(project.metadata)
        walk(project.roots, 0)
        rejectUnless(sources == project.images.keys, "Every indexed OpenRaster PNG must belong to a layer.")
    }

    private fun validateMetadata(fields: List<ProOraAttribute>, occupied: Set<String> = emptySet()) {
        rejectUnless(fields.size <= ProOraLimits.MAX_ATTRIBUTES &&
            fields.map { it.namespace to it.name }.toSet().size == fields.size &&
            fields.all {
                it.namespace.isNotEmpty() && it.namespace != "http://www.w3.org/2000/xmlns/" &&
                    it.namespace != "http://www.w3.org/XML/1998/namespace" &&
                    !(it.namespace == ProOraLimits.EXTENSION && it.name in occupied) &&
                    ProOraLimits.text(it.namespace, 256) && ProOraLimits.xmlName.matches(it.name) &&
                    ProOraLimits.text(it.value, ProOraLimits.MAX_NOTE_VALUE)
            }, "An OpenRaster extension record is not safely serializable.")
    }
}
