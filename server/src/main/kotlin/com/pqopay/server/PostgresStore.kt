package com.pqopay.server

import com.pqopay.core.BondChain
import com.pqopay.core.Bytes
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import javax.sql.DataSource

/**
 * PostgreSQL storage. Each [tx] is one database transaction at READ COMMITTED; bonds are
 * locked with SELECT ... FOR UPDATE, so two syncs carrying the same bond queue up behind
 * each other instead of both "winning".
 */
class PostgresStore(private val db: DataSource) : LedgerStore {

    override fun <T> tx(block: LedgerTx.() -> T): T = db.connection.use { conn ->
        conn.autoCommit = false
        try {
            Tx(conn).block().also { conn.commit() }
        } catch (e: Throwable) {
            conn.rollback()
            throw e
        }
    }

    private class Tx(private val c: Connection) : LedgerTx {

        override fun account(id: Bytes): Account? =
            c.query("select id, public_key, kem_public_key, frozen from accounts where id = ?", id) { rs ->
                Account(Bytes(rs.getBytes(1)), rs.getBytes(2), rs.getBytes(3), rs.getBoolean(4))
            }.firstOrNull()

        override fun insertAccount(account: Account): Account {
            c.update(
                "insert into accounts (id, public_key, kem_public_key) values (?, ?, ?) on conflict (id) do nothing",
                account.id, account.publicKey, account.kemPublicKey,
            )
            // Someone may have registered the same key a moment earlier; return what's stored.
            return account(account.id)!!
        }

        override fun freeze(id: Bytes) {
            c.update("update accounts set frozen = true where id = ?", id)
        }

        override fun insertLoad(account: Bytes, amount: Long, currency: String, paymentRef: String): Boolean =
            c.update(
                "insert into loads (account_id, amount, currency, payment_ref) values (?, ?, ?, ?) on conflict (payment_ref) do nothing",
                account, amount, currency, paymentRef,
            ) == 1

        override fun insertBond(chain: BondChain, mintedFor: Bytes) {
            val b = chain.bond
            c.update(
                """insert into bonds (id, amount, currency, issued_at, expires_at, minted_for, owner, hops, chain)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                b.id, b.amount, b.currency, ts(b.issuedAt), ts(b.expiresAt), mintedFor, chain.owner, chain.hops.size, chain.encode(),
            )
        }

        override fun lockBond(id: Bytes): BondRecord? =
            c.query("select chain, retired_at is not null from bonds where id = ? for update", id) { rs ->
                BondRecord(BondChain.decode(rs.getBytes(1)), rs.getBoolean(2))
            }.firstOrNull()

        override fun updateChain(chain: BondChain) {
            c.update(
                "update bonds set chain = ?, owner = ?, hops = ?, updated_at = now() where id = ?",
                chain.encode(), chain.owner, chain.hops.size, chain.id,
            )
        }

        override fun lockLiveBondsOwnedBy(owner: Bytes): List<BondChain> =
            c.query("select chain from bonds where owner = ? and retired_at is null order by expires_at for update", owner) { rs ->
                BondChain.decode(rs.getBytes(1))
            }

        override fun retire(ids: List<Bytes>, at: Long) {
            if (ids.isEmpty()) return
            c.prepareStatement("update bonds set retired_at = ? where id = ?").use { ps ->
                for (id in ids) {
                    ps.setTimestamp(1, ts(at))
                    ps.setBytes(2, id.toByteArray())
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }

        override fun recordDoubleSpend(spend: DoubleSpend, conflicting: BondChain) {
            c.update(
                """insert into double_spends (bond_id, hop_index, cheater, conflicting_chain, detected_at)
                   values (?, ?, ?, ?, ?) on conflict (bond_id, hop_index) do nothing""",
                spend.bondId, spend.hopIndex, spend.cheater, conflicting.encode(), ts(spend.detectedAt),
            )
        }

        override fun doubleSpends(): List<DoubleSpend> =
            c.query("select cheater, bond_id, hop_index, detected_at from double_spends order by id") { rs ->
                DoubleSpend(Bytes(rs.getBytes(1)), Bytes(rs.getBytes(2)), rs.getInt(3), rs.getTimestamp(4).toInstant().epochSecond)
            }
    }

    companion object {
        fun connect(url: String, user: String?, password: String?, maxPoolSize: Int = 10): PostgresStore {
            val config = HikariConfig().apply {
                jdbcUrl = url
                username = user
                this.password = password
                maximumPoolSize = maxPoolSize
                poolName = "pqopay"
            }
            val ds = HikariDataSource(config)
            migrate(ds)
            return PostgresStore(ds)
        }

        fun migrate(ds: DataSource) {
            Flyway.configure().dataSource(ds).load().migrate()
        }
    }
}

private fun ts(epochSeconds: Long) = Timestamp.from(Instant.ofEpochSecond(epochSeconds))

private fun PreparedStatement.bind(args: Array<out Any?>) {
    args.forEachIndexed { i, a ->
        when (a) {
            is Bytes -> setBytes(i + 1, a.toByteArray())
            is ByteArray -> setBytes(i + 1, a)
            is Timestamp -> setTimestamp(i + 1, a)
            else -> setObject(i + 1, a)
        }
    }
}

private fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeQuery().use { rs ->
            val out = ArrayList<T>()
            while (rs.next()) out += map(rs)
            out
        }
    }

private fun Connection.update(sql: String, vararg args: Any?): Int =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeUpdate()
    }
