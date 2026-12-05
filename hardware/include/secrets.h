// Copy to secrets.h (git-ignored) and fill in. Never commit secrets.h.
#pragma once

// 32-byte link key per field hub, shared with the gateway.
// Generate: python -c "import secrets;print(', '.join(f'0x{b:02x}' for b in secrets.token_bytes(32)))"
#define LINK_KEY_HUB1 {0x57, 0x0a, 0xd8, 0x8c, 0x94, 0x97, 0x15, 0x60, 0x53, 0xc0, 0x83, 0xa7, 0x2b, 0xe4, 0xda, 0x77, 0x7d, 0x5e, 0x7f, 0x6b, 0xd9, 0x2e, 0x16, 0xde, 0x15, 0x53, 0x93, 0x49, 0x25, 0xa9, 0xf3, 0xe6}

// ---- field hub ----
#define FIELD_HUB_ID 1
#define FIELD_LINK_KEY LINK_KEY_HUB1
#define FIELD_AP_SSID "PQRelay-Hub1"
#define FIELD_AP_PASS "pq-8db92e1c"  // WPA2; printed in the hub's QR sticker

// ---- gateway ----
#define GW_WIFI_SSID "DWIT-Hotspot"
#define GW_WIFI_PASS "@DWZone-hotspot1"
// PQOpay server (Ktor, port 8080). http:// is fine: packets are sealed with ML-KEM end to end.
#define GW_SERVER_URL "https://pqopay.onrender.com/v1/sync"
// Root CA of your server's TLS cert (PEM). Without it the gateway refuses to send.
#define GW_SERVER_ROOT_CA \
  "-----BEGIN CERTIFICATE-----\n" \
  "MIICCTCCAY6gAwIBAgINAgPlwGjvYxqccpBQUjAKBggqhkjOPQQDAzBHMQswCQYD\n" \
  "VQQGEwJVUzEiMCAGA1UEChMZR29vZ2xlIFRydXN0IFNlcnZpY2VzIExMQzEUMBIG\n" \
  "A1UEAxMLR1RTIFJvb3QgUjQwHhcNMTYwNjIyMDAwMDAwWhcNMzYwNjIyMDAwMDAw\n" \
  "WjBHMQswCQYDVQQGEwJVUzEiMCAGA1UEChMZR29vZ2xlIFRydXN0IFNlcnZpY2Vz\n" \
  "IExMQzEUMBIGA1UEAxMLR1RTIFJvb3QgUjQwdjAQBgcqhkjOPQIBBgUrgQQAIgNi\n" \
  "AATzdHOnaItgrkO4NcWBMHtLSZ37wWHO5t5GvWvVYRg1rkDdc/eJkTBa6zzuhXyi\n" \
  "QHY7qca4R9gq55KRanPpsXI5nymfopjTX15YhmUPoYRlBtHci8nHc8iMai/lxKvR\n" \
  "HYqjQjBAMA4GA1UdDwEB/wQEAwIBhjAPBgNVHRMBAf8EBTADAQH/MB0GA1UdDgQW\n" \
  "BBSATNbrdP9JNqPV2Py1PsVq8JQdjDAKBggqhkjOPQQDAwNpADBmAjEA6ED/g94D\n" \
  "9J+uHXqnLrmvT/aDHQ4thQEd0dlq7A/Cr8deVl5c1RxYIigL9zC2L7F8AjEA8GE8\n" \
  "p/SgguMh1YQdc4acLa/KNJvxn7kjNuK8YAOdgLOaVsjh4rsUecrNIdSUtUlD\n" \
  "-----END CERTIFICATE-----\n" \
  ""

// Gateway key table: one row per field hub it serves.
#define GW_HUB_KEYS {{1, LINK_KEY_HUB1}}
