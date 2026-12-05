package com.quantapay.server

import com.quantapay.core.BondChain
import com.quantapay.core.RequestAuth
import com.quantapay.core.SyncBatch
import com.quantapay.core.crypto.MlDsa
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Base64

class ApiTest {
    private fun now() = System.currentTimeMillis() / 1000

    @Test
    fun `register, load, pay offline, sync`() = testApplication {
        val ledger = Ledger(MlDsa.generate(), "USD")
        application { quantaPayApi(ledger, DevPaymentGateway()) }

        val alice = MlDsa.generate()
        val bob = MlDsa.generate()
        for (k in listOf(alice, bob)) {
            val r = client.post("/v1/accounts") {
                contentType(ContentType.Application.Json)
                setBody("""{"publicKey":"${Base64.getEncoder().encodeToString(k.publicKey)}"}""")
            }
            assertEquals(HttpStatusCode.Created, r.status)
        }

        val body = """{"amount":2500,"paymentToken":"dev_test1"}""".toByteArray()
        val loaded = client.post("/v1/load") {
            RequestAuth.headers(alice, "POST", "/v1/load", body, now()).forEach { (k, v) -> header(k, v) }
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.OK, loaded.status)
        val bonds = Json.decodeFromString<BondsResponse>(loaded.bodyAsText()).bonds
            .map { BondChain.decode(Base64.getDecoder().decode(it)) }
        assertEquals(2500, bonds.sumOf { it.amount })

        val replay = client.post("/v1/load") {
            RequestAuth.headers(alice, "POST", "/v1/load", body, now()).forEach { (k, v) -> header(k, v) }
            setBody(body)
        }
        assertEquals(HttpStatusCode.PaymentRequired, replay.status)

        val paid = bonds.map { it.transferTo(alice, bob.id, now()) }
        val synced = client.post("/v1/sync") {
            contentType(ContentType.Application.OctetStream)
            setBody(SyncBatch.create(bob, paid, now()).encode())
        }
        val result = Json.decodeFromString<SyncResponse>(synced.bodyAsText())
        assertEquals(paid.size, result.accepted)
        assertEquals(2500, ledger.heldBy(bob.id).sumOf { it.amount })
    }
}
