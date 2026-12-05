#include "relay.h"

#include <string.h>

#include "psa/crypto.h"  // mbedtls 4 (Arduino-ESP32 4.x) only exposes AES-GCM through PSA

namespace relay {

static void put_be(uint8_t* p, uint64_t v, int n) {
  for (int i = n - 1; i >= 0; i--, v >>= 8) p[i] = (uint8_t)v;
}
static uint64_t get_be(const uint8_t* p, int n) {
  uint64_t v = 0;
  for (int i = 0; i < n; i++) v = (v << 8) | p[i];
  return v;
}
static void make_nonce(uint8_t nonce[12], uint16_t hub, uint8_t dir, uint64_t ctr) {
  put_be(nonce, hub, 2);
  nonce[2] = dir;
  nonce[3] = 0;
  put_be(nonce + 4, ctr, 8);
}

// One AES-256-GCM op. encrypt: n bytes of in -> out = ciphertext || tag (n + 16).
// decrypt: in = ciphertext || tag (n + 16) -> out = n bytes, fails if tag is wrong. Returns 0 = ok.
static int gcm(bool encrypt, const uint8_t key[32], const uint8_t nonce[12], const uint8_t* aad, size_t aad_len,
               const uint8_t* in, size_t n, uint8_t* out) {
  if (psa_crypto_init() != PSA_SUCCESS) return -1;
  psa_key_attributes_t attr = PSA_KEY_ATTRIBUTES_INIT;
  psa_set_key_type(&attr, PSA_KEY_TYPE_AES);
  psa_set_key_bits(&attr, 256);
  psa_set_key_usage_flags(&attr, PSA_KEY_USAGE_ENCRYPT | PSA_KEY_USAGE_DECRYPT);
  psa_set_key_algorithm(&attr, PSA_ALG_GCM);
  psa_key_id_t id;
  if (psa_import_key(&attr, key, 32, &id) != PSA_SUCCESS) return -1;
  uint8_t dummy[1] = {0};  // PSA rejects null/zero-size buffers in the tag-only (ack) case
  size_t len;
  psa_status_t st =
      encrypt ? psa_aead_encrypt(id, PSA_ALG_GCM, nonce, 12, aad, aad_len, n ? in : dummy, n, out, n + TAG_LEN, &len)
              : psa_aead_decrypt(id, PSA_ALG_GCM, nonce, 12, aad, aad_len, in, n + TAG_LEN, n ? out : dummy,
                                 n ? n : 1, &len);
  psa_destroy_key(id);
  return st == PSA_SUCCESS ? 0 : -1;
}

size_t seal(const uint8_t key[32], uint16_t hub, uint64_t ctr, const uint8_t* pt, size_t n, uint8_t* out, uint8_t dir) {
  if (n > TX_MAX || dir == DIR_ACK) return 0;
  put_be(out, hub, 2);
  put_be(out + 2, ctr, 8);
  uint8_t nonce[12];
  make_nonce(nonce, hub, dir, ctr);
  if (gcm(true, key, nonce, out, ENV_HDR, pt, n, out + ENV_HDR) != 0) return 0;
  return n + ENV_HDR + TAG_LEN;
}

bool peek(const uint8_t* env, size_t n, uint16_t* hub, uint64_t* ctr) {
  if (n < ENV_HDR + TAG_LEN) return false;
  *hub = (uint16_t)get_be(env, 2);
  *ctr = get_be(env + 2, 8);
  return true;
}

long open(const uint8_t key[32], const uint8_t* env, size_t n, uint8_t* pt, uint8_t dir) {
  uint16_t hub;
  uint64_t ctr;
  if (!peek(env, n, &hub, &ctr) || dir == DIR_ACK) return -1;
  size_t ct_len = n - ENV_HDR - TAG_LEN;
  uint8_t nonce[12];
  make_nonce(nonce, hub, dir, ctr);
  if (gcm(false, key, nonce, env, ENV_HDR, env + ENV_HDR, ct_len, pt) != 0) return -1;
  return (long)ct_len;
}

size_t frag_count(size_t env_len) { return (env_len + DATA_CHUNK - 1) / DATA_CHUNK; }

size_t make_frame(uint16_t msg, const uint8_t* env, size_t env_len, size_t idx, uint8_t* frame) {
  size_t off = idx * DATA_CHUNK;
  size_t chunk = env_len - off < DATA_CHUNK ? env_len - off : DATA_CHUNK;
  frame[0] = T_DATA;
  put_be(frame + 1, msg, 2);
  frame[3] = (uint8_t)idx;
  frame[4] = (uint8_t)frag_count(env_len);
  memcpy(frame + DATA_HDR, env + off, chunk);
  return DATA_HDR + chunk;
}

size_t Reassembler::push(const uint8_t* f, size_t n) {
  if (n <= DATA_HDR || n > FRAME_MAX || f[0] != T_DATA) return 0;
  uint16_t m = (uint16_t)get_be(f + 1, 2);
  uint8_t idx = f[3], cnt = f[4];
  size_t chunk = n - DATA_HDR;
  if (cnt == 0 || idx >= cnt) return 0;
  if (idx + 1 < cnt && chunk != DATA_CHUNK) return 0;  // only the last fragment may be short
  if (m != msg || cnt != count) {                       // new message: drop any partial one
    msg = m;
    count = cnt;
    got = 0;
    len = 0;
    memset(seen, 0, sizeof seen);
  }
  if (seen[idx / 8] & (1 << (idx % 8))) return 0;       // duplicate (lost radio ack -> resend)
  seen[idx / 8] |= 1 << (idx % 8);
  memcpy(buf + idx * DATA_CHUNK, f + DATA_HDR, chunk);
  if (idx + 1 == cnt) len = idx * DATA_CHUNK + chunk;
  if (++got < count) return 0;
  size_t done = len;
  reset();
  return done;
}

static void ack_header(uint8_t* out, uint16_t msg, uint8_t status) {
  out[0] = T_ACK;
  put_be(out + 1, msg, 2);
  out[3] = status;
}

void make_ack(const uint8_t key[32], uint16_t hub, uint64_t ctr, uint16_t msg, uint8_t status, uint8_t out[ACK_LEN]) {
  ack_header(out, msg, status);
  uint8_t nonce[12];
  make_nonce(nonce, hub, 1, ctr);
  gcm(true, key, nonce, out, 4, nullptr, 0, out + 4);
}

int check_ack(const uint8_t key[32], uint16_t hub, uint64_t ctr, uint16_t msg, const uint8_t* f, size_t n) {
  if (n != ACK_LEN || f[0] != T_ACK || get_be(f + 1, 2) != msg) return -1;
  uint8_t nonce[12];
  make_nonce(nonce, hub, 1, ctr);
  if (gcm(false, key, nonce, f, 4, f + 4, 0, nullptr) != 0) return -1;
  return f[3];
}

}  // namespace relay
