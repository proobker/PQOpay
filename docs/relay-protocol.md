# Relay protocol

What a phone expects from a relay node, and what the server expects from the relay.
The relay never needs to understand the packets. They are signed sync batches, and the
server checks the signature, so a relay only has to move bytes.

## BLE (phone -> relay)

The relay advertises a GATT service, and phones scan for it by UUID.

| | UUID |
|---|---|
| Service | `6b1f0001-5a3c-4c8e-9a0e-51d0a7c1f2b4` |
| Packet characteristic (write with response) | `6b1f0002-5a3c-4c8e-9a0e-51d0a7c1f2b4` |

The phone requests an MTU of 247 and writes frames of up to `MTU - 3` bytes, one write
per frame. It waits for each write response before sending the next frame.

## Frame layout

The same layout is used for the animated QR between phones (`core/.../Chunks.kt`).
All integers are big-endian.

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | magic, always `0x51` |
| 1 | 4 | transfer id (random per packet) |
| 5 | 2 | frame index, from 0 |
| 7 | 2 | total frames |
| 9 | n | data |

To rebuild a packet, collect all frames for one transfer id and concatenate their data
in index order. Frames can repeat. A transfer that stalls (no new frame for roughly 30 s)
can be dropped, and the phone will send it again later.

Packets are a few KB per bond moved, and the SDK caps a batch at 500 bonds. In practice,
expect up to ~100 KB.

## Uplink (relay -> server)

```
POST {server}/v1/sync
Content-Type: application/octet-stream

<reassembled packet bytes>
```

- `200`: done; the relay can delete the packet.
- `400` / `401`: the packet is malformed or not signed by a known account. Delete it, because retrying won't help.
- Anything else, or no connection: keep the packet and retry later.

The server ignores anything it has already seen, so sending the same packet twice is
harmless. When a relay has no uplink and passes packets to other relays, it can
deduplicate by transfer id. That's an optimisation only; correctness doesn't depend on it.
