#include "../dsp/MainBusEffects.h"
#include <cassert>
#include <cmath>
#include <iostream>
using namespace arsonplay::dsp;
int main(){
    MainBusEffects bus;bus.prepare(48000);
    float p[MainBusEffects::controls]={1,0,100,0,1,1000,0,1,8000,0,1,0,-18,4,10,120,0,0,-1,120};
    bus.set(p);float l=.3f,r=-.2f;bus.processPreFader(&l,&r,1);bus.limit(l,r);assert(l==.3f&&r==-.2f);
    p[17]=1;bus.set(p);l=2.f;r=1.f;bus.limit(l,r);assert(l<=.891251f&&std::abs(r/l-.5f)<1e-6f);
    float g=bus.limiterGain();for(int i=0;i<4800;++i){l=.01f;r=.02f;bus.limit(l,r);}assert(bus.limiterGain()>g&&bus.limiterGain()<1.f);
    p[17]=0;bus.set(p);l=.3f;r=-.2f;bus.limit(l,r);assert(l==.3f&&r==-.2f);
    p[11]=1;bus.set(p);for(int i=0;i<48000;++i){l=r=.8f;bus.processPreFader(&l,&r,1);}assert(bus.compressorReductionDb()>5.f&&l<.5f&&l==r);
    p[11]=0;p[1]=1;p[6]=6;bus.set(p);double in=0,out=0;for(int i=0;i<24000;++i){l=r=.1f*std::sin(2*3.141592653589793*1000*i/48000);if(i>12000)in+=l*l;bus.processPreFader(&l,&r,1);if(i>12000)out+=l*l;}assert(out/in>3.5&&out/in<4.5);
    std::cout<<"MAIN DSP: flat bypass, linked ceiling, release, compressor and PEQ PASS\n";
}
