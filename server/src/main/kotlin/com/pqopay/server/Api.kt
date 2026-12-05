package com.pqopay.server

import com.pqopay.core.AccountKeys
import com.pqopay.core.BondChain
import com.pqopay.core.Bytes
import com.pqopay.core.MalformedDataException
import com.pqopay.core.RequestAuth
import com.pqopay.core.Sealed
import com.pqopay.core.SyncBatch
import com.pqopay.core.TransportKey
import com.pqopay.core.crypto.DecryptionException
import com.pqopay.core.crypto.KemKey
import com.pqopay.core.crypto.MlDsa
import com.pqopay.core.crypto.SealedBox
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64
import kotlin.math.abs

@Serializable
data class IssuerResponse(
    val publicKey: String,
    val transportKey: String,
    val transportKeySignature: String,
    val currency: String,
    val maxHops: Int,
)

@Serializable
data class RegisterRequest(val publicKey: String, val kemPublicKey: String, val proof: String)

@Serializable
data class RegisterResponse(val accountId: String)

@Serializable
data class LoadRequest(val amount: Long, val paymentToken: String)

@Serializable
data class BondsResponse(val bonds: List<String>)

/** [retired] lists the bond ids (hex) that were cashed in; the wallet drops only those. */
@Serializable
data class RefreshResponse(val bonds: List<String>, val retired: List<String>)

@Serializable
data class SyncResponse(
    val accepted: Int,
    val alreadyKnown: Int,
    val rejected: List<String>,
    val doubleSpends: List<String>,
)

@Serializable
data class ErrorResponse(val error: String)

class ApiException(val status: HttpStatusCode, message: String) : Exception(message)

private val b64 = Base64.getEncoder()
private val b64d = Base64.getDecoder()
private val json = Json { ignoreUnknownKeys = true }
private val sealedType = ContentType.parse(Sealed.CONTENT_TYPE)

/**
 * Everything except /v1/issuer and registration (which only carry public keys) is sealed
 * both ways: requests to the server's transport key, responses to the account's own key.
 * That keeps amounts, payment tokens and who-paid-whom unreadable to relays, networks and
 * anyone recording traffic for a future quantum computer, with or without TLS in front.
 */
fun Application.pqoPayApi(ledger: Ledger, transport: KemKey, gateway: PaymentGateway) {
    val transportPublic = transport.publicKey
    val transportSignature = ledger.signTransportKey(transportPublic)

    install(ContentNegotiation) { json(json) }
    install(StatusPages) {
        exception<ApiException> { call, e -> call.respond(e.status, ErrorResponse(e.message ?: "")) }
        exception<MalformedDataException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(e.message ?: "malformed")) }
        exception<DecryptionException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ErrorResponse("could not decrypt request")) }
        exception<PaymentFailedException> { call, e -> call.respond(HttpStatusCode.PaymentRequired, ErrorResponse(e.message ?: "payment failed")) }
        exception<IllegalStateException> { call, e -> call.respond(HttpStatusCode.Forbidden, ErrorResponse(e.message ?: "refused")) }
    }

    routing {
        get("/v1/issuer") {
            call.respond(
                IssuerResponse(
                    publicKey = b64.encodeToString(ledger.issuerPublicKey),
                    transportKey = b64.encodeToString(transportPublic),
                    transportKeySignature = b64.encodeToString(transportSignature),
                    currency = ledger.currency,
                    maxHops = BondChain.MAX_HOPS,
                ),
            )
        }

        post("/v1/accounts") {
            val req = call.receive<RegisterRequest>()
            val key = b64d.decode(req.publicKey)
            val kem = b64d.decode(req.kemPublicKey)
            if (key.size != MlDsa.PUBLIC_KEY_SIZE || kem.size != KemKey.PUBLIC_KEY_SIZE) {
                throw ApiException(HttpStatusCode.BadRequest, "bad public key")
            }
            if (!AccountKeys.verify(key, kem, b64d.decode(req.proof))) {
                throw ApiException(HttpStatusCode.BadRequest, "encryption key is not signed by the account key")
            }
            call.respond(HttpStatusCode.Created, RegisterResponse(ledger.register(key, kem).id.toHex()))
        }

        // Real money in, fresh bonds out. The header signature covers the sealed body.
        post("/v1/load") {
            val sealed = call.receive<ByteArray>()
            val account = call.authenticate(ledger, sealed)
            val req = json.decodeFromString<LoadRequest>(transport.open(sealed, Sealed.LOAD_REQUEST).decodeToString())
            if (req.amount <= 0 || req.amount > MAX_LOAD) throw ApiException(HttpStatusCode.BadRequest, "amount out of range")
            if (account.frozen) throw ApiException(HttpStatusCode.Forbidden, "account is frozen")
            val ref = gateway.capture(req.paymentToken, req.amount, ledger.currency)
            call.respondSealed(account, BondsResponse(ledger.load(account.id, req.amount, ref).map { b64.encodeToString(it.encode()) }))
        }

        // A sealed SyncBatch. Phones post here directly and relays post here on their
        // behalf; the batch signature inside is what authenticates it either way.
        post("/v1/sync") {
            val packet = call.receive<ByteArray>()
            val (batch, account) = openBatch(ledger, transport, packet, Sealed.SYNC_REQUEST)
            val result = ingestAll(ledger, batch)
            // For relayed packets: the gateway copies this header back to the hub, and the
            // phone checks the issuer signature before trusting it.
            val receipt = ledger.signReceipt(
                packet, account.id, result.accepted, result.alreadyKnown, result.rejected.size,
                result.doubleSpends.map(Bytes::fromHex),
            )
            call.response.headers.append(RECEIPT_HEADER, b64url.encodeToString(receipt.encode()))
            syncLog.info(
                "sync {} via {}: {} bond(s), {} new, {} known, {} rejected, {} double spent (signed {}s ago)",
                account.id.toHex().take(8), call.request.headers["User-Agent"]?.take(40) ?: "?",
                batch.chains.size, result.accepted, result.alreadyKnown, result.rejected.size, result.doubleSpends.size,
                now() - batch.createdAt,
            )
            call.respondSealed(account, result)
        }

        // Sync, then swap everything the account holds for fresh bonds. Used for expiring
        // bonds and for ones that have hit the hop limit.
        post("/v1/refresh") {
            val (batch, account) = call.receiveBatch(ledger, transport, Sealed.REFRESH_REQUEST)
            if (abs(batch.createdAt - now()) > RequestAuth.MAX_CLOCK_SKEW_SECONDS) {
                throw ApiException(HttpStatusCode.Unauthorized, "stale request")
            }
            ingestAll(ledger, batch)
            val r = ledger.refresh(account.id)
            call.respondSealed(account, RefreshResponse(r.fresh.map { b64.encodeToString(it.encode()) }, r.retired.map { it.toHex() }))
        }
    }
}

/** Response header on /v1/sync carrying the [com.pqopay.core.SyncReceipt], base64url without padding. */
const val RECEIPT_HEADER = "Pqo-Receipt"
private val b64url = java.util.Base64.getUrlEncoder().withoutPadding()

private val syncLog = org.slf4j.LoggerFactory.getLogger("pqopay.sync")

/** Rs 1,00,000 per load. */
private const val MAX_LOAD = 10_000_000L

private fun now() = System.currentTimeMillis() / 1000

private fun ingestAll(ledger: Ledger, batch: SyncBatch): SyncResponse {
    var accepted = 0
    var known = 0
    val rejected = ArrayList<String>()
    val conflicts = ArrayList<String>()
    for (chain in batch.chains) {
        when (val r = ledger.ingest(chain)) {
            IngestResult.Accepted -> accepted++
            IngestResult.AlreadyKnown -> known++
            is IngestResult.Rejected -> rejected += "${chain.id}: ${r.reason}"
            is IngestResult.Conflict -> conflicts += chain.id.toHex()
        }
    }
    return SyncResponse(accepted, known, rejected, conflicts)
}

private suspend inline fun <reified T> RoutingCall.respondSealed(account: Account, body: T) {
    val plain = json.encodeToString(body).toByteArray()
    respondBytes(SealedBox.seal(account.kemPublicKey, plain, Sealed.RESPONSE), sealedType)
}

private suspend fun RoutingCall.receiveBatch(ledger: Ledger, transport: KemKey, context: String) =
    openBatch(ledger, transport, receive<ByteArray>(), context)

private fun openBatch(ledger: Ledger, transport: KemKey, sealed: ByteArray, context: String): Pair<SyncBatch, Account> {
    val batch = SyncBatch.decode(transport.open(sealed, context))
    if (!batch.verifySignature()) throw ApiException(HttpStatusCode.Unauthorized, "bad batch signature")
    val account = ledger.account(batch.account) ?: throw ApiException(HttpStatusCode.Unauthorized, "unknown account")
    return batch to account
}

private fun RoutingCall.authenticate(ledger: Ledger, body: ByteArray): Account {
    fun header(name: String) = request.headers[name] ?: throw ApiException(HttpStatusCode.Unauthorized, "missing $name")

    val id = runCatching { Bytes.fromHex(header(RequestAuth.HEADER_ACCOUNT)) }.getOrNull()
        ?: throw ApiException(HttpStatusCode.Unauthorized, "bad account id")
    val time = header(RequestAuth.HEADER_TIME).toLongOrNull()
        ?: throw ApiException(HttpStatusCode.Unauthorized, "bad timestamp")
    if (abs(time - now()) > RequestAuth.MAX_CLOCK_SKEW_SECONDS) throw ApiException(HttpStatusCode.Unauthorized, "stale request")

    val account = ledger.account(id) ?: throw ApiException(HttpStatusCode.Unauthorized, "unknown account")
    val ok = RequestAuth.verify(account.publicKey, request.httpMethod.value, request.path(), time, body, header(RequestAuth.HEADER_SIGNATURE))
    if (!ok) throw ApiException(HttpStatusCode.Unauthorized, "bad signature")
    return account
}
