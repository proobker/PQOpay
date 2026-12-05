// Wiring finder: tries every assignment of SCK/MISO/MOSI/CSN over the wired pins and reports which one
// makes the nRF24 answer with its reset values. pio run -e diag_c3 -t upload, then read serial.
#include <Arduino.h>
#include <SPI.h>

static const int PINS[] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 20, 21};

static uint8_t rd(int csn, uint8_t reg) {
  digitalWrite(csn, LOW);
  SPI.transfer(reg & 0x1F);
  uint8_t v = SPI.transfer(0xFF);
  digitalWrite(csn, HIGH);
  return v;
}

void setup() {
  Serial.begin(115200);
  delay(2500);
  int hits = 0;
  for (int sck : PINS)
    for (int miso : PINS)
      for (int mosi : PINS)
        for (int csn : PINS) {
          if (sck == miso || sck == mosi || sck == csn || miso == mosi || miso == csn || mosi == csn) continue;
          for (int p : PINS) pinMode(p, INPUT);
          pinMode(csn, OUTPUT);
          digitalWrite(csn, HIGH);
          SPI.begin(sck, miso, mosi, csn);
          SPI.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
          delayMicroseconds(200);
          uint8_t cfg = rd(csn, 0x00), aa = rd(csn, 0x01), aw = rd(csn, 0x03), ch = rd(csn, 0x05);
          SPI.endTransaction();
          SPI.end();
          // nRF24 reset values: CONFIG 0x08, EN_AA 0x3F, SETUP_AW 0x03, RF_CH 0x02 (RF24 lib may have changed CH)
          if (aa == 0x3F && aw == 0x03) {
            Serial.printf("FOUND: SCK=%d MISO=%d MOSI=%d CSN=%d  (CONFIG=%02X EN_AA=%02X AW=%02X CH=%02X)\n", sck, miso,
                          mosi, csn, cfg, aa, aw, ch);
            hits++;
          }
        }
  // Raw view with the intended mapping, for the record.
  SPI.begin(4, 5, 6, 7);
  pinMode(7, OUTPUT);
  SPI.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
  Serial.printf("intended map regs 00..05: %02X %02X %02X %02X %02X %02X\n", rd(7, 0), rd(7, 1), rd(7, 2), rd(7, 3),
                rd(7, 4), rd(7, 5));
  SPI.endTransaction();
  Serial.printf("MISO pin idle level (GPIO5, CSN high): %d\n", digitalRead(5));
  Serial.printf("done, %d match(es)\n", hits);
}

void loop() {}
