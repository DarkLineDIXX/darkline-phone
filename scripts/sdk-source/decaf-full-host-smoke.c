/* SPDX-License-Identifier: GPL-3.0-only
 * Synthetic host-only roundtrips using the actual built Decaf static archive.
 * No external vectors, accounts, network, or production keys.
 */
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <decaf/sha512.h>
#include <decaf/shake.h>
#include <decaf/ed448.h>
#include <decaf/point_448.h>
#include <decaf/point_255.h>

static void hex(const uint8_t *v, size_t n) {
    for (size_t i=0; i<n; ++i) printf("%02x",(unsigned)v[i]);
    puts("");
}
static int nonzero(const uint8_t *v, size_t n) {
    uint8_t accum=0;
    for (size_t i=0;i<n;++i) accum |= v[i];
    return accum!=0;
}
int main(void) {
    uint8_t input[1024], hash[64];
    for(size_t i=0;i<sizeof input;++i) input[i]=(uint8_t)((i*37u+11u)&255u);
    decaf_sha512_hash(hash,sizeof hash,input,sizeof input);hex(hash,sizeof hash);
    decaf_shake256_hash(hash,sizeof hash,input,sizeof input);hex(hash,sizeof hash);

    uint8_t secret[DECAF_EDDSA_448_PRIVATE_BYTES],pub[DECAF_EDDSA_448_PUBLIC_BYTES];
    uint8_t sig[DECAF_EDDSA_448_SIGNATURE_BYTES],ctx[]="DarkLine synthetic test";
    for(size_t i=0;i<sizeof secret;++i) secret[i]=(uint8_t)(i*19u+3u);
    decaf_eddsa_448_keypair_t pair;
    decaf_ed448_derive_keypair(pair,secret);
    decaf_ed448_keypair_extract_public_key(pub,pair);
    decaf_ed448_keypair_sign(sig,pair,input,sizeof input,0,ctx,sizeof ctx-1);
    if(decaf_ed448_verify(sig,pub,input,sizeof input,0,ctx,sizeof ctx-1)!=DECAF_SUCCESS)return 2;
    input[0]^=1;
    if(decaf_ed448_verify(sig,pub,input,sizeof input,0,ctx,sizeof ctx-1)==DECAF_SUCCESS)return 3;
    decaf_ed448_keypair_destroy(pair);decaf_bzero(secret,sizeof secret);

    uint8_t a448[DECAF_X448_PRIVATE_BYTES],b448[DECAF_X448_PRIVATE_BYTES];
    uint8_t p448[DECAF_X448_PUBLIC_BYTES],q448[DECAF_X448_PUBLIC_BYTES],s448[DECAF_X448_PUBLIC_BYTES],t448[DECAF_X448_PUBLIC_BYTES];
    for(size_t i=0;i<sizeof a448;++i){a448[i]=(uint8_t)(13u*i+1u);b448[i]=(uint8_t)(31u*i+7u);}
    decaf_x448_derive_public_key(p448,a448);decaf_x448_derive_public_key(q448,b448);
    if(decaf_x448(s448,q448,a448)!=DECAF_SUCCESS || decaf_x448(t448,p448,b448)!=DECAF_SUCCESS || memcmp(s448,t448,sizeof s448) || !nonzero(s448,sizeof s448))return 4;
    decaf_bzero(a448,sizeof a448);decaf_bzero(b448,sizeof b448);decaf_bzero(s448,sizeof s448);decaf_bzero(t448,sizeof t448);

    uint8_t a255[DECAF_X25519_PRIVATE_BYTES],b255[DECAF_X25519_PRIVATE_BYTES];
    uint8_t p255[DECAF_X25519_PUBLIC_BYTES],q255[DECAF_X25519_PUBLIC_BYTES],s255[DECAF_X25519_PUBLIC_BYTES],t255[DECAF_X25519_PUBLIC_BYTES];
    for(size_t i=0;i<sizeof a255;++i){a255[i]=(uint8_t)(11u*i+3u);b255[i]=(uint8_t)(17u*i+5u);}
    decaf_x25519_derive_public_key(p255,a255);decaf_x25519_derive_public_key(q255,b255);
    if(decaf_x25519(s255,q255,a255)!=DECAF_SUCCESS || decaf_x25519(t255,p255,b255)!=DECAF_SUCCESS || memcmp(s255,t255,sizeof s255) || !nonzero(s255,sizeof s255))return 5;
    decaf_bzero(a255,sizeof a255);decaf_bzero(b255,sizeof b255);decaf_bzero(s255,sizeof s255);decaf_bzero(t255,sizeof t255);
    puts("Ed448 sign/verify+tamperejection; X448 and X25519 agreement PASS");
    return 0;
}
