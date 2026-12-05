package com.pqopay.server

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SeedTest {
    @Test
    fun `hex of the right size is used as is`() {
        val hex = "00".repeat(31) + "ff"
        assertArrayEquals(ByteArray(31) + byteArrayOf(-1), seedFromSecret("X", hex, 32))
    }

    @Test
    fun `other secrets derive a stable seed of any size, separated by name`() {
        val secret = "q3Vt9wQ0bJmX2rU8yZp4LkE7sHcN1aGd/F6oTiWv5Yx="
        val a = seedFromSecret("PQO_TRANSPORT_SEED", secret, 96)
        assertEquals(96, a.size)
        assertArrayEquals(a, seedFromSecret("PQO_TRANSPORT_SEED", secret, 96))
        assertFalse(a.copyOf(32).contentEquals(seedFromSecret("PQO_ISSUER_SEED", secret, 32)))
    }

    @Test
    fun `short secrets are refused`() {
        assertThrows<IllegalArgumentException> { seedFromSecret("X", "hunter2", 32) }
    }
}
