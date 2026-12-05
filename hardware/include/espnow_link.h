// ESP-NOW stand-in for RF24 (build with -DLINK_ESPNOW): same frames and AES-GCM envelopes, no nRF24 module.
// One field hub per gateway: the peer MAC is learned from the gateway's beacon.
#pragma once
#include <Arduino.h>
#include <WiFi.h>
#include <esp_now.h>
#include <esp_wifi.h>
#include <freertos/queue.h>

#include "secrets.h"

namespace espnow_link {
struct Frame {
  uint8_t len, mac[6], data[32];
  uint32_t at;
};
constexpr uint8_t BEACON = 0xB0;
inline QueueHandle_t rxq;
inline volatile int send_state;
inline volatile uint32_t n_rx, n_ok, n_fail;

inline void on_recv(const esp_now_recv_info_t* info, const uint8_t* data, int len) {
  n_rx++;
  if (len < 1 || len > 32) return;
  Frame f{(uint8_t)len, {}, {}, millis()};
  memcpy(f.mac, info->src_addr, 6);
  memcpy(f.data, data, len);
  xQueueSend(rxq, &f, 0);
}
inline void on_sent(const esp_now_send_info_t*, esp_now_send_status_t st) {
  send_state = st == ESP_NOW_SEND_SUCCESS ? 1 : 2;
  (st == ESP_NOW_SEND_SUCCESS ? n_ok : n_fail)++;
}
}

class EspNowRadio {
 public:
  EspNowRadio(int, int) {}
  bool field = false;
  uint8_t channel = 1;
  uint8_t peer[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};

  bool begin() {
    using namespace espnow_link;
    field = WiFi.getMode() == WIFI_MODE_NULL;
    if (field) WiFi.mode(WIFI_AP_STA);
    // Power-save makes the radio miss ESP-NOW frames.
    WiFi.setSleep(false);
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

  bool write(const void* buf, uint8_t n) {
    if (field) {
      uint8_t d[32];
      while (uxQueueMessagesWaiting(espnow_link::rxq)) read(d);
      // Hunting restarts the AP and drops any uploading phone, so wait for 30 s of silence first.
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
    if (!field && millis() - last_beacon > 1000) {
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
    if (memcmp(f.mac, peer, 6) != 0) {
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

  // The gateway follows the phone hotspot's channel; listen ~1.1 s per channel for its 1 Hz beacon.
  bool hunt() {
    using namespace espnow_link;
    for (int round = 0; round < 2; round++)
      // Channels 12-13 aren't allowed in the default country.
      for (uint8_t ch = 1; ch <= 11; ch++) {
        WiFi.softAP(FIELD_AP_SSID, FIELD_AP_PASS, ch);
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
    p.channel = 0;
    p.ifidx = field ? WIFI_IF_AP : WIFI_IF_STA;
    esp_now_add_peer(&p);
  }
};

inline bool radio_begin(EspNowRadio& r) { return r.begin(); }
inline uint8_t radio_read(EspNowRadio& r, uint8_t* f) { return r.read(f); }
inline void radio_probe(Print& out) { out.println("ESP-NOW init failed"); }
inline void field_addr(uint16_t, uint8_t out[5]) { memset(out, 0, 5); }
