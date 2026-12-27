/* SPDX-License-Identifier: GPL-3.0-only
 * Original synthetic host smoke: zero PCM and a single impulse, no media files. */
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <speex/speex.h>
#include <speex/speex_echo.h>
#include <speex/speex_preprocess.h>
#include <speex/speex_resampler.h>

int main(void) {
    spx_int16_t input[320] = {0}, decoded[320] = {0};
    char packet[1024] = {0};
    SpeexBits bits;
    void *enc = speex_encoder_init(&speex_nb_mode);
    void *dec = speex_decoder_init(&speex_nb_mode);
    assert(enc && dec);
    int enc_frame = 0, dec_frame = 0;
    assert(speex_encoder_ctl(enc, SPEEX_GET_FRAME_SIZE, &enc_frame) == 0);
    assert(speex_decoder_ctl(dec, SPEEX_GET_FRAME_SIZE, &dec_frame) == 0);
    assert(enc_frame == 160 && dec_frame == enc_frame);
    speex_bits_init(&bits);
    assert(speex_encode_int(enc, input, &bits) >= 0);
    int bytes = speex_bits_write(&bits, packet, sizeof(packet));
    assert(bytes > 0 && bytes <= (int)sizeof(packet));
    speex_bits_reset(&bits);
    speex_bits_read_from(&bits, packet, bytes);
    assert(speex_decode_int(dec, &bits, decoded) == 0);
    speex_bits_destroy(&bits);
    speex_encoder_destroy(enc);
    speex_decoder_destroy(dec);

    int err = -1;
    SpeexResamplerState *rs = speex_resampler_init(1, 8000, 16000, 3, &err);
    assert(rs && err == RESAMPLER_ERR_SUCCESS);
    spx_int16_t output[1024] = {0};
    spx_uint32_t in_len = 320, out_len = 1024;
    assert(speex_resampler_process_int(rs, 0, input, &in_len, output, &out_len) == RESAMPLER_ERR_SUCCESS);
    assert(in_len == 320 && out_len > 0 && out_len <= 640);
    for (spx_uint32_t i = 0; i < out_len; i++) assert(output[i] == 0);
    assert(speex_resampler_reset_mem(rs) == RESAMPLER_ERR_SUCCESS);
    input[150] = 1000; /* isolated synthetic impulse */
    in_len = 320; out_len = 1024;
    memset(output, 0, sizeof(output));
    assert(speex_resampler_process_int(rs, 0, input, &in_len, output, &out_len) == RESAMPLER_ERR_SUCCESS);
    assert(in_len == 320 && out_len > 0);
    int nonzero = 0;
    for (spx_uint32_t i = 0; i < out_len; i++) nonzero |= output[i] != 0;
    assert(nonzero);
    speex_resampler_destroy(rs);

    memset(input, 0, sizeof(input));
    memset(decoded, 0, sizeof(decoded));
    SpeexEchoState *echo = speex_echo_state_init(160, 1024);
    SpeexPreprocessState *pre = speex_preprocess_state_init(160, 8000);
    assert(echo && pre);
    int rate = 8000;
    assert(speex_echo_ctl(echo, SPEEX_ECHO_SET_SAMPLING_RATE, &rate) == 0);
    assert(speex_preprocess_ctl(pre, SPEEX_PREPROCESS_SET_ECHO_STATE, echo) == 0);
    speex_echo_cancellation(echo, input, input, decoded);
    int voice = speex_preprocess_run(pre, decoded);
    assert(voice == 0 || voice == 1);
    speex_preprocess_state_destroy(pre);
    speex_echo_state_destroy(echo);
    puts("Speex pinned host codec+DSP smoke PASS (synthetic zero/impulse PCM)");
    return 0;
}
