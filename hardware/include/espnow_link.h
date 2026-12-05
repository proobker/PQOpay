// ESP-NOW radio with the same calls the hubs use on RF24, so no nRF24 module is needed:
// both ESP32s talk over their built-in Wi-Fi radio. Build with -DLINK_ESPNOW (envs *_espnow).
// Same 32-byte frames and the same AES-256-GCM envelopes on top, so security is unchanged.
// shortcut: one field hub per gateway (peer MAC is learned, not configured); add a peer table for more hubs.
#pragma once
#include <Arduino.h>
#include <WiFi.h>
#include <esp_now.h>
#include <esp_wifi.h>
#include <freertos/queue.h>

#include "secrets.h"  // GW_WIFI_SSID: the field hub must sit on the gateway's Wi-Fi channel

namespace espnow_link {
struct Frame {
  uint8_t len, mac[6], data[32];
  uint32_t at;  // millis() when received
};
constexpr uint8_t BEACON = 0xB0;  // 1-byte "gateway here" so the field hub learns its MAC
inline QueueHandle_t rxq;
inline volatile int send_state;  // 0 pending, 1 ok, 2 fail
inline volatile uint32_t n_rx, n_ok, n_fail;

inline void on_recv(const esp_now_recv_info_t* info, const uint8_t* data, int len) {
  n_rx++;
  if (len < 1 || len > 32) return;
  Frame f{(uint8_t)len, {}, {}, millis()};
  memcpy(f.mac, info->src_addr, 6);
  memcpy(f.data, data, len);
  xQueueSend(rxq, &f, 0);  // drop if full: the protocol retries whole messages
}
inline void on_sent(const esp_now_send_info_t*, esp_now_send_status_t st) {
  send_state = st == ESP_NOW_SEND_SUCCESS ? 1 : 2;
  (st == ESP_NOW_SEND_SUCCESS ? n_ok : n_fail)++;
}
}  // namespace espnow_link

class EspNowRadio {
 public:
  EspNowRadio(int, int) {}
  bool field = false;
  uint8_t channel = 1;
  uint8_t peer[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};  // broadcast until the other hub is heard

  bool begin() {
    using namespace espnow_link;
    field = WiFi.getMode() == WIFI_MODE_NULL;  // gateway has already started Wi-Fi STA by now
    if (field) WiFi.mode(WIFI_AP_STA);
    WiFi.setSleep(false);  // power-save makes the radio miss ESP-NOW frames
    rxq = xQueueCreate(64, sizeof(Frame));
    if (esp_now_init() != ESP_OK) return false;
    esp_now_register_recv_cb(on_recv);
    esp_now_register_send_cb(on_sent);
    add_peer(peer);
    if (field) hunt();
    return true;
  }
  void startListening() {}
  void stopListening() {}
  void openReadingPipe(uint8_t, const uint8_t*) {}
  void openWritingPipe(const uint8_t*) {}

  // Blocking send like RF24::write: true once the other hub's radio acknowledged the frame.
  bool write(const void* buf, uint8_t n) {
    if (field) {  // pick up queued gateway beacons
      uint8_t d[32];
      while (uxQueueMessagesWaiting(espnow_link::rxq)) read(d);
      // Searching restarts the AP and drops any phone that is uploading, so only do it after 30 s of
      // silence (the gateway goes quiet for a few s while it POSTs) and after a last listen here.
      if (millis() - last_heard > 30000) {
        for (uint32_t t0 = millis(); millis() - last_heard > 30000 && millis() - t0 < 3000; delay(20))
          while (uxQueueMessagesWaiting(espnow_link::rxq)) read(d);
        if (millis() - last_heard > 30000) hunt();
      }
    }
    for (int attempt = 0; attempt < 5; attempt++) {
      espnow_link::send_state = 0;
      if (esp_now_send(peer, (const uint8_t*)buf, n) != ESP_OK) return false;
      for (uint32_t t0 = millis(); espnow_link::send_state == 0 && millis() - t0 < 100;) delay(1);
      if (espnow_link::send_state == 1) return true;
    }
    return false;
  }

  uint8_t read(uint8_t* out) {
    using namespace espnow_link;
    if (!field && millis() - last_beacon > 1000) {  // gateway: let the field hub find us
      last_beacon = millis();
      static const uint8_t b = BEACON;
      uint8_t bc[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};
      esp_now_send(bc, &b, 1);
    }
    if (millis() - last_stats > 5000) {
      last_stats = millis();
      Serial.printf("espnow ch%u rx=%lu sent_ok=%lu sent_fail=%lu\n", WiFi.channel(), (unsigned long)n_rx, (unsigned long)n_ok, (unsigned long)n_fail);
    }
    Frame f;
    if (xQueueReceive(rxq, &f, 0) != pdTRUE) return 0;
    last_heard = f.at;
    if (memcmp(f.mac, peer, 6) != 0) {  // learn / follow the other hub
      memcpy(peer, f.mac, 6);
      add_peer(peer);
      Serial.printf("ESP-NOW peer %02X:%02X:%02X:%02X:%02X:%02X\n", peer[0], peer[1], peer[2], peer[3], peer[4], peer[5]);
    }
    if (f.len == 1 && f.data[0] == BEACON) return 0;
    memcpy(out, f.data, f.len);
    return f.len;
  }

 private:
  uint32_t last_beacon = 0, last_stats = 0, last_heard = 0;

  // Field hub: the gateway follows the phone hotspot's channel, which can change at any time.
  // Listen ~1.1 s on each channel for the gateway's 1 Hz beacon and stay where it is heard.
  bool hunt() {
    using namespace espnow_link;
    for (int round = 0; round < 2; round++)
      for (uint8_t ch = 1; ch <= 11; ch++) {  // 12-13 not allowed in the default country
        WiFi.softAP(FIELD_AP_SSID, FIELD_AP_PASS, ch);  // moves the whole radio (AP + ESP-NOW) to ch
        xQueueReset(rxq);
        Frame f;
        for (uint32_t t0 = millis(); millis() - t0 < 1100;)
          if (xQueueReceive(rxq, &f, pdMS_TO_TICKS(50)) == pdTRUE && f.len == 1 && f.data[0] == BEACON) {
            channel = ch;
            last_heard = f.at;
            memcpy(peer, f.mac, 6);
            add_peer(peer);
            Serial.printf("ESP-NOW: gateway found on channel %u\n", ch);
            return true;
          }
      }
    WiFi.softAP(FIELD_AP_SSID, FIELD_AP_PASS, channel);
    Serial.println("ESP-NOW: gateway not heard on any channel, will retry");
    return false;
  }
  void add_peer(const uint8_t* mac) {
    if (esp_now_is_peer_exist(mac)) return;
    esp_now_peer_info_t p = {};
    memcpy(p.peer_addr, mac, 6);
    p.channel = 0;  // current channel
    p.ifidx = field ? WIFI_IF_AP : WIFI_IF_STA;
    esp_now_add_peer(&p);
  }
};

inline bool radio_begin(EspNowRadio& r) { return r.begin(); }
inline uint8_t radio_read(EspNowRadio& r, uint8_t* f) { return r.read(f); }
inline void radio_probe(Print& out) { out.println("ESP-NOW init failed"); }
inline void field_addr(uint16_t, uint8_t out[5]) { memset(out, 0, 5); }
