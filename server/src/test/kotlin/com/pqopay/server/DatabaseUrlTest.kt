package com.pqopay.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DatabaseUrlTest {
    @Test
    fun `render style url becomes jdbc with credentials split out`() {
        val db = parseDatabaseUrl("postgresql://pqopay:s%40cret@dpg-abc123-a:5432/pqopay", null, null)
        assertEquals("jdbc:postgresql://dpg-abc123-a:5432/pqopay", db.jdbcUrl)
        assertEquals("pqopay", db.user)
        assertEquals("s@cret", db.password)
    }

    @Test
    fun `query and missing port are kept as is`() {
        val db = parseDatabaseUrl("postgres://u:p@db.example.com/pqopay?sslmode=require", null, null)
        assertEquals("jdbc:postgresql://db.example.com/pqopay?sslmode=require", db.jdbcUrl)
    }

    @Test
    fun `jdbc urls pass through with explicit credentials`() {
        val db = parseDatabaseUrl("jdbc:postgresql://localhost/pqopay", "a", "b")
        assertEquals(DatabaseUrl("jdbc:postgresql://localhost/pqopay", "a", "b"), db)
    }
}
