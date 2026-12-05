package com.pqopay.server

import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SigningKey
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import java.io.File

private val log = LoggerFactory.getLogger("pqopay")

fun main() {
    val port = System.getenv("PORT")?.toInt() ?: 8080
    val dataDir = File(System.getenv("PQO_DATA_DIR") ?: "data").apply { mkdirs() }
    val currency = System.getenv("PQO_CURRENCY") ?: "USD"
    val devPayments = System.getenv("PQO_DEV_PAYMENTS") == "1"

    val issuer = loadIssuerKey(File(dataDir, "issuer.seed"))
    val ledger = Ledger(issuer, currency)
    val gateway: PaymentGateway = if (devPayments) {
        log.warn("PQO_DEV_PAYMENTS=1: accepting fake dev_ payment tokens")
        DevPaymentGateway()
    } else {
        error("no payment gateway configured; set PQO_DEV_PAYMENTS=1 for local testing")
    }

    log.info("issuer key {}", issuer.id)
    embeddedServer(Netty, port = port) { pqoPayApi(ledger, gateway) }.start(wait = true)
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
