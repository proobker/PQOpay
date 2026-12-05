# PQOpay app ↔ relay hub

The hub speaks PQOpay's own relay protocol (`docs/relay-protocol.md` in the PQOpay repo). The hub's
`/v1/sync` takes exactly what the server's `/v1/sync` takes, so the app needs **no new format**: only
"send `relayPacket()` to the hub instead of the server".

## Flow
1. The user scans the QR sticker on the hub. Android joins Wi-Fi `PQRelay-Hub1`.
2. The app calls `wallet.relayPacket()` (null = nothing to send).
3. The app POSTs those bytes to `http://192.168.4.1/v1/sync` with `Content-Type: application/x-pqo-sealed`.
4. `202 {"queued":true,"bytes":N}` means the hub has stored it in flash. The hub forwards it over nRF24
   to the gateway, which POSTs it to the real server.
5. Nothing to clear: `relayPacket()` doesn't empty the queue, and the next online `sync()` does
   (the server ignores what it already has).

| Hub reply | Meaning |
|---|---|
| 202 | stored on the hub |
| 400 | empty body / not sent as raw bytes |
| 413 | packet > 256 KB |
| 507 | hub storage full, try another hub later |
| `GET /status` | `{"hub":1,"queued":N}` |

## Kotlin (drop into the SDK or app, same HttpURLConnection style as ServerApi.kt)
```kotlin
/** Hands the pending sync report to a PQ Relay hub. Returns true once the hub has stored it. */
suspend fun PqoPay.sendViaHub(hubUrl: String = "http://192.168.4.1"): Boolean = withContext(Dispatchers.IO) {
    val packet = relayPacket() ?: return@withContext true          // nothing to report
    val conn = URL("$hubUrl/v1/sync").openConnection() as HttpURLConnection
    try {
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 5_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Content-Type", "application/x-pqo-sealed")
        conn.setFixedLengthStreamingMode(packet.size)
        conn.outputStream.use { it.write(packet) }
        conn.responseCode == 202
    } finally {
        conn.disconnect()
    }
}
```
Wire it to a "Send via hub" button that shows `pendingSyncCount()`.

## Gotchas
- **Release builds block plain HTTP** (`cleartext=false` in `app/build.gradle.kts`). Allow only the hub with a
  `network_security_config.xml` domain entry for `192.168.4.1`. Debug builds already work.
- If the phone also has mobile data, Android may send traffic over cellular because the hub's Wi-Fi has
  no internet. In a real no-signal zone this can't happen; for indoor demos turn mobile data off, or
  bind the request to the Wi-Fi network with `ConnectivityManager.bindProcessToNetwork`.
- Gateway → server status mapping follows PQOpay's doc: 200 → hub deletes, 400/401 → hub drops it,
  anything else → hub keeps it and retries (5 s → 5 min backoff).
