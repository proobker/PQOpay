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
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class ApiTest {
    private val b64 = Base64.getEncoder()
    private fun now() = System.currentTimeMillis() / 1000

    private class Wallet {
        val sign = MlDsa.generate()
        val kem = KemKey.generate()
    }

    private suspend fun HttpClient.register(w: Wallet) {
        val body = """{"publicKey":"${b64.encodeToString(w.sign.publicKey)}",""" +
            """"kemPublicKey":"${b64.encodeToString(w.kem.publicKey)}",""" +
            """"proof":"${b64.encodeToString(AccountKeys.proof(w.sign, w.kem.publicKey))}"}"""
        val r = post("/v1/accounts") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Created, r.status)
    }

    @Test
    fun `register, load, pay offline, sync - all sealed`() = testApplication {
        val issuer = MlDsa.generate()
        val transport = KemKey.generate()
        val ledger = Ledger(issuer, "USD", InMemoryStore())
        application { pqoPayApi(ledger, transport, DevPaymentGateway()) }

        val info = Json.decodeFromString<IssuerResponse>(client.get("/v1/issuer").bodyAsText())
        val serverKey = Base64.getDecoder().decode(info.transportKey)
        assertTrue(TransportKey.verify(issuer.publicKey, serverKey, Base64.getDecoder().decode(info.transportKeySignature)))

        val alice = Wallet()
        val bob = Wallet()
        client.register(alice)
        client.register(bob)

        val plain = """{"amount":2500,"paymentToken":"dev_test1"}""".toByteArray()
        val sealed = SealedBox.seal(serverKey, plain, Sealed.LOAD_REQUEST)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("dev_test1"))

        val loaded = client.post("/v1/load") {
            RequestAuth.headers(alice.sign, "POST", "/v1/load", sealed, now()).forEach { (k, v) -> header(k, v) }
            setBody(sealed)
        }
        assertEquals(HttpStatusCode.OK, loaded.status)
        val reply = alice.kem.open(loaded.bodyAsBytes(), Sealed.RESPONSE).decodeToString()
        val bonds = Json.decodeFromString<BondsResponse>(reply).bonds.map { BondChain.decode(Base64.getDecoder().decode(it)) }
        assertEquals(2500, bonds.sumOf { it.amount })

        val paid = bonds.map { it.transferTo(alice.sign, bob.sign.id, now()) }
        val batch = SealedBox.seal(serverKey, SyncBatch.create(bob.sign, paid, now()).encode(), Sealed.SYNC_REQUEST)
        val synced = client.post("/v1/sync") { setBody(batch) }
        val result = Json.decodeFromString<SyncResponse>(bob.kem.open(synced.bodyAsBytes(), Sealed.RESPONSE).decodeToString())
        assertEquals(paid.size, result.accepted)
        assertEquals(2500, ledger.heldBy(bob.sign.id).sumOf { it.amount })

        // The signed receipt a relay carries back: tied to these exact bytes and to bob.
        val receipt = SyncReceipt.decode(Base64.getUrlDecoder().decode(synced.headers[RECEIPT_HEADER]!!))
        assertTrue(receipt.verify(issuer.publicKey))
        assertEquals(SyncReceipt.packetHash(batch), receipt.packetHash)
        assertEquals(bob.sign.id, receipt.account)
        assertEquals(paid.size, receipt.accepted)

        // Sending the same packet again (a relay retrying) is harmless and still answered.
        val again = client.post("/v1/sync") { setBody(batch) }
        val second = SyncReceipt.decode(Base64.getUrlDecoder().decode(again.headers[RECEIPT_HEADER]!!))
        assertEquals(0, second.accepted)
        assertEquals(paid.size, second.alreadyKnown)
    }

    @Test
    fun `unsealed or mislabelled bodies are refused`() = testApplication {
        val ledger = Ledger(MlDsa.generate(), "USD", InMemoryStore())
        val transport = KemKey.generate()
        application { pqoPayApi(ledger, transport, DevPaymentGateway()) }
        val bob = Wallet()
        client.register(bob)

        val raw = SyncBatch.create(bob.sign, emptyList(), now()).encode()
        assertEquals(HttpStatusCode.BadRequest, client.post("/v1/sync") { setBody(raw) }.status)

        val asRefresh = SealedBox.seal(transport.publicKey, raw, Sealed.REFRESH_REQUEST)
        assertEquals(HttpStatusCode.BadRequest, client.post("/v1/sync") { setBody(asRefresh) }.status)
    }

    @Test
    fun `registration needs the encryption key signed by the account key`() = testApplication {
        application { pqoPayApi(Ledger(MlDsa.generate(), "USD", InMemoryStore()), KemKey.generate(), DevPaymentGateway()) }
        val w = Wallet()
        val other = KemKey.generate()
        val r = client.post("/v1/accounts") {
            contentType(ContentType.Application.Json)
            setBody(
                """{"publicKey":"${b64.encodeToString(w.sign.publicKey)}",""" +
                    """"kemPublicKey":"${b64.encodeToString(other.publicKey)}",""" +
                    """"proof":"${b64.encodeToString(AccountKeys.proof(w.sign, w.kem.publicKey))}"}""",
            )
        }
        assertEquals(HttpStatusCode.BadRequest, r.status)
    }
}
