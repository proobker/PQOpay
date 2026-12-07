# PQOpay Privacy Policy

Last updated: 7 December 2026

PQOpay is a demo wallet for passing digital money between two phones with QR codes. This policy explains what the app keeps, what it sends, and to whom.

## What stays on your phone

- **Profile:** the name and phone number you enter, and your 4-digit PIN. The app stores only a salted hash of the PIN, never the PIN itself. None of this leaves the phone.
- **Wallet keys:** the keys that sign your payments. They are made on the phone and stored encrypted by Android's keystore. They are never sent anywhere.
- **Balance and payment history:** the money tokens ("bonds") you hold and the ones you have paid out.

## What leaves your phone

- **To the person you pay:** when you pay, your phone shows QR codes holding the bonds, signed over to the receiver. When you receive, your phone shows a QR code with your wallet ID and the amount requested. Only the phone that scans the codes gets them.
- **To the PQOpay server (online version only):** your wallet's public keys, the bonds you load, sync or swap, and the payment token used to add money. The server checks that no bond is spent twice. It never receives your name, phone number or PIN. Traffic is encrypted.
- **Through a relay hub (online version only):** if you have no internet, the app can join a PQOpay field hub over WiFi and hand it the same encrypted sync data, which the hub forwards to the server unread.

The **offline demo version** has no server: adding money creates demo money on the phone itself, and nothing is sent anywhere except the QR codes you show to another phone.

## Permissions

- **Camera:** to scan payment QR codes. Images are processed on the phone, then thrown away; none are saved or sent.
- **Internet and network state:** to reach the PQOpay server and to tell whether you are online (online version).
- **WiFi state:** to join a PQOpay relay hub when there is no internet (online version).

## What PQOpay does not do

- No ads, no analytics, no tracking, and no third-party SDKs that collect data.
- No sale or sharing of data with anyone.
- No real money: PQOpay is a demo, and the money in it has no value.

## Keeping and deleting data

Everything on the phone is deleted when you uninstall the app or clear its data. The online version's server keeps bond records (amounts, times and key fingerprints, with no names) to stop double spending. To have the records tied to your wallet deleted, open an issue at the link below.

## Children

PQOpay is not aimed at children under 13.

## Changes and contact

Changes to this policy are published at this address. For questions or deletion requests, open an issue at https://github.com/proobker/PQOpay/issues.
