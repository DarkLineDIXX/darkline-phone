/* Original synthetic host-only SRTP smoke; no external packet captures or media. */
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "srtp.h"

#define CHECK(expr) do { if (!(expr)) { fprintf(stderr, "FAIL at line %d: %s\n", __LINE__, #expr); goto cleanup; } } while (0)

int main(void)
{
    int result = 1, length = 0, replay_length = 0, tampered_length = 0;
    int initialized = 0;
    srtp_t sender = NULL, receiver = NULL;
    srtp_policy_t policy;
    /* Public synthetic, non-secret key for a local in-memory exercise only. */
    unsigned char key[30];
    union { uint32_t align; unsigned char bytes[256]; } packet, replay, tampered;
    const unsigned char plain[] = {
        0x80, 0x60, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x13, 0x57, 0x24, 0x68,
        0x37, 0x19, 0xA6, 0x52, 0x00, 0x00, 0xE1, 0x6D
    };
    memset(&policy, 0, sizeof policy);
    for (size_t i=0; i<sizeof key; ++i) key[i] = (unsigned char) (i * 7 + 9);
    CHECK(srtp_init() == srtp_err_status_ok);
    initialized = 1;
    CHECK(strstr(srtp_get_version_string(), "2.7.0") != NULL);
    srtp_crypto_policy_set_rtp_default(&policy.rtp);
    srtp_crypto_policy_set_rtcp_default(&policy.rtcp);
    policy.ssrc.type = ssrc_specific;
    policy.ssrc.value = UINT32_C(0x13572468);
    policy.key = key;
    policy.window_size = 128;
    policy.allow_repeat_tx = 0;
    policy.next = NULL;
    CHECK(srtp_create(&sender, &policy) == srtp_err_status_ok);
    CHECK(srtp_create(&receiver, &policy) == srtp_err_status_ok);
    memset(&packet, 0, sizeof packet);
    memcpy(packet.bytes, plain, sizeof plain);
    length = (int) sizeof plain;
    CHECK(srtp_protect(sender, packet.bytes, &length) == srtp_err_status_ok);
    CHECK(length > (int) sizeof plain && length < (int) sizeof packet.bytes);
    CHECK(memcmp(packet.bytes + 12, plain + 12, sizeof plain - 12) != 0);
    memcpy(replay.bytes, packet.bytes, (size_t) length);
    replay_length = length;
    memcpy(tampered.bytes, packet.bytes, (size_t) length);
    tampered_length = length;
    tampered.bytes[tampered_length - 1] ^= 1;
    CHECK(srtp_unprotect(receiver, tampered.bytes, &tampered_length) == srtp_err_status_auth_fail);
    CHECK(srtp_unprotect(receiver, packet.bytes, &length) == srtp_err_status_ok);
    CHECK(length == (int) sizeof plain && memcmp(packet.bytes, plain, sizeof plain) == 0);
    {
        srtp_err_status_t duplicate = srtp_unprotect(receiver, replay.bytes, &replay_length);
        CHECK(duplicate == srtp_err_status_replay_fail || duplicate == srtp_err_status_replay_old);
    }
    printf("libSRTP %s host protected packet/authentication/replay smoke PASS\n", srtp_get_version_string());
    result = 0;
cleanup:
    if (sender != NULL) srtp_dealloc(sender);
    if (receiver != NULL) srtp_dealloc(receiver);
    if (initialized) srtp_shutdown();
    return result;
}
