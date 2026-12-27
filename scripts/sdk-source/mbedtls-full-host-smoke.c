/* Original local smoke test, restored after cloud storage loss. It exercises
 * public TLS/PSA/DRBG/X509/SHA APIs. No network, certificates or media.
 */
#include <mbedtls/ssl.h>
#include <mbedtls/x509_crt.h>
#include <mbedtls/sha256.h>
#include <mbedtls/ctr_drbg.h>
#include <mbedtls/entropy.h>
#include <psa/crypto.h>
#include <psa/crypto_extra.h>
#include <mbedtls/threading.h>
#include <pthread.h>
#include <stdlib.h>
#include <mbedtls/build_info.h>
#include <stdio.h>
#include <string.h>

static void mutex_init(mbedtls_threading_mutex_t *m) {
    pthread_mutex_t *p=malloc(sizeof *p);
    *m=NULL;
    if (p && pthread_mutex_init(p,NULL)==0) *m=p;
    else free(p);
}
static void mutex_free(mbedtls_threading_mutex_t *m) {
    if (m && *m) {pthread_mutex_destroy((pthread_mutex_t *)*m);free(*m);*m=NULL;}
}
static int mutex_lock(mbedtls_threading_mutex_t *m) {
    return m && *m && pthread_mutex_lock((pthread_mutex_t *)*m)==0?0:MBEDTLS_ERR_THREADING_MUTEX_ERROR;
}
static int mutex_unlock(mbedtls_threading_mutex_t *m) {
    return m && *m && pthread_mutex_unlock((pthread_mutex_t *)*m)==0?0:MBEDTLS_ERR_THREADING_MUTEX_ERROR;
}
int main(void) {
    /* Vendor build enables THREADING_ALT. Initialize proper host mutexes first. */
    mbedtls_threading_set_alt(mutex_init,mutex_free,mutex_lock,mutex_unlock);
    static const unsigned char expected[32]={
        0xba,0x78,0x16,0xbf,0x8f,0x01,0xcf,0xea,0x41,0x41,0x40,0xde,0x5d,0xae,0x22,0x23,
        0xb0,0x03,0x61,0xa3,0x96,0x17,0x7a,0x9c,0xb4,0x10,0xff,0x61,0xf2,0x00,0x15,0xad
    };
    unsigned char out[32];
    mbedtls_ssl_config client,server;
    mbedtls_ssl_context ssl;
    mbedtls_x509_crt crt;
    mbedtls_ctr_drbg_context rng;
    mbedtls_entropy_context entropy;
    mbedtls_ssl_config_init(&client);mbedtls_ssl_config_init(&server);
    mbedtls_ssl_init(&ssl);mbedtls_x509_crt_init(&crt);
    mbedtls_ctr_drbg_init(&rng);mbedtls_entropy_init(&entropy);
    psa_status_t psa_status=psa_crypto_init();
    if (psa_status!=PSA_SUCCESS) fprintf(stderr,"PSA init status: %ld\n",(long)psa_status);
    int rc=psa_status==PSA_SUCCESS?0:-3;
    if (!rc) rc=mbedtls_ctr_drbg_seed(&rng,mbedtls_entropy_func,&entropy,(const unsigned char *)"DarkLine host smoke",19);
    if (!rc) rc=mbedtls_ssl_config_defaults(&client,MBEDTLS_SSL_IS_CLIENT,MBEDTLS_SSL_TRANSPORT_STREAM,MBEDTLS_SSL_PRESET_DEFAULT);
    if (!rc) rc=mbedtls_ssl_config_defaults(&server,MBEDTLS_SSL_IS_SERVER,MBEDTLS_SSL_TRANSPORT_STREAM,MBEDTLS_SSL_PRESET_DEFAULT);
    if (!rc) {
        mbedtls_ssl_conf_rng(&client,mbedtls_ctr_drbg_random,&rng);
        mbedtls_ssl_conf_rng(&server,mbedtls_ctr_drbg_random,&rng);
        rc=mbedtls_ssl_setup(&ssl,&client);
    }
    if (!rc && mbedtls_x509_crt_parse(&crt,(const unsigned char *)"invalid",8)==0) rc=-1;
    if (!rc) rc=mbedtls_sha256((const unsigned char *)"abc",3,out,0);
    if (!rc && memcmp(out,expected,sizeof out)!=0) rc=-2;
    mbedtls_x509_crt_free(&crt);mbedtls_ssl_free(&ssl);
    mbedtls_ssl_config_free(&server);mbedtls_ssl_config_free(&client);
    mbedtls_ctr_drbg_free(&rng);mbedtls_entropy_free(&entropy);
    mbedtls_psa_crypto_free();mbedtls_threading_free_alt();
    if (rc) {fprintf(stderr,"host smoke failed: %d\n",rc);return 1;}
    printf("Mbed TLS %s full static host smoke PASS\n",MBEDTLS_VERSION_STRING);
    return 0;
}
