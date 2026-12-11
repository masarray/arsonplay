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
    // A quarter-rate sine at 45 degrees has a +3 dB inter-sample peak
    // relative to its stored samples. Coherent reconstruction checks it.
    for (unsigned rate : {44100u, 48000u, 96000u}) {
        arsonplay::dsp::StereoPeakLimiter samplePeak, truePeak;
        samplePeak.prepare(rate);
        truePeak.prepare(rate);
        samplePeak.set(true, -1.f, 120.f);
        truePeak.set(true, -1.f, 120.f, true);
        double samplePeakSquares=0, truePeakSquares=0;
        for (int i=0;i<12000;++i) {
            const float dry=.83f*std::sin(1.5707963267948966*i+.7853981633974483);
            float sl=dry, sr=-dry*.5f, tl=dry, tr=-dry*.5f;
            // Increase the fixture amplitude without exceeding the sample ceiling.
            sl*=1.44f; sr*=1.44f; tl*=1.44f; tr*=1.44f;
            samplePeak.process(sl,sr); truePeak.process(tl,tr);
            if(i>11600){
                samplePeakSquares+=sl*sl; truePeakSquares+=tl*tl;
                assert(std::abs(tr+.5f*tl)<.00001f);
            }
        }
        const double sampleReconstructed=std::sqrt(2*samplePeakSquares/399);
        const double trueReconstructed=std::sqrt(2*truePeakSquares/399);
        assert(sampleReconstructed>1.15 && trueReconstructed<.89126 && trueReconstructed>.80);
    }
    std::cout<<"MAIN DSP: flat bypass, linked ceiling, release, compressor and PEQ PASS\n";
}
