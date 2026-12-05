# Relay receipts

Lets a phone learn at the hub, with no internet, that the server has its payment. The
server signs a small receipt for every sync packet; the gateway carries it back to the
hub; the phone fetches it from the hub and checks the server's signature itself. Relays
never need to read or trust it, only move bytes.

Phones and server already do their part. Until a hub advertises receipts, the app just
hands off as before and waits for an online sync to confirm.

## Server → gateway

Every `POST /v1/sync` response (200) has a header:

```
Pqo-Receipt: <receipt, base64url without padding, ~3.4 KB of text>
```

Decode it to bytes (~2.5 KB). On ESP32 `HTTPClient`, call
`http.collectHeaders(keys, 1)` with `"Pqo-Receipt"` before `POST`, then
`http.header("Pqo-Receipt")` after. Retrying a packet is fine: the server answers a
repeat with a fresh receipt (counted as "already known").

## Gateway → hub

Send the receipt bytes back over the link to the hub that sent the packet, using the
existing chunking (`docs/relay-protocol.md`, "Splitting packets"). About 2.5 KB is ~85
nRF24 frames of 32 bytes, or 11 ESP-NOW frames of 250 bytes.

If it can't be delivered, drop it. Nothing breaks: the phone confirms at its next online
sync instead.

## Hub → phone

1. `GET /status` adds `"receipts": true`:
   `{"hub":1,"queued":0,"receipts":true}`. Without it the app doesn't ask for receipts.
2. `GET /v1/receipt/<hash>`, where `<hash>` is 64 lowercase hex characters:
   * `200`, `Content-Type: application/octet-stream`, body = the receipt bytes unchanged;
   * `404` if the hub has none for that hash (yet).

The hub files each receipt under the 32 bytes at **offset 14** of the receipt (the packet
hash; bytes 0–13 are the version and the text `PQO-RECEIPT-1`). It doesn't need to
compute any hash itself.

Keep, say, the last 32 receipts or 24 hours, whichever is less. A phone may come back
for one later, but it only asks once and stops looking once it is online.

## What the phone does

After handing a packet over, the app stays on the hub's Wi-Fi for up to 45 s, asking for
the receipt every 2 s (gateway delivery took ~20 s in testing). It also asks for receipts
of packets from earlier visits. A receipt counts only if:

* its ML-DSA-44 signature verifies with the issuer key the wallet trusts,
* it is for this phone's account, and
* its hash matches a packet this phone handed out.

So a hub can withhold a receipt, but it can't fake one.

## Receipt layout (big-endian)

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | version, `1` |
| 1 | 13 | `PQO-RECEIPT-1` |
| 14 | 32 | packet hash: SHA3-256 of the sealed packet exactly as sent |
| 46 | 32 | account id |
| 78 | 8 | server time, seconds |
| 86 | 2 | bonds newly accepted |
| 88 | 2 | bonds already known |
| 90 | 2 | bonds rejected |
| 92 | 2 | n, double-spent bonds |
| 94 | 16·n | their bond ids |
| … | 2420 | ML-DSA-44 signature by the issuer over everything before it |
