#include "rnnoise.h"
#include <stdio.h>
int main(void) {
 if(rnnoise_get_frame_size() != 480 || rnnoise_get_size() <= 0) return 1;
 DenoiseState* st = rnnoise_create(NULL);
 if (!st) return 2;
 rnnoise_destroy(st);
 puts("RNNoise pinned model: 480-sample frame, model initialization and cleanup PASS");
 return 0;
}
