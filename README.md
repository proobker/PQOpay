# PQOpay

Post-quantum offline pay.

Offline payments for Android, usable as an app or embedded as an SDK.

Money is loaded online and turned into **bonds**: fixed-value notes signed by the issuer
that expire after 30 days. Bonds then move phone to phone over QR codes with no
connection needed. Each handover is signed with ML-DSA-44 (FIPS 204), so neither bonds
nor payments can be forged with a quantum computer. When a phone has no internet,
ESP32 relays placed around the area carry its updates to the server, encrypted with
ML-KEM-768 (FIPS 203) so the relays can't read them.

## Layout

| Module | |
|---|---|
| `core` | Plain Kotlin, shared by everything else: bond format, signatures, QR/relay framing |
| `server` | Ktor service that issues bonds, takes syncs and catches double spends |
| `sdk` | Android library: wallet, encrypted key storage, QR rendering, sealed server traffic |
| `app` | Small Compose wallet built on the SDK |

The relay firmware is developed separately. [docs/relay-protocol.md](docs/relay-protocol.md)
describes what it has to implement.

## How a payment works

1. The receiver enters an amount and shows a QR code containing their account id, the
   amount and the currency.
2. The payer scans it, and the wallet picks bonds that add up to exactly that amount
   (bonds can't be split offline, the same way a banknote can't). It signs each one
   over to the receiver.
3. The payer's screen cycles through an animated QR. The receiver scans until it has
   every frame, then checks every signature against the pinned issuer key.
4. Next time either phone is online, or passes a relay, it reports what moved.

## What offline can and can't guarantee

The receiver can verify offline that a bond is real, unexpired and was signed over to
them by its owner. What it can't know offline is whether the payer also signed the same
bond over to someone else. Nothing purely offline can, short of trusted hardware.
PQOpay handles this the way cheques do:

- Every account is tied to real money that was loaded, so a cheat can be traced.
- When the server sees two different handovers of the same bond, the first one to
  arrive wins and the account that signed both is frozen.
- A bond can move at most 4 times before it has to be refreshed online. That bounds
  how far a double-spent bond can travel, and it also keeps the QR payload small.

## Post-quantum coverage

| What | Protection |
|---|---|
| Bonds, handovers, sync reports, API calls | ML-DSA-44 signatures |
| Load, sync, refresh and relay packets | Sealed with ML-KEM-768 + X25519, AES-256-GCM |
| Server replies | Sealed to the account's own ML-KEM-768 + X25519 key |
| Wallet on the phone | AES-256-GCM under an Android Keystore key |
| Ids and chain links | SHA3-256 |

Encryption is hybrid: a message stays secret unless both ML-KEM and X25519 are broken.
The server's encryption key is signed by the issuer key, so pinning the issuer key in the
app is enough to trust it. This is independent of TLS, so traffic recorded today can't be
decrypted later by a quantum computer, even through an untrusted relay.

QR payments are signed but not encrypted, since they go straight from one screen to the
camera of the person being paid.

## Sizes

ML-DSA-44 public keys are 1312 bytes and signatures are 2420 bytes, so a fresh bond is
about 2.5 KB and each handover adds about 3.7 KB. A typical payment of a few bonds comes
to 10 to 30 KB, which is 15 to 45 QR frames at 700 bytes each, or a few seconds of
scanning. NFC between the two phones would be faster, and the same `Payment` bytes
would work over it.

## Running it

Requires JDK 17 and the Android SDK.

```sh
./gradlew test                                  # core + server tests
PQO_DEV_PAYMENTS=1 ./gradlew :server:run         # server on :8080, fake card payments
./gradlew :app:installDebug                     # emulator talks to 10.0.2.2:8080
./gradlew :app:installDebug -PserverUrl=http://192.168.1.20:8080   # real device
```

On first run the server writes its issuer key to `server/data/issuer.seed` and its
encryption key to `server/data/transport.seed`. Both are gitignored. Anyone holding the
issuer seed can mint money.

## Using the SDK

```kotlin
val wallet = PqoPay.get(context, PqoPayConfig(
    serverUrl = "https://pay.example.com",
    issuerPublicKey = ISSUER_KEY,   // pin this in release builds
))

wallet.setUp()                                   // once, online
wallet.load(5_000, paymentToken)                 // online: real money in, bonds out

val request = wallet.requestPayment(1_250)       // receiver: show request.toQrText()
val outgoing = wallet.pay(PaymentRequest.fromQrText(scanned))  // payer: show outgoing.frames
val amount = wallet.receive(assembledPayload)    // receiver, after scanning every frame

wallet.sync()                                    // online
wallet.relayPacket()                             // offline: sealed bytes for a relay to carry
wallet.refresh()                                 // swap old or well-travelled bonds for new ones
```

## Not done yet

- The ledger is in memory, so it needs a database before anything real goes through it.
- Only a fake payment gateway exists so far (`DevPaymentGateway`).
- There's no KYC at registration, and the cheat-recovery story above depends on it.
- Withdrawing money back out to a bank isn't implemented.
- The issuer key sits in a file. It belongs in an HSM.
- The link from phone to relay isn't decided yet. The SDK hands out sealed packets
  (`relayPacket()`), but nothing in the app sends them anywhere.
- Offline expiry checks use the phone's clock. The server re-checks hop timestamps, but
  a phone with a wrong clock can still accept a bond that has just expired.
