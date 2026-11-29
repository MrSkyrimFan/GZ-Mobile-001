package com.greenezone.gzphotoeditor.editor

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class RegularCatalogStacksTest {
    @Test fun stackChangesOnlyOrderedOrganizationAndRetiresItsOwnIdentity() {
        val before = seed()
        val a = id(10)
        val b = id(20)
        val c = id(30)
        val key = id(200)
        val members = mutableListOf(b, a)
        val stacked = accepted(before.saveStack(key, null, "  Street sequence  ", members))
        members.reverse()
        assertEquals(RegularCatalog.Stack(key, 1, "Street sequence", listOf(b, a)), stacked.stack(key))
        assertEquals(before.query(), stacked.query())
        assertEquals(before.collections(), stacked.collections())
        assertEquals(before.dehydrate().sources, stacked.dehydrate().sources)
        assertSame(stacked, accepted(stacked.saveStack(key, 1, "Street sequence", listOf(b, a))))
        rejected(RegularCatalog.Rejection.STACK_MEMBERSHIP, stacked.saveStack(id(202), null, "Overlap", listOf(a, c)))
        rejected(RegularCatalog.Rejection.STACK_MEMBERSHIP, stacked.saveStack(id(202), null, "Duplicate", listOf(c, c)))
        rejected(RegularCatalog.Rejection.STACK_MEMBERSHIP, stacked.saveStack(id(202), null, "Single", listOf(c)))
        rejected(RegularCatalog.Rejection.MISSING, stacked.saveStack(id(202), null, "Unknown", listOf(c, id(99))))

        val reordered = accepted(stacked.saveStack(key, 1, "Second sequence", listOf(c, a, b)))
        assertEquals(RegularCatalog.Stack(key, 2, "Second sequence", listOf(c, a, b)), reordered.stack(key))
        rejected(RegularCatalog.Rejection.STALE, reordered.saveStack(key, 1, "Old version", listOf(a, b)))
        rejected(RegularCatalog.Rejection.STALE, reordered.unstack(key, 1))
        val removed = accepted(reordered.unstack(key, 2))
        assertNull(removed.stack(key))
        assertEquals(before.query(), removed.query())
        assertEquals(before.collection(id(100)), removed.collection(id(100)))
        rejected(RegularCatalog.Rejection.ID_COLLISION, removed.saveStack(key, null, "New use", listOf(c, b)))
    }

    @Test fun exactVersionFourRecordKeepsOlderCollectionsAndRejectsChecksummedTampering() {
        val before = seed()
        val key = id(200)
        val members = listOf(id(20), id(10))
        val stacked = accepted(before.saveStack(key, null, "Sequence", members))
        val v3 = encoded(before)
        assertEquals(3, ByteBuffer.wrap(v3).getShort(4).toInt())
        val oldIds = before.dehydrate().allocatedIds
        val recordStart = v3.size - 32 - (4 + 16 * oldIds.size)
        val independent = ByteArrayOutputStream()
        DataOutputStream(independent).use { wire ->
            val header = v3.copyOfRange(0, recordStart)
            ByteBuffer.wrap(header).putShort(4, 4)
            wire.write(header)
            wire.writeInt(1)
            wire.uuid(key)
            wire.writeLong(1)
            wire.writeInt(8)
            wire.write("Sequence".toByteArray(Charsets.UTF_8))
            wire.writeInt(members.size)
            members.forEach { wire.uuid(it) }
            val newIds = (oldIds + key).sorted()
            wire.writeInt(newIds.size)
            newIds.forEach { wire.uuid(it) }
        }
        val payload = independent.toByteArray()
        val expected = seal(payload)
        assertArrayEquals(expected, encoded(stacked))
        val restored = RegularCatalogCodec.read(expected.inputStream()).catalog
        assertEquals(stacked.dehydrate(), restored.dehydrate())
        assertArrayEquals(expected, encoded(restored))
        assertArrayEquals(v3, encoded(RegularCatalogCodec.read(v3.inputStream()).catalog))
        val removed = accepted(stacked.unstack(key, 1))
        assertEquals(3, ByteBuffer.wrap(encoded(removed)).getShort(4).toInt())
        assertEquals(removed.dehydrate(), RegularCatalogCodec.read(encoded(removed).inputStream()).catalog.dehydrate())

        val firstMember = recordStart + 4 + 16 + 8 + 4 + 8 + 4
        val changes: List<ByteBuffer.() -> Unit> = listOf(
            { putInt(recordStart, 0) },
            { putLong(recordStart + 4 + 16, 0) },
            { putLong(firstMember + 8, 99) },
            { putLong(firstMember + 8, 10) },
            { putInt(firstMember - 4, RegularCatalog.MAX_STACK_MEMBERS + 1) }
        )
        for (change in changes) {
            val changed = payload.copyOf().also { ByteBuffer.wrap(it).change() }
            assertThrows(RegularCatalogCodec.Malformed::class.java) {
                RegularCatalogCodec.read(seal(changed).inputStream())
            }
        }
    }

    @Test fun verifiedBackupMergesExactStackOrRejectsOverlapWithoutTouchingEitherCatalog() {
        val before = seed()
        val a = id(10)
        val b = id(20)
        val c = id(30)
        val key = id(200)
        val archive = accepted(before.saveStack(key, null, "Travel", listOf(b, a)))
        val current = accepted(before.saveStack(id(201), null, "Local", listOf(a, c)))
        val merged = RegularCatalogBackup.merge(before, archive, emptyMap())
        assertEquals(archive.dehydrate(), merged.dehydrate())
        assertSame(merged, RegularCatalogBackup.merge(merged, archive, emptyMap()))
        val previous = encoded(current)
        val archived = encoded(archive)
        assertThrows(RegularCatalogBackup.Conflict::class.java) {
            RegularCatalogBackup.merge(current, archive, emptyMap())
        }
        assertArrayEquals(previous, encoded(current))
        assertArrayEquals(archived, encoded(archive))

        val retired = accepted(archive.unstack(key, 1))
        assertThrows(RegularCatalogBackup.Conflict::class.java) {
            RegularCatalogBackup.merge(retired, archive, emptyMap())
        }
    }

    private fun seed(): RegularCatalog {
        var catalog = RegularCatalog.empty()
        for (value in listOf(10L, 20L, 30L)) {
            catalog = accepted(catalog.importOriginal(
                RegularCatalog.SourceAsset(id(value + 1), "content://catalog.stack/$value", "a0".repeat(32), value),
                id(value), id(value + 2), "Photo $value"
            ))
        }
        catalog = accepted(catalog.createSmartCollection(id(100), "Picked", RegularCatalog.SmartRule(minimumRating = 4)))
        return catalog
    }

    private fun DataOutputStream.uuid(id: UUID) {
        writeLong(id.mostSignificantBits)
        writeLong(id.leastSignificantBits)
    }

    private fun encoded(catalog: RegularCatalog): ByteArray = ByteArrayOutputStream().also {
        RegularCatalogCodec.write(catalog, it)
    }.toByteArray()

    private fun seal(payload: ByteArray): ByteArray = payload + MessageDigest.getInstance("SHA-256").digest(payload)

    private fun accepted(result: RegularCatalog.Update): RegularCatalog =
        (result as RegularCatalog.Update.Accepted).catalog

    private fun rejected(reason: RegularCatalog.Rejection, result: RegularCatalog.Update) {
        assertEquals(RegularCatalog.Update.Rejected(reason), result)
    }

    private fun id(value: Long): UUID = UUID(0, value)
}
