/* Original SHA-256 smoke test, uses synthetic text only.
 * Checks published standard SHA-256 digest for "abc", and incremental hashing.
 */
#include <mbedtls/sha256.h>
#include <mbedtls/build_info.h>
#include <stdio.h>
#include <string.h>
int main(void) {
    const unsigned char text[] = "abc";
    const unsigned char expected[32] = {
      0xba,0x78,0x16,0xbf,0x8f,0x01,0xcf,0xea,0x41,0x41,0x40,0xde,0x5d,0xae,0x22,0x23,
      0xb0,0x03,0x61,0xa3,0x96,0x17,0x7a,0x9c,0xb4,0x10,0xff,0x61,0xf2,0x00,0x15,0xad
    };
    unsigned char output[32], streamed[32];
    if (mbedtls_sha256(text, sizeof(text)-1,output,0)!=0 || memcmp(output,expected,32)!=0) return 1;
    mbedtls_sha256_context ctx;
    mbedtls_sha256_init(&ctx);
    int result=mbedtls_sha256_starts(&ctx,0);
    if (!result) result=mbedtls_sha256_update(&ctx,text,1);
    if (!result) result=mbedtls_sha256_update(&ctx,text+1,2);
    if (!result) result=mbedtls_sha256_finish(&ctx,streamed);
    mbedtls_sha256_free(&ctx);
    if (result || memcmp(output,streamed,32)!=0) return 2;
    printf("Mbed TLS %s SHA-256 host smoke PASS\n", MBEDTLS_VERSION_STRING);
    return 0;
}
