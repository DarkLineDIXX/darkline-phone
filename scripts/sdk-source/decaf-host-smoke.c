/* SPDX-License-Identifier: GPL-3.0-only
 * Original synthetic host smoke for the reviewed vendor hash subset only.
 * No external test vectors or fixtures. Compare output against independent hashlib.
 */
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <decaf/sha512.h>

int main(void) {
    uint8_t input[1024], single[64], incremental[64];
    for (size_t i=0; i<sizeof input; ++i) input[i] = (uint8_t)((i*37u+11u)&255u);
    decaf_sha512_hash(single,sizeof single,input,sizeof input);
    decaf_sha512_ctx_t ctx;
    decaf_sha512_init(ctx);
    decaf_sha512_update(ctx,input,113);
    decaf_sha512_update(ctx,input+113,265);
    decaf_sha512_update(ctx,input+378,sizeof input-378);
    decaf_sha512_final(ctx,incremental,sizeof incremental);
    if (memcmp(single,incremental,sizeof single)) return 1;
    for (size_t i=0; i<sizeof single; ++i) printf("%02x",(unsigned)single[i]);
    puts("");
    return 0;
}
