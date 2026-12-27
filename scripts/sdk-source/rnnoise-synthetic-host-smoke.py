#!/usr/bin/env python3
"""Exercise exact host RNNoise library with invented numeric nonmusical signals, in memory only."""
import argparse, pathlib, subprocess, tempfile
C=r'''
#include "rnnoise.h"
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
static uint32_t state=0x76543210;
static float noise(void) {
    state=1664525u*state+1013904223u;
    return ((float)(state>>8)/16777215.0f*2.0f-1.0f)*2400.0f;
}
static void require(int ok,const char *name) {
    if(!ok){fprintf(stderr,"FAIL %s\n",name);exit(1);}
}
static double run(int scenario) {
    float in[480],out[480]; double before=0,after=0;
    DenoiseState *st=rnnoise_create(NULL);require(st!=NULL,"default model create");
    for(int frame=0;frame<120;frame++) {
        for(int i=0;i<480;i++) {
            double t=(frame*480+i)/48000.0;
            /* Stationary pseudorandom noise; optional synthetic voiced pulse,
               not a melody, recording, or claimed human speech sample. */
            if(scenario==0)in[i]=0;
            else if(scenario==1)in[i]=noise();
            else{
                double env=0.55+0.35*sin(2.0*3.141592653589793*3*t);
                double a=2.0*3.141592653589793*173*t;
                in[i]=(float)(env*(4700*sin(a)+2100*sin(2*a)+1000*sin(3*a)))+noise();
            }
        }
        float prob=rnnoise_process_frame(st,out,in);
        require(isfinite(prob)&&prob>=-0.001f&&prob<=1.001f,"finite voice probability");
        for(int i=0;i<480;i++) {
            require(isfinite(out[i]),"finite output");
            require(fabsf(out[i])<32768.0f,"unexpected clipping during ordinary test");
            if(frame>=40){before+=(double)in[i]*in[i];after+=(double)out[i]*out[i];}
        }
    }
    rnnoise_destroy(st);
    if(scenario==0){require(after<1.0,"silence stays silent");return 0;}
    require(before>0,"nonzero input");
    return 10*log10((after+1e-30)/(before+1e-30));
}
int main(void){
    require(rnnoise_get_frame_size()==480,"48 kHz 10ms frame size");
    run(0);
    double n=run(1),v=run(2);
    printf("Synthetic noise-only output/input energy: %.3f dB\n",n);
    printf("Synthetic voiced surrogate output/input energy: %.3f dB (diagnostic only)\n",v);
    require(n < -1.0,"stationary numeric noise attenuation");
    puts("RNNoise synthetic host smoke PASS (no voice intelligibility claim)");
    return 0;
}
'''
def main():
    a=argparse.ArgumentParser(description=__doc__)
    a.add_argument("--archive",type=pathlib.Path,required=True)
    a.add_argument("--include",type=pathlib.Path,required=True)
    a.add_argument("--cc",default="cc")
    x=a.parse_args();assert x.archive.is_file() and not x.archive.is_symlink() and x.include.is_dir()
    with tempfile.TemporaryDirectory(prefix="rnnoise-synthetic-host-") as work:
        p=pathlib.Path(work); (p/"smoke.c").write_text(C)
        subprocess.run([x.cc,"-std=c99","-O2","-Wall","-Wextra","-Werror","-I",str(x.include.absolute()),str(p/"smoke.c"),str(x.archive.absolute()),"-lm","-o",str(p/"smoke")],check=True)
        subprocess.run([str(p/"smoke")],check=True,timeout=120)
if __name__=="__main__":main()
