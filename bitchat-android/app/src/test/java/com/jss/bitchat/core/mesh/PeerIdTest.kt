package com.jss.bitchat.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerIdTest {

    @Test
    fun `uppercase hex input is canonicalized to lowercase`() {
        val uppercase = PeerId("AABBCCDDEEFF00112233445566778899")
        val lowercase = PeerId("aabbccddeeff00112233445566778899")

        assertEquals(lowercase, uppercase)
        assertEquals(lowercase.hashCode(), uppercase.hashCode())
        assertEquals("aabbccddeeff00112233445566778899", uppercase.value)
    }

    @Test
    fun `byte round trip preserves identity`() {
        val original = PeerId("00112233445566778899aabbccddeeff")
        val decoded = PeerId.fromByteArray(original.toByteArray())

        assertEquals(original, decoded)
        assertEquals(original.value, decoded.value)
    }

    @Test
    fun `peer ids with different values are not equal`() {
        val first = PeerId("11111111111111111111111111111111")
        val second = PeerId("22222222222222222222222222222222")

        assertNotEquals(first, second)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects wrong length`() {
        PeerId("abcd")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non hexadecimal characters`() {
        PeerId("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz")
    }

    @Test
    fun `accepts all hexadecimal digits`() {
        val id = PeerId("0123456789abcdefABCDEF0123456789")
        assertTrue(id.value.startsWith("0123456789abcdef"))
        assertEquals(32, id.value.length)
    }
}
