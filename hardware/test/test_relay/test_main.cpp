// On-device tests for the relay protocol: pio test -e field
#include <Arduino.h>
#include <string.h>
#include <unity.h>

#include "relay.h"

using namespace relay;

static const uint8_t KEY[32] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
                                17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32};
static uint8_t tx[3000], env[ENV_MAX], pt[ENV_MAX], frame[FRAME_MAX];
static Reassembler rx;

static size_t make_env(size_t n, uint64_t ctr) {
  for (size_t i = 0; i < n; i++) tx[i] = (uint8_t)(i * 7);
  return seal(KEY, 42, ctr, tx, n, env);
}

void test_seal_open_roundtrip() {
  size_t e = make_env(2600, 0x100000001ULL);  // ~ ML-DSA-44 signed tx
  TEST_ASSERT_EQUAL(2600 + 26, e);
  uint16_t hub;
  uint64_t ctr;
  TEST_ASSERT_TRUE(peek(env, e, &hub, &ctr));
  TEST_ASSERT_EQUAL(42, hub);
  TEST_ASSERT_TRUE(ctr == 0x100000001ULL);
  TEST_ASSERT_EQUAL(2600, open(KEY, env, e, pt));
  TEST_ASSERT_EQUAL_MEMORY(tx, pt, 2600);
}

void test_tamper_rejected() {
  size_t e = make_env(100, 5);
  env[20] ^= 1;
  TEST_ASSERT_EQUAL(-1, open(KEY, env, e, pt));
  env[20] ^= 1;
  env[3] ^= 1;  // counter is authenticated too
  TEST_ASSERT_EQUAL(-1, open(KEY, env, e, pt));
  uint8_t bad[32] = {0};
  env[3] ^= 1;
  TEST_ASSERT_EQUAL(-1, open(bad, env, e, pt));
}

void test_fragment_reassemble_with_dups_and_reorder() {
  size_t e = make_env(2600, 9);
  size_t n = frag_count(e);
  TEST_ASSERT_EQUAL(98, n);
  size_t done = 0;
  for (size_t i = n; i-- > 0;) {  // reverse order, each frame twice
    size_t fl = make_frame(7, env, e, i, frame);
    done |= rx.push(frame, fl);
    done |= rx.push(frame, fl);
  }
  TEST_ASSERT_EQUAL(e, done);
  TEST_ASSERT_EQUAL_MEMORY(env, rx.buf, e);
}

void test_partial_message_dropped_on_new_msg() {
  size_t e = make_env(500, 10);
  size_t fl = make_frame(1, env, e, 0, frame);
  TEST_ASSERT_EQUAL(0, rx.push(frame, fl));  // msg 1 never finishes
  size_t done = 0;
  for (size_t i = 0; i < frag_count(e); i++) done = rx.push(frame, make_frame(2, env, e, i, frame));
  TEST_ASSERT_EQUAL(e, done);
}

void test_ack() {
  uint8_t a[ACK_LEN];
  make_ack(KEY, 42, 77, 3, ST_OK, a);
  TEST_ASSERT_EQUAL(ST_OK, check_ack(KEY, 42, 77, 3, a, ACK_LEN));
  TEST_ASSERT_EQUAL(-1, check_ack(KEY, 42, 78, 3, a, ACK_LEN));  // ack for another message counter
  a[3] = ST_REJECTED;                                            // forged status
  TEST_ASSERT_EQUAL(-1, check_ack(KEY, 42, 77, 3, a, ACK_LEN));
}

void test_max_size() {
  static uint8_t big[TX_MAX + 1];
  TEST_ASSERT_EQUAL(0, seal(KEY, 1, 1, big, TX_MAX + 1, env));
  TEST_ASSERT_EQUAL(ENV_MAX, seal(KEY, 1, 1, big, TX_MAX, env));
  TEST_ASSERT_EQUAL(MAX_FRAGS, frag_count(ENV_MAX));
}

void test_segment_header() {
  uint8_t b[SEG_HDR];
  put_seg(b, {0xA1B2C3D4, 14, 15});
  SegHdr h;
  TEST_ASSERT_TRUE(get_seg(b, SEG_HDR, &h));
  TEST_ASSERT_TRUE(h.xfer == 0xA1B2C3D4);
  TEST_ASSERT_EQUAL(14, h.idx);
  TEST_ASSERT_EQUAL(15, h.total);
  put_seg(b, {1, 15, 15});  // idx out of range
  TEST_ASSERT_FALSE(get_seg(b, SEG_HDR, &h));
  TEST_ASSERT_EQUAL(1, seg_count(SEG_DATA));
  TEST_ASSERT_EQUAL(2, seg_count(SEG_DATA + 1));
  TEST_ASSERT_EQUAL(39, seg_count(PACKET_MAX));
}

void setup() {
  delay(2000);
  UNITY_BEGIN();
  RUN_TEST(test_seal_open_roundtrip);
  RUN_TEST(test_tamper_rejected);
  RUN_TEST(test_fragment_reassemble_with_dups_and_reorder);
  RUN_TEST(test_partial_message_dropped_on_new_msg);
  RUN_TEST(test_ack);
  RUN_TEST(test_max_size);
  RUN_TEST(test_segment_header);
  UNITY_END();
}
void loop() {}
