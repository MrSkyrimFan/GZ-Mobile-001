package com.greenezone.gzphotoeditor.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProPsdCopyrightTest {
    @Test
    fun rawNameBoundsKeepAbsentFalseAndTrueDistinct() {
        for (name in listOf(byteArrayOf(), ByteArray(255) { it.toByte() })) {
            val clear = ProPsdCopyright.fromBytes(name, copyrighted = false)
            val marked = ProPsdCopyright.fromBytes(name, copyrighted = true)

            assertEquals(name.size, clear.nameByteCount)
            assertEquals(name.size, marked.nameByteCount)
            assertArrayEquals(name, clear.copyNameBytes())
            assertArrayEquals(name, marked.copyNameBytes())
            assertFalse(clear.copyrighted)
            assertTrue(marked.copyrighted)
            assertEquals(3, setOf<ProPsdCopyright?>(null, clear, marked).size)
        }
    }

    @Test
    fun inputAndReturnedArraysCannotChangeRetainedValueOrHash() {
        val input = byteArrayOf(0, -128, -1, 65)
        val expected = input.copyOf()
        val value = ProPsdCopyright.fromBytes(input, copyrighted = false)
        val equal = ProPsdCopyright.fromBytes(expected, copyrighted = false)
        val hash = value.hashCode()
        val retained = hashSetOf(value)

        input.fill(7)
        value.copyNameBytes().fill(9)

        assertEquals(4, value.nameByteCount)
        assertArrayEquals(expected, value.copyNameBytes())
        assertEquals(equal, value)
        assertEquals(hash, value.hashCode())
        assertEquals(equal.hashCode(), value.hashCode())
        assertTrue(retained.contains(equal))
    }

    @Test
    fun equalityIncludesEveryRawNameByteAndTheFlag() {
        val name = byteArrayOf(0, 1, -128, -1)
        val value = ProPsdCopyright.fromBytes(name, copyrighted = true)
        val equal = ProPsdCopyright.fromBytes(name.copyOf(), copyrighted = true)

        assertEquals(value, equal)
        assertEquals(value.hashCode(), equal.hashCode())
        for (index in name.indices) {
            val changed = name.copyOf()
            changed[index] = (changed[index].toInt() xor 1).toByte()
            assertFalse(value == ProPsdCopyright.fromBytes(changed, copyrighted = true))
        }
        assertFalse(value == ProPsdCopyright.fromBytes(name + byteArrayOf(0), copyrighted = true))
        assertFalse(value == ProPsdCopyright.fromBytes(name, copyrighted = false))
        assertFalse(value.equals(null))
        assertFalse(value.equals(name))
    }

    @Test
    fun oversizedNameRefusesWithoutChangingCallerBytes() {
        val name = ByteArray(256) { (255 - it).toByte() }
        val original = name.copyOf()
        for (flag in listOf(false, true)) {
            try {
                ProPsdCopyright.fromBytes(name, flag)
                fail("A 256-byte Pascal name must be refused.")
            } catch (_: IllegalArgumentException) {
                assertArrayEquals(original, name)
            }
        }
    }
}
