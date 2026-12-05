# pqopay demo: 1:30

Two new people, fresh accounts, money loaded on camera, a payment made in airplane mode,
then carried to the server by the relay hardware. Phone shots in `footage/` were screen-recorded
over adb from a clean wipe; hardware shots are the `IMG_906x.MOV` clips.
`make_video.py` builds `pqopay-demo.mp4` (captions, no sound) to this timing;
the earlier 2:30 cut is `pqopay-demo-2m30.mp4`.

**People:** Sita Sharma pays (Xiaomi, account `d2ab 3815 4598`).
Hari Thapa receives (Infinix, account `3533 6115 5752`). PIN 1234 on both.

About 210 words of voice-over; read at an easy pace it fits.

| Time | Picture | Voice-over |
|---|---|---|
| 0:00 | Title card | "pqopay: money that works without a signal." |
| 0:04 | Sita signs up | "Sita sets up the app. Her phone makes its own post-quantum keys." |
| 0:13 | Adds Rs 2,500 | "She adds two and a half thousand rupees. It arrives as bonds the server has signed, good for thirty days, spendable offline." |
| 0:21 | Hari signs up | "Hari, a shopkeeper, sets up too." |
| 0:26 | Airplane mode on both | "Now both phones go offline. No data, no Wi-Fi." |
| 0:30 | QR payment, side by side | "Hari asks for five hundred. Sita scans his signed request, confirms, and her phone shows the payment as a moving code. Hari scans it back, and his phone checks every signature offline. Received. Two phones, two cameras, no network." |
| 0:56 | Hub on the bench | "Hari's payment still has to reach the server. This is our relay hub: an ESP32 with its own Wi-Fi and no internet." |
| 1:01 | Gateway with antenna | "It radios what it stores to a gateway that does have a connection." |
| 1:06 | Via relay | "Hari taps Via relay. The record is sealed with ML-KEM, so the hub only ever carries ciphertext." |
| 1:15 | Back online, "Already up to date" | "Back online, Hari syncs: already up to date. The server got it through the hub." |
| 1:24 | Closing card | "Signed with ML-DSA, sealed with ML-KEM. pqopay." |

## Notes
* Change timing or captions in `SEGMENTS` in `make_video.py` and run it again.
* Optional overlay at 1:15: the Render log line for Hari's sync
  (Logs tab, search `via ESP32`).
* The gateway caption says only that it radios on; the boards may be on the ESP-NOW
  build rather than nRF24, so it doesn't promise a range.
