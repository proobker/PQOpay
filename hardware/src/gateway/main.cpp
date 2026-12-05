// GATEWAY HUB (has internet).
// Receives sealed segments over nRF24, authenticates them, rebuilds the PQOpay relay packet in flash,
// POSTs it to {server}/v1/sync exactly as the phone would, and returns the server's verdict to the
// field hub as an authenticated ack. The packet itself is sealed to the server (ML-KEM-768 + X25519)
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
  int code = http.sendRequest("POST", &f, f.size());
  http.end();
  f.close();
  Serial.printf("server -> %d\n", code);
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
  return h.idx + 1 == h.total ? post_packet(path) : relay::ST_OK;  // server is idempotent, so a dup re-POST is safe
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
  relay::make_ack(HUBS[hi].key, hub, ctr, msg, on_segment(hi, pt, n), ack);
  uint8_t addr[5];
  field_addr(hub, addr);
  radio.stopListening();
  radio.openWritingPipe(addr);
  if (!radio.write(ack, sizeof ack)) Serial.println("ack not delivered (field hub will retry)");
  radio.startListening();
}

void setup() {
  Serial.begin(115200);
  prefs.begin("relay");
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
