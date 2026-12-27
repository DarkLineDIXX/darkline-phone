/* Original synthetic diagnostic; no music, test vector asset, or saved audio. */
#include <opus.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>

int main(void) {
    int err = 0;
    const int n = 960;
    opus_int16 pcm[960], decoded[960];
    unsigned char packet[1275];
    OpusEncoder *enc = opus_encoder_create(48000, 1, OPUS_APPLICATION_VOIP, &err);
    if (!enc || err != OPUS_OK) return 1;
    OpusDecoder *dec = opus_decoder_create(48000, 1, &err);
    if (!dec || err != OPUS_OK) { opus_encoder_destroy(enc); return 2; }
    if (opus_encoder_ctl(enc, OPUS_SET_BITRATE(24000)) != OPUS_OK) return 3;
    long long energy = 0;
    for (int f=0; f<20; ++f) {
        for (int i=0; i<n; ++i) {
            pcm[i]=(opus_int16)(4000.0*sin(6.283185307179586*440.0*(f*n+i)/48000.0));
        }
        int bytes=opus_encode(enc,pcm,n,packet,(opus_int32)sizeof(packet));
        if (bytes <= 0 || opus_packet_get_nb_samples(packet,bytes,48000)!=n) return 4;
        if (opus_decode(dec,packet,bytes,decoded,n,0)!=n) return 5;
        for (int i=0; i<n; ++i) energy+=(long long)decoded[i]*decoded[i];
    }
    if (energy < 1000000 || opus_decode(dec,NULL,0,decoded,n,0)!=n) return 6;
    opus_encoder_destroy(enc);
    opus_decoder_destroy(dec);
    printf("Opus host smoke PASS (%s)\n",opus_get_version_string());
    return 0;
}
