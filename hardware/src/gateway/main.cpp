// GATEWAY HUB (has internet).
// Receives sealed segments over nRF24, authenticates them, rebuilds the PQOpay relay packet in flash,
// POSTs it to {server}/v1/sync exactly as the phone would, and returns the server's verdict to the
// field hub as an authenticated ack, followed by the server's signed receipt (docs/relay-receipts.md in
// PQOpay) so phones can confirm delivery at the field hub. The packet itself is sealed to the server (ML-KEM-768 + X25519)
// and signed (ML-DSA-44), so neither hub can read or alter it.
#include <Arduino.h>
#include <HTTPClient.h>
#include <LittleFS.h>
#include <Preferences.h>
#include <WiFi.h>
#include <WiFiClientSecure.h>

#include "config.h"
#include "radio.h"
#include "relay.h"
#include "secrets.h"

struct HubKey {
  uint16_t id;
  uint8_t key[32];
};
static const HubKey HUBS[] = GW_HUB_KEYS;
constexpr size_t NHUBS = sizeof HUBS / sizeof HUBS[0];

struct Xfer {  // one packet being rebuilt per field hub
  bool active;
  uint32_t id;
  uint16_t next, total;
};
static Xfer xfers[NHUBS];

static Radio radio(PIN_RF_CE, PIN_RF_CSN);
static Preferences prefs;
static relay::Reassembler rx;
static uint8_t pt[relay::TX_MAX];

// The server's receipt for the packet just POSTed (Pqo-Receipt header), waiting to go to the field hub.
static uint8_t receipt[relay::RECEIPT_MAX];
static size_t receipt_len;
static bool last_was_final;  // the segment just handled completed a packet
static uint32_t last_xfer;
static uint32_t gw_boot, gw_seq;  // gateway -> field counter = gw_boot<<32 | gw_seq, never repeats

static int b64url_val(char c) {
  if (c >= 'A' && c <= 'Z') return c - 'A';
  if (c >= 'a' && c <= 'z') return c - 'a' + 26;
  if (c >= '0' && c <= '9') return c - '0' + 52;
  if (c == '-' || c == '+') return 62;
  if (c == '_' || c == '/') return 63;
  return -1;
}

// base64url (padding optional) -> out. Returns the length, 0 if it doesn't fit or isn't base64.
static size_t b64url_decode(const String& s, uint8_t* out, size_t cap) {
  uint32_t acc = 0;
  int bits = 0;
  size_t n = 0;
  for (size_t i = 0; i < s.length(); i++) {
    char c = s[i];
    if (c == '=') break;
    int v = b64url_val(c);
    if (v < 0) return 0;
    acc = (acc << 6) | (uint32_t)v;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      if (n >= cap) return 0;
      out[n++] = (uint8_t)(acc >> bits);
    }
  }
  return n;
}

// PQOpay docs/relay-protocol.md: 200 = done, 400/401 = never acceptable, anything else = retry later.
static uint8_t post_packet(const char* path) {
  if (WiFi.status() != WL_CONNECTED) return relay::ST_RETRY;
  File f = LittleFS.open(path, "r");
  if (!f) return relay::ST_RETRY;
  WiFiClient plain;
  WiFiClientSecure tls;
  bool https = strncmp(GW_SERVER_URL, "https", 5) == 0;
  if (https) tls.setCACert(GW_SERVER_ROOT_CA);  // plain http is OK too: the packet is already sealed end to end
  tls.setTimeout(HTTP_TIMEOUT_MS / 1000);  // TLS read/handshake limit (seconds): a sleeping server must not freeze the hub
  HTTPClient http;
  if (!http.begin(https ? (WiFiClient&)tls : plain, GW_SERVER_URL)) return relay::ST_RETRY;
  http.setConnectTimeout(HTTP_TIMEOUT_MS);
  http.setTimeout(HTTP_TIMEOUT_MS);
  http.addHeader("Content-Type", "application/x-pqo-sealed");
  const char* want[] = {"Pqo-Receipt"};
  http.collectHeaders(want, 1);
  int code = http.sendRequest("POST", &f, f.size());
  receipt_len = code >= 200 && code < 300 ? b64url_decode(http.header("Pqo-Receipt"), receipt, sizeof receipt) : 0;
  http.end();
  f.close();
  Serial.printf("server -> %d, receipt %u B\n", code, (unsigned)receipt_len);
  if (code >= 200 && code < 300) return relay::ST_OK;
  if (code == 400 || code == 401) return relay::ST_REJECTED;
  return relay::ST_RETRY;
}

// Applies one authenticated segment. Returns the status to ack with.
static uint8_t on_segment(size_t hub_i, const uint8_t* p, size_t n) {
  relay::SegHdr h;
  if (!relay::get_seg(p, n, &h)) return relay::ST_REJECTED;
  Xfer& x = xfers[hub_i];
  char path[16];
  snprintf(path, sizeof path, "/in%u.bin", HUBS[hub_i].id);

  bool dup = x.active && h.xfer == x.id && h.idx + 1 == x.next;  // our ack got lost, field resent
  if (h.idx == 0 && !dup) {
    x = {true, h.xfer, 0, h.total};
    LittleFS.remove(path);
  } else if (!dup && !(x.active && h.xfer == x.id && h.idx == x.next && h.total == x.total)) {
    x.active = false;
    return relay::ST_RESTART;  // we rebooted or missed a segment: start the packet over
  }
  if (!dup) {
    File f = LittleFS.open(path, "a");
    bool ok = f && f.write(p + relay::SEG_HDR, n - relay::SEG_HDR) == n - relay::SEG_HDR;
    if (f) f.close();
    if (!ok) {
      x.active = false;
      return relay::ST_RETRY;  // flash trouble: field backs off and resends later
    }
    x.next++;
  }
  Serial.printf("hub %u xfer %lu seg %u/%u%s\n", HUBS[hub_i].id, (unsigned long)x.id, h.idx + 1, h.total, dup ? " (dup)" : "");
  last_was_final = h.idx + 1 == h.total;
  last_xfer = h.xfer;
  return h.idx + 1 == h.total ? post_packet(path) : relay::ST_OK;  // server is idempotent, so a dup re-POST is safe
}

// Sends the server's receipt to the field hub as one sealed DIR_DOWN message. Best effort: if it's lost,
// the phone confirms at its next online sync instead.
static void send_receipt(size_t hi, uint32_t xfer) {
  static uint8_t msgpt[relay::TX_MAX], envb[relay::ENV_MAX];
  msgpt[0] = relay::MSG_RECEIPT;
  msgpt[1] = xfer >> 24, msgpt[2] = xfer >> 16, msgpt[3] = xfer >> 8, msgpt[4] = xfer;
  memcpy(msgpt + relay::RECEIPT_HDR, receipt, receipt_len);
  uint64_t ctr = ((uint64_t)gw_boot << 32) | ++gw_seq;
  size_t e = relay::seal(HUBS[hi].key, HUBS[hi].id, ctr, msgpt, relay::RECEIPT_HDR + receipt_len, envb, relay::DIR_DOWN);
  if (!e) return;
  delay(30);  // the field hub has just read our ack; let it start listening for this
  uint8_t addr[5];
  field_addr(HUBS[hi].id, addr);
  radio.stopListening();
  radio.openWritingPipe(addr);
  bool ok = true;
  uint8_t fr[relay::FRAME_MAX];
  for (size_t i = 0; ok && i < relay::frag_count(e); i++) ok = radio.write(fr, relay::make_frame((uint16_t)ctr, envb, e, i, fr));
  radio.startListening();
  Serial.printf("receipt (%u B) to hub %u: %s\n", (unsigned)receipt_len, HUBS[hi].id, ok ? "sent" : "not delivered");
}

static void handle_envelope(const uint8_t* env, size_t e, uint16_t msg) {
  uint16_t hub;
  uint64_t ctr;
  if (!relay::peek(env, e, &hub, &ctr)) return;
  size_t hi = 0;
  while (hi < NHUBS && HUBS[hi].id != hub) hi++;
  if (hi == NHUBS) return Serial.printf("unknown hub %u\n", hub), void();

  char k[8];
  snprintf(k, sizeof k, "c%u", hub);
  if (ctr <= prefs.getULong64(k, 0)) return Serial.println("replayed/old counter, dropped"), void();
  long n = relay::open(HUBS[hi].key, env, e, pt);
  if (n < 0) return Serial.println("bad tag (tampered or wrong key), dropped"), void();
  prefs.putULong64(k, ctr);  // accept each counter once

  uint8_t ack[relay::ACK_LEN];
  last_was_final = false;
  receipt_len = 0;
  uint8_t st = on_segment(hi, pt, n);
  relay::make_ack(HUBS[hi].key, hub, ctr, msg, st, ack);
  uint8_t addr[5];
  field_addr(hub, addr);
  radio.stopListening();
  radio.openWritingPipe(addr);
  if (!radio.write(ack, sizeof ack)) Serial.println("ack not delivered (field hub will retry)");
  radio.startListening();
  if (st == relay::ST_OK && last_was_final && receipt_len) send_receipt(hi, last_xfer);
}

void setup() {
  Serial.begin(115200);
  prefs.begin("relay");
  gw_boot = prefs.getUInt("gboot", 0) + 1;
  prefs.putUInt("gboot", gw_boot);  // persisted before first use, so receipt counters never repeat
  if (!LittleFS.begin(true)) Serial.println("LittleFS failed");
  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(true);
  WiFi.begin(GW_WIFI_SSID, GW_WIFI_PASS);
  configTime(0, 0, "pool.ntp.org");  // TLS cert validity check needs real time

  if (!radio_begin(radio)) Serial.println("nRF24 not found: check wiring/power");
  radio.openReadingPipe(1, (const uint8_t*)RF_GATEWAY_ADDR);
  radio.startListening();
  Serial.println("gateway up");
}

void loop() {
  static bool online = false;
  if ((WiFi.status() == WL_CONNECTED) != online) {
    online = !online;
    Serial.printf("wifi %s %s\n", online ? "connected" : "lost", online ? WiFi.localIP().toString().c_str() : "");
  }
  uint8_t f[relay::FRAME_MAX];
  uint8_t l = radio_read(radio, f);
  if (!l) return;
  if (size_t e = rx.push(f, l)) handle_envelope(rx.buf, e, rx.msg);
}
