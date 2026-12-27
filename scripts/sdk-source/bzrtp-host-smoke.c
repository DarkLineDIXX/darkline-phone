/* SPDX-License-Identifier: GPL-3.0-only
 * Synthetic local context/SQLite lifecycle smoke, no network or external vectors. */
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sqlite3.h>
#include <bzrtp/bzrtp.h>
int main(void) {
    const uint32_t ssrc = UINT32_C(0x1234abcd);
    sqlite3 *db = NULL;
    assert(sqlite3_open(":memory:",&db)==SQLITE_OK && db);
    int status=bzrtp_initCache_lock(db,NULL);
    assert(status==0 || status==BZRTP_CACHE_SETUP);
    assert(bzrtp_initCache_lock(db,NULL)==0);
    bzrtpContext_t *ctx = bzrtp_createBzrtpContext();
    assert(ctx);
    status=bzrtp_setZIDCache_lock(ctx,db,"sip:local@example.invalid","sip:peer@example.invalid",NULL);
    assert(status==0 || status==BZRTP_CACHE_SETUP);
    assert(bzrtp_initBzrtpContext(ctx,ssrc)==0);
    assert(bzrtp_getChannelStatus(ctx,ssrc)==BZRTP_CHANNEL_INITIALISED);
    uint8_t hash[128]={0};
    assert(bzrtp_getSelfHelloHash(ctx,ssrc,hash,sizeof(hash))==0);
    assert(strlen((const char *)hash)>=64 && strlen((const char *)hash)<sizeof(hash));
    uint8_t algorithms[7]={0};
    unsigned count=bzrtp_getSupportedCryptoTypes(ctx,ZRTP_HASH_TYPE,algorithms);
    assert(count>0 && count<=7);
    assert(bzrtp_set_MTU(ctx,1200)==0);
    assert(bzrtp_get_MTU(ctx)==1200);
    assert(bzrtp_destroyBzrtpContext(ctx,ssrc)==0);
    assert(sqlite3_close(db)==SQLITE_OK);
    puts("Pinned BZRTP synthetic context + in-memory SQLite smoke PASS");
    return 0;
}
