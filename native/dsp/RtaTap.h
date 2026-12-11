#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>

namespace arsonplay::dsp {
// Single render producer, single non-RT analysis consumer. A full mailbox
// drops subsequent analysis frames, never audio. No queue or wait in render.
class RtaTap {
public:
    static constexpr unsigned size = 4096, bins = 96;
    static_assert(std::atomic<int>::is_always_lock_free);
    static_assert(std::atomic<bool>::is_always_lock_free);
    struct Snapshot { std::array<float,size> l{},r{}; int token=0; unsigned rate=48000; };
    void request(int token) noexcept { requested.store(token,std::memory_order_release); }
    int target() const noexcept { return (requested.load(std::memory_order_acquire)&255)-1; }
    void push(int channel,unsigned rate,const float* l,const float* r,unsigned count) noexcept {
        const int token=requested.load(std::memory_order_acquire);
        if ((token&255)!=channel+1 || ready.load(std::memory_order_acquire)) return;
        if (token!=frame.token || rate!=frame.rate) { frame.token=token;frame.rate=rate;used=0; }
        const unsigned take=std::min(count,size-used);
        for(unsigned i=0;i<take;++i) {
            frame.l[used+i]=l&&std::isfinite(l[i])?l[i]:0.f;
            frame.r[used+i]=r&&std::isfinite(r[i])?r[i]:0.f;
        }
        used+=take;
        if(used==size){used=0;ready.store(true,std::memory_order_release);}
    }
    bool take(int token,Snapshot& out) noexcept {
        // A queued obsolete consumer must not drain the new request's frame.
        if(requested.load(std::memory_order_acquire)!=token ||
            !ready.load(std::memory_order_acquire))return false;
        const bool match=frame.token==token;
        if(match)out=frame;
        ready.store(false,std::memory_order_release);
        return match && requested.load(std::memory_order_acquire)==token;
    }
private:
    std::atomic<int> requested{0};
    std::atomic<bool> ready{false};
    Snapshot frame{};
    unsigned used=0;
};
// Non-RT only: precomputed Hann window/twiddles, stereo power (not L+R),
// peak-bin display on a log axis, calibrated to dBFS sine amplitude.
class RtaAnalyzer {
    static constexpr unsigned N=RtaTap::size;
    static constexpr double pi=3.14159265358979323846;
    std::array<float,N> window{},re{},im{};
    std::array<float,N/2> co{},si{};
    std::array<float,N/2+1> power{};
    float norm=0;
    void transform(const std::array<float,N>& data) noexcept {
        for(unsigned i=0,j=0;i<N;++i){
            re[j]=data[i]*window[i];im[j]=0;
            unsigned bit=N>>1;while(bit&&(j&bit)){j^=bit;bit>>=1;}j^=bit;
        }
        for(unsigned len=2;len<=N;len<<=1){
            unsigned half=len/2,step=N/len;
            for(unsigned i=0;i<N;i+=len)for(unsigned j=0;j<half;++j){
                unsigned a=i+j,b=a+half,k=j*step;
                float x=re[b]*co[k]-im[b]*si[k],y=re[b]*si[k]+im[b]*co[k];
                re[b]=re[a]-x;im[b]=im[a]-y;re[a]+=x;im[a]+=y;
            }
        }
        for(unsigned i=0;i<=N/2;++i)power[i]+=(re[i]*re[i]+im[i]*im[i])*norm;
    }
public:
    RtaAnalyzer() noexcept {
        float sum=0;
        for(unsigned i=0;i<N;++i){window[i]=float(.5-.5*std::cos(2*pi*i/(N-1)));sum+=window[i];}
        norm=2/(sum*sum); // two channels averaged, one-sided amplitude
        for(unsigned i=0;i<N/2;++i){co[i]=float(std::cos(2*pi*i/N));si[i]=float(-std::sin(2*pi*i/N));}
    }
    void analyze(const RtaTap::Snapshot& s,float* out) noexcept {
        power.fill(0);transform(s.l);transform(s.r);
        const double hzPerBin=double(s.rate)/N;
        for(unsigned i=0;i<RtaTap::bins;++i){
            const double f=20*std::pow(1000.,double(i)/(RtaTap::bins-1));
            if(f>s.rate*.5){out[i]=-120;continue;}
            const double half=std::pow(1000.,.5/(RtaTap::bins-1));
            unsigned lo=std::max(1u,unsigned(std::floor(f/half/hzPerBin)));
            unsigned hi=std::min(N/2,unsigned(std::ceil(f*half/hzPerBin)));
            float peak=0;for(unsigned j=lo;j<=hi;++j)peak=std::max(peak,power[j]);
            out[i]=std::clamp(10.f*std::log10(std::max(peak,1e-12f)),-120.f,24.f);
        }
    }
};
}
