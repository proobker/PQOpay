// FIELD HUB (no mobile signal).
// The phone joins this hub's Wi-Fi AP (creds from the QR sticker) and makes the SAME request it would
// make to the PQOpay server: POST /v1/sync, Content-Type application/x-pqo-sealed, body =
// PqoPay.relayPacket(). The hub stores the packet in flash, sends it over nRF24 to the gateway in
// segments, and deletes it only after the gateway's authenticated ack says the server is done with it.
// The gateway then passes on the server's signed receipt; the hub keeps the last few and serves them at
// GET /v1/receipt/<packet hash>, so the phone can confirm delivery without internet (PQOpay
// docs/relay-receipts.md). The hub never needs to trust a receipt: the phone checks its signature.
#include <Arduino.h>
#include <LittleFS.h>
#include <Preferences.h>
#include <WebServer.h>
#include <WiFi.h>

#include "config.h"
#include "radio.h"
#include "relay.h"
#include "secrets.h"

static const uint8_t KEY[32] = FIELD_LINK_KEY;
static Radio radio(PIN_RF_CE, PIN_RF_CSN);
static WebServer web(80);
static Preferences prefs;

static uint32_t boot_no, seq;  // counter = boot_no<<32 | seq, strictly increasing across reboots
static uint8_t txbuf[relay::TX_MAX], env[relay::ENV_MAX];
static uint32_t last_try, wait_ms;  // wait_ms = 0 -> send now

static relay::Reassembler down;     // gateway -> field messages (receipts)
static uint8_t downpt[relay::TX_MAX];
constexpr int RECEIPTS_KEPT = 32;
constexpr uint32_t RECEIPT_WAIT_MS = 8000;  // the gateway sends it right after its final ack

// Queue = one file per packet in /q, zero-padded names so the oldest has the smallest name.
// Receipts live the same way in /r.
static String oldest(int* count = nullptr, const char* dir = "/q") {
  String best;
  int n = 0;
  File d = LittleFS.open(dir);
  for (File f = d.openNextFile(); f; f = d.openNextFile(), n++) {
    String p = f.path();
    if (best.isEmpty() || p < best) best = p;
  }
  if (count) *count = n;
  return best;
}

static void reply(int code, const char* json) { web.send(code, "application/json", json); }

// ---- phone upload: body streamed straight to flash (packets can be 100s of KB) ----
static File up;
static size_t up_len;
static int up_err = 400;  // 0 = upload ok; stays 400 if the body never came in as raw bytes

static void handle_raw() {
  HTTPRaw& r = web.raw();
  if (r.status == RAW_START) {
    up_len = 0;
    up_err = LittleFS.totalBytes() - LittleFS.usedBytes() < relay::PACKET_MAX + 16384 ? 507 : 0;
    if (!up_err) up = LittleFS.open("/tmp.bin", "w");
    if (!up_err && !up) up_err = 500;
  } else if (r.status == RAW_WRITE && !up_err) {
    up_len += r.currentSize;
    if (up_len > relay::PACKET_MAX) up_err = 413;
    else if (up.write(r.buf, r.currentSize) != r.currentSize) up_err = 500;
  } else if (r.status == RAW_END || r.status == RAW_ABORTED) {
    if (up) up.close();
    if (r.status == RAW_ABORTED && !up_err) up_err = 400;
  }
}

// POST /v1/sync   Content-Type: application/x-pqo-sealed   body: PqoPay.relayPacket() bytes
static void handle_sync() {
  int err = up_err ? up_err : (up_len == 0 ? 400 : 0);
  up_err = 400;
  if (!err) {
    uint32_t no = prefs.getUInt("fno", 0) + 1;
    prefs.putUInt("fno", no);
    char path[24];
    snprintf(path, sizeof path, "/q/%010lu", (unsigned long)no);
    if (LittleFS.rename("/tmp.bin", path)) {  // write-then-rename: power loss never leaves half a packet in /q
      wait_ms = 0;
      char buf[64];
      snprintf(buf, sizeof buf, "{\"queued\":true,\"bytes\":%u}", (unsigned)up_len);
      return reply(202, buf);
    }
    err = 500;
  }
  LittleFS.remove("/tmp.bin");
  reply(err, err == 413   ? "{\"error\":\"packet larger than 256 KB\"}"
             : err == 507 ? "{\"error\":\"hub storage full\"}"
             : err == 500 ? "{\"error\":\"flash write failed\"}"
                          : "{\"error\":\"send the relay packet as the raw request body\"}");
}

static void handle_status() {
  int count;
  oldest(&count);
  char buf[64];
  snprintf(buf, sizeof buf, "{\"hub\":%d,\"queued\":%d,\"receipts\":true}", FIELD_HUB_ID, count);
  reply(200, buf);
}

static int hex_val(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

// GET /v1/receipt/<64 hex>: the stored receipt for that packet hash (raw bytes), or 404.
// Registered as the not-found handler, since WebServer has no path parameters here.
static void handle_other() {
  static const char PREFIX[] = "/v1/receipt/";
  String uri = web.uri();
  if (web.method() != HTTP_GET || !uri.startsWith(PREFIX)) return reply(404, "{\"error\":\"not found\"}");
  String hex = uri.substring(sizeof PREFIX - 1);
  uint8_t want[relay::RECEIPT_HASH_LEN];
  if (hex.length() != 2 * sizeof want) return reply(400, "{\"error\":\"want 64 hex characters\"}");
  for (size_t i = 0; i < sizeof want; i++) {
    int hi = hex_val(hex[2 * i]), lo = hex_val(hex[2 * i + 1]);
    if (hi < 0 || lo < 0) return reply(400, "{\"error\":\"want 64 hex characters\"}");
    want[i] = (uint8_t)(hi << 4 | lo);
  }
  File d = LittleFS.open("/r");
  for (File f = d.openNextFile(); f; f = d.openNextFile()) {
    uint8_t h[relay::RECEIPT_HASH_LEN];
    if (f.size() < relay::RECEIPT_HASH_OFF + sizeof h || !f.seek(relay::RECEIPT_HASH_OFF) ||
        f.read(h, sizeof h) != sizeof h || memcmp(h, want, sizeof h) != 0)
      continue;
    f.seek(0);
    web.streamFile(f, "application/octet-stream");
    return;
  }
  reply(404, "{\"error\":\"no receipt for that packet yet\"}");
}

static void store_receipt(const uint8_t* r, size_t n) {
  if (n < relay::RECEIPT_HASH_OFF + relay::RECEIPT_HASH_LEN) return;
  uint32_t no = prefs.getUInt("rno", 0) + 1;
  prefs.putUInt("rno", no);
  char path[24];
  snprintf(path, sizeof path, "/r/%010lu", (unsigned long)no);
  File f = LittleFS.open(path, "w");
  bool ok = f && f.write(r, n) == n;
  if (f) f.close();
  if (!ok) LittleFS.remove(path);
  int count;
  for (String old = oldest(&count, "/r"); count > RECEIPTS_KEPT; old = oldest(&count, "/r")) LittleFS.remove(old);
  Serial.printf("receipt stored (%u B)%s\n", (unsigned)n, ok ? "" : ": flash write failed");
}

// After the gateway's final ack: listen briefly for the server's receipt for this transfer.
static void wait_receipt(uint32_t xfer) {
  down.reset();
  for (uint32_t t0 = millis(); millis() - t0 < RECEIPT_WAIT_MS;) {
    web.handleClient();
    uint8_t fr[relay::FRAME_MAX];
    uint8_t l = radio_read(radio, fr);
    if (!l) {
      delay(1);
      continue;
    }
    size_t e = down.push(fr, l);
    uint16_t hub;
    uint64_t ctr;
    if (!e || !relay::peek(down.buf, e, &hub, &ctr) || hub != FIELD_HUB_ID) continue;
    long n = relay::open(KEY, down.buf, e, downpt, relay::DIR_DOWN);
    if (n < (long)relay::RECEIPT_HDR || downpt[0] != relay::MSG_RECEIPT) continue;
    uint32_t x = (uint32_t)downpt[1] << 24 | (uint32_t)downpt[2] << 16 | (uint32_t)downpt[3] << 8 | downpt[4];
    if (x != xfer) continue;
    store_receipt(downpt + relay::RECEIPT_HDR, n - relay::RECEIPT_HDR);
    return;
  }
  Serial.println("no receipt from the gateway (phone confirms at its next online sync)");
}

// ---- radio ----
static void backoff() {
  last_try = millis();
  wait_ms = wait_ms ? min<uint32_t>(wait_ms * 2, RETRY_MAX_MS) : RETRY_MIN_MS;
}

// Seals pt (one segment) with a fresh counter, sends it, waits for the gateway's ack.
// Returns the ack status, or -1 if the gateway is unreachable / never answered.
static int send_segment(const uint8_t* pt, size_t n) {
  uint64_t ctr = ((uint64_t)boot_no << 32) | ++seq;  // fresh counter (= fresh nonce) for every attempt
  uint16_t msg = (uint16_t)seq;
  size_t e = relay::seal(KEY, FIELD_HUB_ID, ctr, pt, n, env);
  if (!e) return -1;

  radio.stopListening();
  bool sent = true;
  uint8_t fr[relay::FRAME_MAX];
  for (size_t i = 0; sent && i < relay::frag_count(e); i++) sent = radio.write(fr, relay::make_frame(msg, env, e, i, fr));
  radio.startListening();
  if (!sent) return -1;

  for (uint32_t t0 = millis(); millis() - t0 < ACK_TIMEOUT_MS; delay(1)) {
    web.handleClient();
    uint8_t a[relay::FRAME_MAX];
    if (uint8_t l = radio_read(radio, a)) {
      int st = relay::check_ack(KEY, FIELD_HUB_ID, ctr, msg, a, l);
      if (st >= 0) return st;
    }
  }
  return -1;
}

static void send_oldest() {
  String path = oldest();
  if (path.isEmpty()) {  // idle: rescan rarely; an upload wakes us immediately
    last_try = millis();
    wait_ms = RETRY_MIN_MS;
    return;
  }
  File f = LittleFS.open(path, "r");
  size_t len = f.size();
  uint32_t xfer = strtoul(path.c_str() + 3, nullptr, 10);
  uint16_t total = relay::seg_count(len);
  int st = -1, restarts = 0;
  for (uint16_t i = 0; i < total;) {
    f.seek((size_t)i * relay::SEG_DATA);
    size_t n = f.read(txbuf + relay::SEG_HDR, relay::SEG_DATA);
    relay::put_seg(txbuf, {xfer, i, total});
    st = -1;
    for (int tries = 0; st < 0 && tries < 3; tries++) st = send_segment(txbuf, relay::SEG_HDR + n);
    Serial.printf("%s seg %u/%u -> %d\n", path.c_str(), i + 1, total, st);
    if (st == relay::ST_OK && i + 1 < total) i++;
    else if (st == relay::ST_RESTART && restarts++ < 2) i = 0;
    else break;
  }
  f.close();

  if (st == relay::ST_OK || st == relay::ST_REJECTED) {  // server has it, or it can never be accepted (400/401)
    LittleFS.remove(path);
    wait_ms = 0;
    if (st == relay::ST_OK) wait_receipt(xfer);
  } else {
    backoff();  // gateway out of range / server unreachable: keep it, resend the whole packet later
  }
}

void setup() {
  Serial.begin(115200);
  delay(2000);  // C3 native USB re-enumerates after reset; give the serial monitor time to attach
  prefs.begin("relay");
  boot_no = prefs.getUInt("boot", 0) + 1;
  prefs.putUInt("boot", boot_no);  // persisted BEFORE first use, so counters never repeat

  if (!LittleFS.begin(true)) Serial.println("LittleFS failed");
  LittleFS.mkdir("/q");
  LittleFS.mkdir("/r");

  if (!radio_begin(radio)) {
    Serial.println("nRF24 not found: check wiring/power");
    radio_probe(Serial);
  }
  uint8_t me[5];
  field_addr(FIELD_HUB_ID, me);
  radio.openReadingPipe(1, me);
  radio.openWritingPipe((const uint8_t*)RF_GATEWAY_ADDR);
  radio.startListening();

#ifdef LINK_ESPNOW
  WiFi.softAP(FIELD_AP_SSID, FIELD_AP_PASS, radio.channel);  // ESP-NOW only works on the gateway's channel
#else
  WiFi.softAP(FIELD_AP_SSID, FIELD_AP_PASS);
#endif
  web.on("/v1/sync", HTTP_POST, handle_sync, handle_raw);
  web.on("/status", HTTP_GET, handle_status);
  web.onNotFound(handle_other);  // GET /v1/receipt/<hash>
  web.begin();
  Serial.printf("field hub %d up, AP %s at %s\n", FIELD_HUB_ID, FIELD_AP_SSID, WiFi.softAPIP().toString().c_str());
}

// Bench test without a phone: type 't' in the serial monitor to queue a 3 KB dummy packet.
static void serial_test() {
  if (Serial.read() != 't') return;
  char path[24];
  snprintf(path, sizeof path, "/q/%010lu", (unsigned long)(prefs.getUInt("fno", 0) + 1));
  prefs.putUInt("fno", prefs.getUInt("fno", 0) + 1);
  File f = LittleFS.open(path, "w");
  for (int i = 0; f && i < 3000; i++) f.write((uint8_t)i);
  if (f) f.close();
  wait_ms = 0;
  Serial.printf("test packet queued: %s\n", path);
}

void loop() {
  web.handleClient();
  if (Serial.available()) serial_test();
  if (wait_ms == 0 || millis() - last_try >= wait_ms) send_oldest();
}
