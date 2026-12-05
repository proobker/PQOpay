package com.pqopay.server

import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/** Same rules as the in-memory store, against a real PostgreSQL started for the test run. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresLedgerTest : LedgerContract() {
    private lateinit var pg: EmbeddedPostgres
    private lateinit var store: PostgresStore

    @BeforeAll
    fun startDatabase() {
        pg = EmbeddedPostgres.start()
        PostgresStore.migrate(pg.postgresDatabase)
        store = PostgresStore(pg.postgresDatabase)
    }

    @AfterAll
    fun stopDatabase() = pg.close()

    override fun clearStore() {
        pg.postgresDatabase.connection.use {
            it.createStatement().execute("truncate double_spends, bonds, loads, accounts")
        }
    }

    override fun store(): LedgerStore = store

    @Test
    fun `everything survives a restart`() {
        val issuer = MlDsa.generate()
        val alice = MlDsa.generate()
        val bob = MlDsa.generate()

        val before = Ledger(issuer, "NPR", store)
        before.register(alice.publicKey, KemKey.generate().publicKey)
        val bonds = before.load(alice.id, 2_500, "restart-1")
        before.ingest(bonds.first().transferTo(alice, bob.id, System.currentTimeMillis() / 1000))

        val after = Ledger(issuer, "NPR", PostgresStore(pg.postgresDatabase))
        assertEquals(alice.id, after.account(alice.id)!!.id)
        assertEquals(bonds.first().amount, after.heldBy(bob.id).sumOf { it.amount })
        assertEquals(2_500 - bonds.first().amount, after.heldBy(alice.id).sumOf { it.amount })
        assertTrue(runCatching { after.load(alice.id, 2_500, "restart-1") }.isFailure)
    }
}
