package com.pqopay.server

import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.Sha3
import com.pqopay.core.crypto.SigningKey
import com.pqopay.core.hexToBytes
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URI
import java.net.URLDecoder

private val log = LoggerFactory.getLogger("pqopay")

fun main() = runServer(openStore())

/** Starts the API on PORT (default 8080) over [store]. Blocks until shutdown. */
fun runServer(store: LedgerStore) {
    val port = System.getenv("PORT")?.toInt() ?: 8080
    val dataDir = File(System.getenv("PQO_DATA_DIR") ?: "data")
    val currency = System.getenv("PQO_CURRENCY") ?: "NPR"
    val devPayments = System.getenv("PQO_DEV_PAYMENTS") == "1"

    val issuer = SigningKey(seed("PQO_ISSUER_SEED", File(dataDir, "issuer.seed"), MlDsa.SEED_SIZE) { MlDsa.generate().seedBytes() })
    val transport = KemKey(seed("PQO_TRANSPORT_SEED", File(dataDir, "transport.seed"), KemKey.SEED_SIZE) { KemKey.generate().seedBytes() })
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
 * A key seed, from the environment variable [env] if set, otherwise from [file],
 * generating and saving one on first run. The variable is either the seed in hex or any
 * long random secret (such as one a host generates), which the seed is derived from.
 *
 * Hosts without a persistent disk must use the environment variable: a new issuer key on
 * every restart would make every bond already issued worthless. In production the issuer
 * seed belongs in an HSM or KMS, since anyone holding it can mint money.
 */
private fun seed(env: String, file: File, size: Int, generate: () -> ByteArray): ByteArray {
    System.getenv(env)?.trim()?.takeIf { it.isNotEmpty() }?.let { return seedFromSecret(env, it, size) }
    if (file.exists()) return file.readBytes()
    file.parentFile?.mkdirs()
    return generate().also {
        file.writeBytes(it)
        log.warn("generated a new key seed at {}; set {} to keep it across hosts", file.absolutePath, env)
    }
}

internal fun seedFromSecret(name: String, secret: String, size: Int): ByteArray {
    if (secret.length == size * 2 && secret.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
        return secret.lowercase().hexToBytes()
    }
    require(secret.length >= 32) { "$name is too short to derive a key from" }
    val out = ByteArray(size)
    var filled = 0
    var counter = 0
    while (filled < size) {
        val block = Sha3.digest("PQO-SEED-1|$name".toByteArray(), byteArrayOf(counter++.toByte()), secret.toByteArray())
        val n = minOf(block.size, size - filled)
        block.copyInto(out, filled, 0, n)
        filled += n
    }
    return out
}

/**
 * PostgreSQL when DATABASE_URL is set, otherwise an in-memory store that forgets
 * everything on restart. Accepts both jdbc:postgresql://host/db and the
 * postgres://user:pass@host/db form that Render, Heroku and friends hand out.
 */
private fun openStore(): LedgerStore {
    val url = System.getenv("DATABASE_URL")
    if (url.isNullOrBlank()) {
        log.warn("DATABASE_URL not set: using an in-memory ledger, nothing will be kept")
        return InMemoryStore()
    }
    val db = parseDatabaseUrl(url, System.getenv("DATABASE_USER"), System.getenv("DATABASE_PASSWORD"))
    log.info("using PostgreSQL at {}", db.jdbcUrl.substringBefore('?'))
    return PostgresStore.connect(db.jdbcUrl, db.user, db.password)
}

internal data class DatabaseUrl(val jdbcUrl: String, val user: String?, val password: String?)

internal fun parseDatabaseUrl(url: String, user: String?, password: String?): DatabaseUrl {
    if (url.startsWith("jdbc:")) return DatabaseUrl(url, user, password)
    val uri = URI(url)
    require(uri.scheme == "postgres" || uri.scheme == "postgresql") { "unsupported DATABASE_URL scheme ${uri.scheme}" }
    val info = uri.rawUserInfo?.split(":", limit = 2).orEmpty().map { URLDecoder.decode(it, Charsets.UTF_8) }
    val port = if (uri.port == -1) "" else ":${uri.port}"
    val query = uri.rawQuery?.let { "?$it" } ?: ""
    return DatabaseUrl(
        jdbcUrl = "jdbc:postgresql://${uri.host}$port${uri.rawPath}$query",
        user = user ?: info.getOrNull(0),
        password = password ?: info.getOrNull(1),
    )
}
