# PQ Relay — long-range offline transaction relay

```
 [Phone app, offline]                 no signal zone                       signal zone
   signs tx with ML-DSA ──Wi-Fi AP──► FIELD HUB (ESP32 + nRF24) ~~~nRF24 250kbps~~~► GATEWAY (ESP32 + nRF24) ──HTTPS──► Server
                          (QR sticker)  stores in flash until acked   AES-256-GCM link       forwards, returns verdict         verifies ML-DSA sig
```

## Security model (post-quantum)
| Layer | Mechanism | Why |
|---|---|---|
| Transaction authenticity + secrecy | Phone signs the sync batch with **ML-DSA-44** and seals it to the server with **ML-KEM-768 + X25519** (PQOpay SDK) | Hubs relay opaque bytes; nobody between phone and server can forge or alter a tx. This is the PQ part. |
| Radio link field ↔ gateway | AES-256-GCM, pre-shared 256-bit key per field hub | Symmetric 256-bit stays ~128-bit secure against quantum (Grover). No heavy PQ library on ESP32. |
| Replay over radio | Strictly increasing 64-bit counter (boot no. persisted in NVS), gateway stores last counter per hub | Recorded radio traffic can't be replayed. |
| Fake "delivered" acks | Ack is GCM-tagged and bound to the exact message counter | An attacker can't make the field hub delete records. |
| Gateway → server | HTTPS with pinned root CA + bearer token | Server knows the tx came through your gateway. |

Upgrade path, if needed later: ML-KEM-768 key exchange between hubs for forward secrecy (PQClean `ml-kem-768/clean` compiles for ESP32).

## Hardware (per hub)
- ESP32 DevKit (esp32dev), nRF24L01+PA+LNA with SMA antenna, nRF24 adapter board with its own 3.3 V regulator (recommended).
- Gateway: USB/5 V power + Wi-Fi with internet. Field hub: 5 V supply or battery + buck converter.

| nRF24 pin | ESP32 |
|---|---|
| VCC | **3.3 V from adapter board / separate regulator** + 10–100 µF cap at the module |
| GND | GND |
| CE | GPIO 4 |
| CSN | GPIO 5 |
| SCK | GPIO 18 |
| MOSI | GPIO 23 |
| MISO | GPIO 19 |
| IRQ | not connected |

The PA+LNA module draws ~115 mA bursts. Powering it from the ESP32 3V3 pin alone is the #1 cause of "works on bench, fails at range". Put both modules side by side only at `RF24_PA_LOW` (in `include/radio.h`), because MAX saturates the receiver.

**Range:** about 1 km line-of-sight at 250 kbps with antennas raised and clear of metal; much less through walls or trees. Beyond that, add another field hub as a repeater or move to LoRa (SX1276, 5–10 km). The protocol here is radio-agnostic except for the 32-byte frame size.

## Setup
1. `copy include\secrets.example.h include\secrets.h`, then fill in Wi-Fi details, the server URL, the token and the server root CA.
2. Generate the link key (same value in both hubs' `LINK_KEY_HUB1`):
   `python -c "import secrets;print(', '.join(f'0x{b:02x}' for b in secrets.token_bytes(32)))"`
3. Flash: `pio run -e field -t upload` on hub 1, `pio run -e gateway -t upload` on hub 2. `pio device monitor` shows logs.
4. Protocol self-test on any board: `pio test -e field`.
5. Print the field hub's QR sticker with the standard Wi-Fi QR text: `WIFI:T:WPA;S:PQRelay-Hub1;P:<FIELD_AP_PASS>;;`

## API for the app team (field hub)
The hub speaks PQOpay's relay protocol: `POST http://192.168.4.1/v1/sync`, `Content-Type: application/x-pqo-sealed`,
raw body = `PqoPay.relayPacket()`. Reply `202` = stored on the hub. Packets up to 256 KB are sent to the gateway in
~6.8 KB encrypted segments. Kotlin snippet and gotchas: [docs/APP_INTEGRATION.md](docs/APP_INTEGRATION.md).

## Server contract (gateway → PQOpay server)
`POST {server}/v1/sync` with the exact packet bytes. `200` → field hub deletes it; `400`/`401` → dropped (can never
succeed); anything else → kept and retried. The PQOpay server ignores duplicates, so resends are harmless.
`http://` is fine because the packet is sealed with ML-KEM-768 + X25519 and signed with ML-DSA-44 by the phone.

## Layout
- `lib/relay/`: envelope encryption, fragmentation/reassembly, acks (shared by both hubs and the tests)
- `src/field/`: field hub firmware
- `src/gateway/`: gateway firmware
- `include/`: pins, radio settings, secrets template
- `test/test_relay/`: on-device unit tests
