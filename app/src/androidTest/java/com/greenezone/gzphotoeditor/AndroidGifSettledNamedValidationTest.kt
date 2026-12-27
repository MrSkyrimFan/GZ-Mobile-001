package com.greenezone.gzphotoeditor

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.greenezone.gzphotoeditor.editor.GifDocument
import com.greenezone.gzphotoeditor.editor.GifStore
import com.greenezone.gzphotoeditor.editor.NamedProject
import com.greenezone.gzphotoeditor.editor.ProjectKind
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidGifSettledNamedValidationTest {
    @Test
    fun settledNamedBatchMatchesExactOwnersWithoutMutation() {
        val instrumentationContext = InstrumentationRegistry.getInstrumentation().context
        val root = Files.createTempDirectory(instrumentationContext.cacheDir.toPath(), "gz-settled-named-")
        var completed = false
        try {
            val recipe = GifDocument(
                frames = listOf("content://gz-settled-fixture/first", "content://gz-settled-fixture/second"),
                delayMs = 350
            )
            val changedRecipe = recipe.copy(delayMs = 510)

            val healthy = Case(instrumentationContext, root, "healthy")
            val original = healthy.save("Original", recipe)
            val sibling = healthy.save("Sibling", changedRecipe)
            val wrongContent = NamedProject(original.project, changedRecipe)
            assertMatch(healthy, "two exact named projects", listOf(original, sibling), true)
            assertMatch(healthy, "matching ref with wrong recipe", listOf(wrongContent), false)
            assertMatch(healthy, "conflicting repeated ref, valid first", listOf(original, wrongContent), false)
            assertMatch(healthy, "conflicting repeated ref, invalid first", listOf(wrongContent, original), false)
            val wrongSiblingContent = NamedProject(sibling.project, recipe)
            assertMatch(healthy, "valid first, distinct second with wrong recipe", listOf(original, wrongSiblingContent), false)

            val noDirectory = Case(instrumentationContext, root, "missing-directory")
            assertFalse(Files.exists(noDirectory.projectDirectory, NOFOLLOW_LINKS))
            assertMatch(noDirectory, "missing project directory", listOf(original), false)
            assertFalse(Files.exists(noDirectory.projectDirectory, NOFOLLOW_LINKS))

            val noIdentity = Case(instrumentationContext, root, "missing-uuid")
            val missingIdentity = noIdentity.save("Original", recipe)
            val idPath = noIdentity.identityFile(missingIdentity)
            Files.delete(idPath)
            assertMatch(noIdentity, "matching primary without UUID", listOf(missingIdentity), false)
            assertFalse(Files.exists(idPath, NOFOLLOW_LINKS))

            listOf(".bak", ".new").forEachIndexed { index, suffix ->
                val case = Case(instrumentationContext, root, "uuid-sidecar-" + index)
                val expected = case.save("Original", recipe)
                val identity = case.identityFile(expected)
                Files.copy(identity, identity.resolveSibling(identity.fileName.toString() + suffix))
                assertMatch(case, "unsettled UUID " + suffix, listOf(expected), false)
            }

            val backupOnly = Case(instrumentationContext, root, "backup-only")
            val backedUp = backupOnly.save("Original", recipe)
            val base = backupOnly.primary(backedUp)
            Files.move(base, base.resolveSibling(base.fileName.toString() + ".bak"))
            assertMatch(backupOnly, "valid backup without primary", listOf(backedUp), false)

            val primaryWithBackup = Case(instrumentationContext, root, "primary-and-backup")
            val expectedPrimary = primaryWithBackup.save("Original", recipe)
            val healthyPrimary = primaryWithBackup.primary(expectedPrimary)
            assertMatch(primaryWithBackup, "healthy primary before adding backup", listOf(expectedPrimary), true)
            Files.copy(healthyPrimary, healthyPrimary.resolveSibling(healthyPrimary.fileName.toString() + ".bak"))
            assertMatch(primaryWithBackup, "valid backup beside healthy primary", listOf(expectedPrimary), false)

            listOf(
                ".new",
                ".save-pending", ".save-pending.bak", ".save-pending.new",
                ".save-previous", ".save-previous.bak", ".save-previous.new"
            ).forEachIndexed { index, suffix ->
                val case = Case(instrumentationContext, root, "payload-sidecar-" + index)
                val expected = case.save("Original", recipe)
                val primary = case.primary(expected)
                // The settled check must refuse presence, without trying to read or repair a transaction.
                Files.copy(primary, primary.resolveSibling(primary.fileName.toString() + suffix))
                assertMatch(case, "strict payload sidecar " + suffix, listOf(expected), false)
            }

            val version = Case(instrumentationContext, root, "version-turnover")
            val oldVersion = version.save("Original", recipe)
            val currentVersion = version.save("Original", changedRecipe)
            assertEquals(oldVersion.project.id, currentVersion.project.id)
            assertTrue("Update must change the payload version", oldVersion.project.version != currentVersion.project.version)
            assertMatch(version, "updated project matches current ref", listOf(currentVersion), true)
            val staleRefWithCurrentRecipe = NamedProject(oldVersion.project, changedRecipe)
            assertMatch(version, "old version with current recipe", listOf(staleRefWithCurrentRecipe), false)
            assertMatch(version, "same UUID with newer payload", listOf(oldVersion), false)

            val identity = Case(instrumentationContext, root, "uuid-turnover")
            val oldIdentity = identity.save("Original", recipe)
            val originalBytes = Files.readAllBytes(identity.primary(oldIdentity))
            assertTrue(GifStore.deleteNamed(identity.context, oldIdentity.project))
            val currentIdentity = identity.save("Original", recipe)
            assertTrue("Recreate must change the project UUID", oldIdentity.project.id != currentIdentity.project.id)
            assertEquals(oldIdentity.project.version, currentIdentity.project.version)
            assertArrayEquals(originalBytes, Files.readAllBytes(identity.primary(currentIdentity)))
            assertMatch(identity, "recreated project matches current ref", listOf(currentIdentity), true)
            assertMatch(identity, "same bytes and version with new UUID", listOf(oldIdentity), false)
            completed = true
        } finally {
            // Failed or unsettled cases remain available for inspection, with the original error intact.
            if (completed) assertTrue("Could not remove private fixture " + root, root.toFile().deleteRecursively())
        }
    }

    private fun assertMatch(
        case: Case,
        label: String,
        expected: List<NamedProject<GifDocument>>,
        accepted: Boolean
    ) {
        assertEquals("Resolver calls before " + label, 0, case.resolverCalls)
        val before = rawTree(case.root)
        val result = GifStore.matchesSettledNamed(case.context, expected)
        val after = rawTree(case.root)
        assertEquals("Raw tree changed for " + label + " (" + case.root + ")", before, after)
        assertEquals("Resolver calls after " + label, 0, case.resolverCalls)
        assertEquals(label, accepted, result)
    }

    private class Case(base: Context, parent: Path, name: String) {
        val root: Path = Files.createDirectory(parent.resolve(name))
        private val files = Files.createDirectory(root.resolve("files"))
        private val cache = Files.createDirectory(root.resolve("cache"))
        val projectDirectory: Path = files.resolve("gz_gif_projects")
        var resolverCalls = 0
            private set

        val context: Context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = files.toFile()
            override fun getCacheDir(): File = cache.toFile()
            override fun getContentResolver(): ContentResolver {
                resolverCalls++
                throw AssertionError("Named matcher or still-photo setup accessed the resolver: " + root)
            }
        }

        fun save(name: String, recipe: GifDocument): NamedProject<GifDocument> {
            assertTrue("Real named save failed: " + root, GifStore.save(context, name, recipe))
            val actual = requireNotNull(GifStore.loadNamed(context, name)) { "Real named load failed: " + root }
            assertEquals(name, actual.project.name)
            assertEquals(recipe, actual.content)
            return NamedProject(actual.project, recipe)
        }

        fun primary(project: NamedProject<GifDocument>): Path {
            val key = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(project.project.name.toByteArray(Charsets.UTF_8))
            return projectDirectory.resolve(key + ".gzgif").also {
                assertTrue("Primary missing: " + it, Files.isRegularFile(it, NOFOLLOW_LINKS))
            }
        }

        fun identityFile(project: NamedProject<GifDocument>): Path {
            val uuid = project.project.id.toByteArray(Charsets.UTF_8)
            assertEquals(36, uuid.size)
            return Files.walk(files).use { paths ->
                paths.iterator().asSequence()
                    .filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && Files.size(it) == uuid.size.toLong() }
                    .filter { Files.readAllBytes(it).contentEquals(uuid) }
                    .single()
            }
        }
    }

    private data class RawEntry(val path: String, val bytes: List<Byte>?)

    private fun rawTree(root: Path): List<RawEntry> = Files.walk(root).use { paths ->
        paths.iterator().asSequence().map { path ->
            val relativePath = root.relativize(path).toString()
            val bytes = if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                null
            } else {
                check(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected fixture entry: " + path }
                Files.readAllBytes(path).toList()
            }
            RawEntry(relativePath, bytes)
        }.sortedBy { it.path }.toList()
    }
}
