// Non-secret settings shared by both hubs. Secrets live in secrets.h (copy secrets.example.h).
#pragma once

// nRF24L01+PA+LNA. ESP32: SCK 18, MISO 19, MOSI 23 (board default SPI), CE 4, CSN 5.
// ESP32-C3: SCK 4, MISO 5, MOSI 6 (board default SPI), CE/CSN set in platformio.ini *_c3 envs.
#ifndef PIN_RF_CE
#define PIN_RF_CE 4
#endif
#ifndef PIN_RF_CSN
#define PIN_RF_CSN 5
#endif

// Channel 108 = 2.508 GHz, above Wi-Fi channels 1-13, so the hub's own AP does not jam the link.
#define RF_CHANNEL 108
// 250 kbps gives the longest range (~1 km line-of-sight with PA+LNA modules and their antennas).
#define RF_GATEWAY_ADDR "GWAY1"

#define ACK_TIMEOUT_MS 20000  // gateway must reassemble, POST to server (TLS + 8 s timeout) and answer in this time
#define HTTP_TIMEOUT_MS 8000
#define RETRY_MIN_MS 5000
#define RETRY_MAX_MS 300000
