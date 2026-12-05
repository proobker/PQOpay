package com.quantapay.server

import com.quantapay.core.BondChain
import com.quantapay.core.Bytes
import com.quantapay.core.MalformedDataException
import com.quantapay.core.RequestAuth
import com.quantapay.core.SyncBatch
import com.quantapay.core.crypto.MlDsa
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.routing.RoutingCall
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64
import kotlin.math.abs

@Serializable
data class IssuerResponse(val publicKey: String, val currency: String, val maxHops: Int)

@Serializable
data class RegisterRequest(val publicKey: String)

@Serializable
data class RegisterResponse(val accountId: String)

@Serializable
data class LoadRequest(val amount: Long, val paymentToken: String)

@Serializable
data class BondsResponse(val bonds: List<String>)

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

fun Application.quantaPayApi(ledger: Ledger, gateway: PaymentGateway) {
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true })
    }
    install(StatusPages) {
        exception<ApiException> { call, e -> call.respond(e.status, ErrorResponse(e.message ?: "")) }
        exception<MalformedDataException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(e.message ?: "malformed")) }
        exception<PaymentFailedException> { call, e -> call.respond(HttpStatusCode.PaymentRequired, ErrorResponse(e.message ?: "payment failed")) }
        exception<IllegalStateException> { call, e -> call.respond(HttpStatusCode.Forbidden, ErrorResponse(e.message ?: "refused")) }
    }

    routing {
        get("/v1/issuer") {
            call.respond(IssuerResponse(b64.encodeToString(ledger.issuerPublicKey), ledger.currency, BondChain.MAX_HOPS))
        }

        post("/v1/accounts") {
            val key = b64d.decode(call.receive<RegisterRequest>().publicKey)
            if (key.size != MlDsa.PUBLIC_KEY_SIZE) throw ApiException(HttpStatusCode.BadRequest, "bad public key")
            call.respond(HttpStatusCode.Created, RegisterResponse(ledger.register(key).id.toHex()))
        }

        // Real money in, fresh bonds out.
        post("/v1/load") {
            val body = call.receive<ByteArray>()
            val account = call.authenticate(ledger, body)
            val req = Json.decodeFromString<LoadRequest>(body.decodeToString())
            if (req.amount <= 0 || req.amount > MAX_LOAD) throw ApiException(HttpStatusCode.BadRequest, "amount out of range")
            if (account.frozen) throw ApiException(HttpStatusCode.Forbidden, "account is frozen")
            gateway.capture(req.paymentToken, req.amount, ledger.currency)
            call.respond(BondsResponse(ledger.mint(account, req.amount).map { b64.encodeToString(it.encode()) }))
        }

        // Body is a raw SyncBatch. Phones post here directly, and relays post here on
        // their behalf; the batch signature is what authenticates it either way.
        post("/v1/sync") {
            val (batch, _) = call.receiveBatch(ledger)
            call.respond(ingestAll(ledger, batch))
        }

        // Sync, then swap everything the account holds for fresh bonds. Used for expiring
        // bonds and for ones that have hit the hop limit.
        post("/v1/refresh") {
            val (batch, account) = call.receiveBatch(ledger)
            if (abs(batch.createdAt - now()) > RequestAuth.MAX_CLOCK_SKEW_SECONDS) {
                throw ApiException(HttpStatusCode.Unauthorized, "stale request")
            }
            ingestAll(ledger, batch)
            call.respond(BondsResponse(ledger.refresh(account).map { b64.encodeToString(it.encode()) }))
        }
    }
}

private const val MAX_LOAD = 1_000_000L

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

private suspend fun RoutingCall.receiveBatch(ledger: Ledger): Pair<SyncBatch, Account> {
    val batch = SyncBatch.decode(receive<ByteArray>())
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
