#pragma once
#include "PcmSource.h"
#include <array>
#include <algorithm>
#include <cmath>
namespace arsonplay::dsp {
// Conventional console sends, bounded delay storage; no callback allocation.
class ConsoleSends {
    static constexpr unsigned capacity=65536, mask=capacity-1;
    struct Delay {
        std::array<StereoFrame,capacity> ring{};
        unsigned pos=0;
        StereoFrame tap(unsigned n)const noexcept{return ring[(pos-n)&mask];}
        void write(StereoFrame f) noexcept {ring[pos]=f;pos=(pos+1)&mask;}
    };
    std::array<Delay,4> delays{};
    std::array<float,8> gain{};
    std::array<unsigned,4> length{};
    unsigned phase=0,period=1,depth=1;
public:
    void prepare(unsigned rate) noexcept {
        for(auto& d:delays){d.ring.fill({});d.pos=0;}
        const float sec[]={.071f,.25f,.031f,.018f};
        for(unsigned i=0;i<4;++i)length[i]=std::clamp(unsigned(rate*sec[i]),1u,capacity-2);
        period=std::max(2u,rate*3u);depth=std::max(1u,rate/500u);phase=0;gain.fill(0);
    }
    void process(const std::array<StereoFrame,8>& in,const float* targets,
                 std::array<StereoFrame,8>& out) noexcept {
        for(unsigned b=0;b<8;++b)gain[b]+=(targets[b]-gain[b])*.006f;
        for(unsigned b=0;b<4;++b)out[b]={in[b].left*gain[b],in[b].right*gain[b]};
        for(unsigned b=0;b<4;++b){
            auto& d=delays[b];const auto x=in[b+4];
            const float delay=b==3?std::clamp(float(length[b])+float(phase<period/2?phase:period-phase)*float(depth)/float(period/2),1.f,float(capacity-2)):float(length[b]);
            const unsigned len=static_cast<unsigned>(delay);
            auto wet=d.tap(len);
            if(b==3){const auto next=d.tap(len+1);const auto frac=delay-float(len);wet.left+=(next.left-wet.left)*frac;wet.right+=(next.right-wet.right)*frac;}
            if(b==0||b==2){
                const auto early=d.tap(std::max(1u,len/2));
                wet={wet.left*.65f+early.right*.35f,wet.right*.65f+early.left*.35f};
            }
            const float feedback=b==0?.55f:b==1?.38f:b==2?.29f:0.f;
            d.write({std::clamp(x.left+wet.right*feedback,-4.f,4.f),
                     std::clamp(x.right+wet.left*feedback,-4.f,4.f)});
            out[b+4]={wet.left*gain[b+4],wet.right*gain[b+4]};
        }
        if(++phase>=period)phase=0;
    }
};
}
