# Relay protocol

What a relay node has to do with the packets phones give it. How the phone hands a
packet to the relay (WiFi, wired, anything else) is up to the relay side. The app no
longer uses Bluetooth.

## The packet

A packet is the output of `PqoPay.relayPacket()`: a signed sync report, sealed with
ML-KEM-768 + X25519 to the server's key. A relay can't read it, and the server rejects
anything that has been altered, so a relay only needs to move the bytes as they are.

Packets are a few KB per bond moved. The SDK caps a report at 500 bonds, so in practice
expect up to ~100 KB.

## Uplink (relay -> server)

```
POST {server}/v1/sync
Content-Type: application/x-pqo-sealed

<packet bytes>
```

- `200`: done; the relay can delete the packet. The response body is sealed to the
  phone's key and is of no use to the relay. The `Pqo-Receipt` header is the server's
  signed receipt, which relays can carry back to the phone (see `relay-receipts.md`).
- `400` / `401`: the packet is malformed, doesn't decrypt, or isn't signed by a known
  account. Delete it, because retrying won't help.
- Anything else, or no connection: keep the packet and retry later.

The server ignores anything it has already seen, so sending the same packet twice is
harmless. That also means relays passing packets to each other don't have to worry
about duplicates.

## Splitting packets (optional)

If the phone-to-relay link or the relay-to-relay link has a small packet size, the frame
layout used for the animated QR codes (`core/.../Chunks.kt`) can be reused. All integers
are big-endian.

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | magic, always `0x51` |
| 1 | 4 | transfer id (random per packet) |
| 5 | 2 | frame index, from 0 |
| 7 | 2 | total frames |
| 9 | n | data |

To rebuild a packet, collect all frames for one transfer id and concatenate their data
in index order.
