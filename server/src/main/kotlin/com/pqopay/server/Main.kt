package com.pqopay.server

import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SigningKey
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import java.io.File

private val log = LoggerFactory.getLogger("pqopay")

fun main() = runServer(openStore())

/** Starts the API on PORT (default 8080) over [store]. Blocks until shutdown. */
fun runServer(store: LedgerStore) {
    val port = System.getenv("PORT")?.toInt() ?: 8080
    val dataDir = File(System.getenv("PQO_DATA_DIR") ?: "data").apply { mkdirs() }
    val currency = System.getenv("PQO_CURRENCY") ?: "NPR"
    val devPayments = System.getenv("PQO_DEV_PAYMENTS") == "1"

    val issuer = loadIssuerKey(File(dataDir, "issuer.seed"))
    val transport = loadTransportKey(File(dataDir, "transport.seed"))
    val ledger = Ledger(issuer, currency, store)
    val gateway: PaymentGateway = if (devPayments) {
        log.warn("PQO_DEV_PAYMENTS=1: accepting fake dev_ payment tokens")
        DevPaymentGateway()
    } else {
        error("no payment gateway configured; set PQO_DEV_PAYMENTS=1 for local testing")
    }

    log.info("issuer key {}", issuer.id)
    embeddedServer(Netty, port = port) { pqoPayApi(ledger, transport, gateway) }.start(wait = true)
}

/**
 * Dev only: the issuer seed sits in a plain file. In production it belongs in an HSM or
 * KMS, since anyone holding it can mint money.
 */
private fun loadIssuerKey(file: File): SigningKey {
    if (file.exists()) return SigningKey(file.readBytes())
    val key = MlDsa.generate()
    file.writeBytes(key.seedBytes())
    log.info("generated a new issuer key at {}", file.absolutePath)
    return key
}

private fun loadTransportKey(file: File): KemKey {
    if (file.exists()) return KemKey(file.readBytes())
    return KemKey.generate().also { file.writeBytes(it.seedBytes()) }
}

/**
 * PostgreSQL when DATABASE_URL is set (jdbc:postgresql://host:5432/pqopay), otherwise an
 * in-memory store that forgets everything on restart.
 */
private fun openStore(): LedgerStore {
    val url = System.getenv("DATABASE_URL")
    if (url.isNullOrBlank()) {
        log.warn("DATABASE_URL not set: using an in-memory ledger, nothing will be kept")
        return InMemoryStore()
    }
    log.info("using PostgreSQL at {}", url.substringBefore('?'))
    return PostgresStore.connect(url, System.getenv("DATABASE_USER"), System.getenv("DATABASE_PASSWORD"))
}
