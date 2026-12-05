// Relay protocol shared by field hub and gateway. Pure C++ + mbedtls (no Arduino) so it unit-tests on device.
//
// Envelope (one transaction, AES-256-GCM):  hub_id(2) | counter(8) | ciphertext(n) | tag(16)
//   nonce = hub_id(2) | dir(1) | 0(1) | counter(8)   dir 0 = data, 1 = ack  (never reused: counter strictly increases)
//   aad   = hub_id | counter
// DATA frame (<=32B nRF24 payload):  T_DATA | msg_id(2) | idx(1) | count(1) | chunk(<=27)
// ACK  frame (gateway -> field):     T_ACK  | msg_id(2) | status(1) | tag(16)   tag = GCM over empty pt, aad = frame[0..4]
#pragma once
#include <stddef.h>
#include <stdint.h>

namespace relay {

constexpr size_t FRAME_MAX = 32;
constexpr size_t DATA_HDR = 5;
constexpr size_t DATA_CHUNK = FRAME_MAX - DATA_HDR;   // 27
constexpr size_t MAX_FRAGS = 255;
constexpr size_t ENV_HDR = 2 + 8;
constexpr size_t TAG_LEN = 16;
constexpr size_t ENV_MAX = DATA_CHUNK * MAX_FRAGS;    // 6885
constexpr size_t TX_MAX = ENV_MAX - ENV_HDR - TAG_LEN; // 6859 bytes of signed tx per message
constexpr size_t ACK_LEN = 4 + TAG_LEN;

enum : uint8_t { T_DATA = 1, T_ACK = 2 };
// ST_OK on a middle segment = "segment stored"; on the last one = "server accepted the packet".
// ST_RESTART = gateway lost the transfer (reboot / out of order): resend from segment 0.
enum : uint8_t { ST_OK = 0, ST_REJECTED = 1, ST_RETRY = 2, ST_RESTART = 3 };

// A PQOpay sync packet (11 KB .. ~100s of KB) is cut into segments; each segment is one sealed message.
// Segment plaintext: xfer_id(4) | seg_idx(2) | seg_total(2) | data. The header is inside the GCM
// envelope, so segments can't be reordered or mixed between packets.
constexpr size_t SEG_HDR = 8;
constexpr size_t SEG_DATA = TX_MAX - SEG_HDR;  // 6851
constexpr size_t PACKET_MAX = 256 * 1024;      // flash-backed on both hubs

struct SegHdr {
  uint32_t xfer;
  uint16_t idx, total;
};
inline void put_seg(uint8_t* p, SegHdr h) {
  p[0] = h.xfer >> 24, p[1] = h.xfer >> 16, p[2] = h.xfer >> 8, p[3] = h.xfer;
  p[4] = h.idx >> 8, p[5] = h.idx, p[6] = h.total >> 8, p[7] = h.total;
}
inline bool get_seg(const uint8_t* p, size_t n, SegHdr* h) {
  if (n < SEG_HDR) return false;
  h->xfer = (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3];
  h->idx = p[4] << 8 | p[5];
  h->total = p[6] << 8 | p[7];
  return h->total > 0 && h->idx < h->total;
}
inline uint16_t seg_count(size_t packet_len) { return packet_len ? (packet_len + SEG_DATA - 1) / SEG_DATA : 1; }

// Nonce direction byte. DIR_DATA: field -> gateway segments (field's counters). DIR_ACK: acks (same
// counter as the segment). DIR_DOWN: gateway -> field messages (gateway's own counters).
constexpr uint8_t DIR_DATA = 0, DIR_ACK = 1, DIR_DOWN = 2;

// Gateway -> field message, sealed with DIR_DOWN: MSG_RECEIPT | xfer(4) | receipt.
// The receipt is the server's signed SyncReceipt (PQOpay docs/relay-receipts.md), passed on unchanged;
// its packet hash sits at RECEIPT_HASH_OFF.
constexpr uint8_t MSG_RECEIPT = 'R';
constexpr size_t RECEIPT_HDR = 5;
constexpr size_t RECEIPT_MAX = TX_MAX - RECEIPT_HDR;
constexpr size_t RECEIPT_HASH_OFF = 14, RECEIPT_HASH_LEN = 32;

// Encrypts pt into out (needs n + 26 bytes). Returns envelope length, 0 on error.
size_t seal(const uint8_t key[32], uint16_t hub, uint64_t ctr, const uint8_t* pt, size_t n, uint8_t* out,
            uint8_t dir = DIR_DATA);
// Reads hub id + counter without decrypting (to pick the key / check replay).
bool peek(const uint8_t* env, size_t n, uint16_t* hub, uint64_t* ctr);
// Decrypts + authenticates. Returns plaintext length, -1 if tampered / wrong key.
long open(const uint8_t key[32], const uint8_t* env, size_t n, uint8_t* pt, uint8_t dir = DIR_DATA);

size_t frag_count(size_t env_len);
// Writes fragment idx of env into frame (FRAME_MAX bytes). Returns frame length.
size_t make_frame(uint16_t msg, const uint8_t* env, size_t env_len, size_t idx, uint8_t* frame);

struct Reassembler {
  uint8_t buf[ENV_MAX];
  uint8_t seen[32];   // bitmap of received fragments
  uint16_t msg = 0;
  uint8_t count = 0, got = 0;
  size_t len = 0;
  void reset() { count = got = 0; len = 0; }
  // Feed one received frame. Returns envelope length (in buf) once all fragments arrived, else 0.
  size_t push(const uint8_t* f, size_t n);
};

void make_ack(const uint8_t key[32], uint16_t hub, uint64_t ctr, uint16_t msg, uint8_t status, uint8_t out[ACK_LEN]);
// Returns status if the ack is authentic and for (hub, ctr, msg), else -1.
int check_ack(const uint8_t key[32], uint16_t hub, uint64_t ctr, uint16_t msg, const uint8_t* f, size_t n);

}  // namespace relay
