// Copy to secrets.h (git-ignored) and fill in. Never commit secrets.h.
#pragma once

// 32-byte link key per field hub, shared with the gateway.
// Generate: python -c "import secrets;print(', '.join(f'0x{b:02x}' for b in secrets.token_bytes(32)))"
#define LINK_KEY_HUB1 {0x00 /* , ... 32 bytes */}

// ---- field hub ----
#define FIELD_HUB_ID 1
#define FIELD_LINK_KEY LINK_KEY_HUB1
#define FIELD_AP_SSID "PQRelay-Hub1"
#define FIELD_AP_PASS "change-me-min-8-chars"  // WPA2; printed in the hub's QR sticker

// ---- gateway ----
#define GW_WIFI_SSID "your-wifi"
#define GW_WIFI_PASS "your-wifi-password"
// PQOpay server (Ktor, port 8080). http:// is fine: packets are sealed with ML-KEM end to end.
#define GW_SERVER_URL "http://SERVER_IP:8080/v1/sync"
// Root CA of your server's TLS cert (PEM). Without it the gateway refuses to send.
#define GW_SERVER_ROOT_CA \
  "-----BEGIN CERTIFICATE-----\n" \
  "...\n" \
  "-----END CERTIFICATE-----\n"

// Gateway key table: one row per field hub it serves.
#define GW_HUB_KEYS {{1, LINK_KEY_HUB1}}
