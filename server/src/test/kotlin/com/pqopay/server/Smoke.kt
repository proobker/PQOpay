package com.pqopay.server

import com.pqopay.core.AccountKeys
import com.pqopay.core.BondChain
import com.pqopay.core.RequestAuth
import com.pqopay.core.Sealed
import com.pqopay.core.SyncBatch
import com.pqopay.core.SyncReceipt
import com.pqopay.core.TransportKey
import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SealedBox
import com.pqopay.core.crypto.SigningKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64
import kotlin.system.exitProcess

/**
 * End-to-end check against a running server, speaking the same protocol as the SDK:
 *   ./gradlew :server:smoke -PserverUrl=https://pqopay.onrender.com
 * Creates throwaway accounts, loads fake dev_ money, and leaves one of them frozen
 * (the double-spend check), so only run it against a server with dev payments on.
 */
fun main(args: Array<String>) {
    val base = (args.firstOrNull() ?: "http://127.0.0.1:8080").trimEnd('/')
    val smoke = Smoke(base)
    val ok = runCatching { smoke.run() }.onFailure { println("FAILED: ${it.message}") }.isSuccess
    exitProcess(if (ok) 0 else 1)
}

private class Smoke(private val base: String) {
    private val json = Json { ignoreUnknownKeys = true }
    private val b64 = Base64.getEncoder()
    private val b64d = Base64.getDecoder()
    private fun now() = System.currentTimeMillis() / 1000

    private class Wallet(val key: SigningKey = MlDsa.generate(), val kem: KemKey = KemKey.generate())

    private lateinit var transportKey: ByteArray
    private var lastReceipt: String? = null
    private var lastPacket: ByteArray? = null

    fun run() {
        val issuer = json.decodeFromString<IssuerResponse>(http("GET", "/v1/issuer").second.decodeToString())
        transportKey = b64d.decode(issuer.transportKey)
        check(TransportKey.verify(b64d.decode(issuer.publicKey), transportKey, b64d.decode(issuer.transportKeySignature))) {
            "transport key is not signed by the issuer"
        }
        step("issuer: ${issuer.currency}, transport key signed by the issuer (ML-DSA-44)")

        val alice = Wallet().also(::register)
        val bob = Wallet().also(::register)
        val carol = Wallet().also(::register)
        step("registered 3 accounts")

        val token = "dev_smoke_${System.nanoTime()}"
        val bonds = load(alice, 30_000, token)
        check(bonds.sumOf { it.amount } == 30_000L) { "load minted ${bonds.sumOf { it.amount }} paisa, expected 30000" }
        step("alice loaded Rs 300 over an ML-KEM sealed request: ${bonds.size} bonds ${bonds.map { it.amount / 100 }}")

        val (again, againHeaders) = sealedLoad(alice, 100, token)
        val (status, _) = http("POST", "/v1/load", again, againHeaders)
        check(status == 402 || status == 409 || status == 400) { "reusing a payment token gave HTTP $status" }
        step("reusing the same payment token is refused (HTTP $status)")

        val bond = bonds.first()
        val toBob = bond.transferTo(alice.key, bob.key.id, now())
        toBob.verify(b64d.decode(issuer.publicKey), now())
        step("alice paid bob Rs ${bond.amount / 100} offline (hop signed by alice)")

        val synced = sync(bob, listOf(toBob))
        check(synced.accepted == 1) { "bob's sync accepted ${synced.accepted}, expected 1" }
        step("bob synced through the relay path: accepted ${synced.accepted}")

        val receipt = SyncReceipt.decode(Base64.getUrlDecoder().decode(checkNotNull(lastReceipt) { "no Pqo-Receipt header (server not redeployed?)" }))
        check(receipt.verify(b64d.decode(issuer.publicKey))) { "receipt signature doesn't verify" }
        check(receipt.packetHash == SyncReceipt.packetHash(lastPacket!!) && receipt.account == bob.key.id) { "receipt is for another packet" }
        step("signed receipt for relays: issuer signature ok, matches bob's packet, ${receipt.accepted} accepted")

        val toCarol = bond.transferTo(alice.key, carol.key.id, now())
        val cheat = sync(carol, listOf(toCarol))
        check(cheat.doubleSpends.isNotEmpty()) { "double spend was not detected" }
        step("alice spending the same bond again is caught as a double spend")

        val refreshed = refresh(bob)
        check(refreshed.bonds.size >= 1 && refreshed.retired.size == 1) { "bob's refresh returned ${refreshed.bonds.size} bonds, ${refreshed.retired.size} retired" }
        val fresh = refreshed.bonds.map { BondChain.decode(b64d.decode(it)) }
        check(fresh.sumOf { it.amount } == bond.amount && fresh.all { it.owner == bob.key.id }) { "refreshed bonds don't match" }
        step("bob swapped his bond for fresh ones worth Rs ${fresh.sumOf { it.amount } / 100}")

        println("\nALL GOOD: $base")
    }

    private fun step(text: String) = println("  ok  $text")

    private fun register(w: Wallet) {
        val body = json.encodeToString(
            RegisterRequest(
                b64.encodeToString(w.key.publicKey),
                b64.encodeToString(w.kem.publicKey),
                b64.encodeToString(AccountKeys.proof(w.key, w.kem.publicKey)),
            ),
        )
        expect200("register", http("POST", "/v1/accounts", body.toByteArray(), mapOf("Content-Type" to "application/json")))
    }

    private fun sealedLoad(w: Wallet, amount: Long, token: String): Pair<ByteArray, Map<String, String>> {
        val sealed = SealedBox.seal(transportKey, json.encodeToString(LoadRequest(amount, token)).toByteArray(), Sealed.LOAD_REQUEST)
        return sealed to RequestAuth.headers(w.key, "POST", "/v1/load", sealed, now()) + ("Content-Type" to Sealed.CONTENT_TYPE)
    }

    private fun load(w: Wallet, amount: Long, token: String): List<BondChain> {
        val (body, headers) = sealedLoad(w, amount, token)
        val reply = open(w, expect200("load", http("POST", "/v1/load", body, headers)))
        return json.decodeFromString<BondsResponse>(reply).bonds.map { BondChain.decode(b64d.decode(it)) }
    }

    private fun batch(w: Wallet, chains: List<BondChain>, context: String) =
        SealedBox.seal(transportKey, SyncBatch.create(w.key, chains, now()).encode(), context)

    private fun sync(w: Wallet, chains: List<BondChain>): SyncResponse {
        val packet = batch(w, chains, Sealed.SYNC_REQUEST)
        lastPacket = packet
        val reply = http("POST", "/v1/sync", packet, mapOf("Content-Type" to Sealed.CONTENT_TYPE))
        return json.decodeFromString(open(w, expect200("sync", reply)))
    }

    private fun refresh(w: Wallet): RefreshResponse {
        val reply = http("POST", "/v1/refresh", batch(w, emptyList(), Sealed.REFRESH_REQUEST), mapOf("Content-Type" to Sealed.CONTENT_TYPE))
        return json.decodeFromString(open(w, expect200("refresh", reply)))
    }

    private fun open(w: Wallet, sealed: ByteArray) = w.kem.open(sealed, Sealed.RESPONSE).decodeToString()

    private fun expect200(what: String, reply: Pair<Int, ByteArray>): ByteArray {
        check(reply.first in 200..299) { "$what: HTTP ${reply.first} ${reply.second.decodeToString().take(200)}" }
        return reply.second
    }

    private fun http(method: String, path: String, body: ByteArray? = null, headers: Map<String, String> = emptyMap()): Pair<Int, ByteArray> {
        val conn = URI(base + path).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 90_000 // a sleeping free instance takes ~50 s to wake
        conn.readTimeout = 90_000
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (body != null) {
            conn.doOutput = true
            conn.outputStream.use { it.write(body) }
        }
        val status = conn.responseCode
        lastReceipt = conn.getHeaderField(RECEIPT_HEADER)
        val bytes = (if (status in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return status to bytes
    }
}
