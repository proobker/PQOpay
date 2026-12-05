// nRF24 setup shared by both hubs.
#pragma once
#include "config.h"

#ifdef LINK_ESPNOW
#include "espnow_link.h"  // no nRF24 module: built-in ESP32 radio
using Radio = EspNowRadio;
#else
#include <RF24.h>
using Radio = RF24;

inline bool radio_begin(RF24& r) {
  if (!r.begin() || !r.isChipConnected()) return false;
  r.setChannel(RF_CHANNEL);
  r.setDataRate(RF24_250KBPS);
  // PA+LNA modules need a clean 3.3 V supply (NOT the ESP32 3V3 pin alone) + 10-100 uF cap at the module.
  // Bench test with both modules on one desk: use RF24_PA_LOW, MAX saturates the receiver.
  r.setPALevel(RF24_PA_MAX);
  r.setCRCLength(RF24_CRC_16);
  r.setAutoAck(true);
  r.enableDynamicPayloads();
  r.setRetries(15, 15);  // 4 ms gap, 15 hardware retries per frame
  return true;
}

// Wiring diagnosis when radio_begin() fails: raw-reads STATUS and SETUP_AW (healthy chip: 0x0E, 0x03).
// 0x00/0x00 = no power or MISO not connected; 0xFF/0xFF = MISO floating or CSN not reaching the chip.
#include <SPI.h>
inline void radio_probe(Print& out) {
  SPI.begin();
  pinMode(PIN_RF_CSN, OUTPUT);
  pinMode(PIN_RF_CE, OUTPUT);
  digitalWrite(PIN_RF_CE, LOW);
  SPI.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
  digitalWrite(PIN_RF_CSN, LOW);
  uint8_t status = SPI.transfer(0x03);  // R_REGISTER | SETUP_AW
  uint8_t aw = SPI.transfer(0xFF);
  digitalWrite(PIN_RF_CSN, HIGH);
  SPI.endTransaction();
  out.printf("nRF24 probe: STATUS=0x%02X SETUP_AW=0x%02X (want 0x0E 0x03) pins SCK=%d MISO=%d MOSI=%d CSN=%d CE=%d\n",
             status, aw, SCK, MISO, MOSI, PIN_RF_CSN, PIN_RF_CE);
}

// Field hub N listens on "FD"+id+"X".
inline void field_addr(uint16_t id, uint8_t out[5]) {
  out[0] = 'F';
  out[1] = 'D';
  out[2] = id >> 8;
  out[3] = id & 0xff;
  out[4] = 'X';
}

// Reads one frame into f (32 bytes). Returns its length, 0 if nothing valid.
inline uint8_t radio_read(RF24& r, uint8_t* f) {
  if (!r.available()) return 0;
  uint8_t n = r.getDynamicPayloadSize();
  if (n == 0 || n > 32) {  // corrupt length: datasheet says flush
    r.flush_rx();
    return 0;
  }
  r.read(f, n);
  return n;
}
#endif  // LINK_ESPNOW
