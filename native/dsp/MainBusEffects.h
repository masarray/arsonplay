#pragma once
#include "ChannelEffects.h"

namespace arsonplay::dsp {
// A causal, stereo-linked sample-peak limiter. No lookahead, oversampling,
// allocation or extra frame delay. Not a true-peak limiter.
class SamplePeakLimiter {
    double rate_ = 48000;
    float ceiling_ = .89125094f, release_ = 0.f, gain_ = 1.f;
    bool enabled_ = false;
public:
    void prepare(double rate) noexcept {
        rate_ = std::clamp(rate,8000.0,384000.0);
        gain_=1.f; enabled_=false;
    }
    void set(bool enabled, float ceilingDb, float releaseMs) noexcept {
        enabled_=enabled;
        ceiling_=std::pow(10.f,detail::finite(ceilingDb,-1,-24,0)*.05f);
        release_=static_cast<float>(-std::expm1(-1000.0/(rate_*detail::finite(releaseMs,120,10,1000))));
        if(!enabled_)gain_=1.f;
    }
    void process(float& l,float& r) noexcept {
        if(!std::isfinite(l))l=0.f;
        if(!std::isfinite(r))r=0.f;
        if(!enabled_)return;
        const float peak=std::max(std::abs(l),std::abs(r));
        const float required=peak>ceiling_ ? ceiling_/peak:1.f;
        gain_=std::min(required,gain_+(1.f-gain_)*release_);
        l*=gain_;r*=gain_;
    }
    float linearGain() const noexcept {return gain_;}
};
// Canonical master snapshot: gain, EQ enable + 9 values, comp enable + 5,
// limiter enable/ceiling/release. DSP state owned exclusively by render.
class MainBusEffects {
public:
    static constexpr int controls=20;
    void prepare(double rate) noexcept {
        eq_.prepare(rate);comp_.prepare(rate);lim_.prepare(rate);
        previous_.fill(0.f);fresh_=true;
    }
    void set(const float* p) noexcept {
        if(fresh_||!std::equal(p+1,p+11,previous_.data()+1))eq_.set(p[1]>.5f,p+2);
        if(fresh_||!std::equal(p+11,p+17,previous_.data()+11))comp_.set(p[11]>.5f,p+12);
        if(fresh_||!std::equal(p+17,p+20,previous_.data()+17))lim_.set(p[17]>.5f,p[18],p[19]);
        std::copy_n(p,controls,previous_.data());fresh_=false;
    }
    void processPreFader(float* l,float* r,int n) noexcept {
        eq_.process(l,r,n);comp_.process(l,r,n);
    }
    void limit(float& l,float& r) noexcept {lim_.process(l,r);}
    float compressorReductionDb() const noexcept {return comp_.reductionDb();}
    float limiterGain() const noexcept {return lim_.linearGain();}
private:
    StereoEq eq_;
    StereoCompressor comp_;
    SamplePeakLimiter lim_;
    std::array<float,controls> previous_{};
    bool fresh_=true;
};
}
