#pragma once
#include "ChannelEffects.h"
#include "enhancer/Core.h"

namespace arsonplay::dsp {
// Stereo linked. Sample mode is zero-delay. True Peak mode adds a
// 4x inter-sample detector and 32 samples of lookahead.
class StereoPeakLimiter {
    double rate_ = 48000;
    float ceiling_ = .89125094f, release_ = 0.f, gain_ = 1.f;
    bool enabled_ = false;
    bool intersample_ = false;
    static constexpr unsigned taps = 16, delay = 32, capacity = 64, mask = capacity - 1;
    std::array<std::array<float, taps>, 3> phases_{};
    std::array<std::array<float, 2>, capacity> audio_{};
    unsigned position_ = 0, hold_ = 0;
public:
    void prepare(double rate) noexcept {
        rate_ = std::clamp(rate,8000.0,384000.0);
        gain_=1.f; enabled_=false; intersample_=false;
        resetDelay();
        constexpr double pi = 3.14159265358979323846;
        for (unsigned phase = 0; phase < phases_.size(); ++phase) {
            double sum = 0;
            for (unsigned i = 0; i < taps; ++i) {
                const double x = float(i) - 8.0 + (phase + 1.0) * .25;
                const double sinc = std::sin(pi * x) / (pi * x);
                const double window = .5 + .5 * std::cos(pi * x / 8);
                phases_[phase][i] = static_cast<float>(sinc * window);
                sum += phases_[phase][i];
            }
            for (float& value : phases_[phase]) value = static_cast<float>(value / sum);
        }
    }
    void set(bool enabled, float ceilingDb, float releaseMs, bool intersample = false) noexcept {
        if (enabled_ != enabled || intersample_ != intersample) resetDelay();
        enabled_=enabled;
        intersample_=intersample;
        ceiling_=std::pow(10.f,detail::finite(ceilingDb,-1,-24,0)*.05f);
        release_=static_cast<float>(-std::expm1(-1000.0/(rate_*detail::finite(releaseMs,120,10,1000))));
        if(!enabled_)gain_=1.f;
    }
    void process(float& l,float& r) noexcept {
        if(!std::isfinite(l))l=0.f;
        if(!std::isfinite(r))r=0.f;
        if(!enabled_)return;
        float peak=std::max(std::abs(l),std::abs(r));
        if (intersample_) {
            audio_[position_] = {l, r};
            for (const auto& phase : phases_) {
                float left = 0.f, right = 0.f;
                for (unsigned i = 0; i < taps; ++i) {
                    const auto& frame = audio_[(position_ - i) & mask];
                    left += frame[0] * phase[i];
                    right += frame[1] * phase[i];
                }
                peak = std::max({peak, std::abs(left), std::abs(right)});
            }
            const auto& delayed = audio_[(position_ - delay) & mask];
            l = delayed[0]; r = delayed[1];
            position_ = (position_ + 1) & mask;
        }
        // Allow margin for the finite reconstruction filter and gain motion.
        const float ceiling = intersample_ ? ceiling_ * .9885531f : ceiling_;
        const float required = peak > ceiling ? ceiling / peak : 1.f;
        if (intersample_ && required <= gain_ && required < 1.f) hold_ = delay + taps;
        if (hold_ > 0) {
            --hold_;
            gain_ = std::min(gain_, required);
        } else gain_ = std::min(required, gain_ + (1.f - gain_) * release_);
        l*=gain_;r*=gain_;
    }
    float linearGain() const noexcept {return gain_;}
private:
    void resetDelay() noexcept {
        audio_.fill({});
        hold_ = position_ = 0;
    }
};
// Canonical master snapshot: gain, EQ enable + 9 values, comp enable + 5,
// limiter enable/ceiling/release. DSP state owned exclusively by render.
class MainBusEffects {
public:
    static constexpr int controls=20;
    void prepare(double rate) noexcept {
        eq_.prepare(rate);comp_.prepare(rate);lim_.prepare(rate);
        previous_.fill(0.f); previousUpper_.fill(0.f); fresh_=true;
        enhancerReady_=enhancer_.prepare(rate,2,EnhancerParameters::neutral());
        enhancerActive_=false;
        enhancerFade_=0;
        enhancerRamp_=enhancerReady_?static_cast<unsigned>(std::ceil(rate*.022)):0;
        previousEnhancer_.fill(0.f);
    }
    void set(const float* p, const float* tone = nullptr, bool truePeak = false, const float* upper = nullptr, unsigned upperCount = 1) noexcept {
        const auto count = std::min<unsigned>(upperCount, previousUpper_.size() / 3);
        const bool upperChanged = upper && !std::equal(upper, upper + count * 3, previousUpper_.begin());
        const bool toneChanged = tone && !std::equal(tone, tone + 5, previousTone_.begin());
        if (fresh_ || toneChanged || upperChanged || !std::equal(p+1,p+11,previous_.data()+1)) eq_.set(p[1]>.5f,p+2,tone,upper,count);
        if (upperChanged) std::copy_n(upper, count * 3, previousUpper_.begin());
        if (toneChanged) std::copy_n(tone, 5, previousTone_.begin());
        if(fresh_||!std::equal(p+11,p+17,previous_.data()+11))comp_.set(p[11]>.5f,p+12);
        if(fresh_||truePeak!=truePeak_||!std::equal(p+17,p+20,previous_.data()+17))
            lim_.set(p[17]>.5f,p[18],p[19],truePeak);
        truePeak_=truePeak;
        std::copy_n(p,controls,previous_.data());fresh_=false;
    }
    void setEnhancer(const float* settings) noexcept {
        if (!enhancerReady_ || std::equal(settings,settings+9,previousEnhancer_.begin())) return;
        const bool enabled=settings[0]>.5f;
        if (enabled || enhancerActive_) {
            const auto p=enabled ? EnhancerParameters{settings[1],settings[2],settings[3],
                settings[4],settings[5],settings[6],settings[7]>.5f} : EnhancerParameters::neutral();
            armix::builtin_fx::enhancer::Core::PreparedTargets targets;
            if (armix::builtin_fx::enhancer::Core::prepareTargets(p,enabled?settings[8]:1.f,targets))
                enhancer_.applyPrepared(targets);
        }
        if (enabled != enhancerActive_) enhancerFade_=enhancerRamp_;
        enhancerActive_=enabled;
        std::copy_n(settings,9,previousEnhancer_.begin());
    }
    void processPreFader(float* l,float* r,int n) noexcept {
        eq_.process(l,r,n);comp_.process(l,r,n);
        if (enhancerActive_) {
            enhancer_.process(l,r,static_cast<unsigned>(n));
        } else if (enhancerFade_) {
            const auto tail=std::min(enhancerFade_,static_cast<unsigned>(n));
            enhancer_.process(l,r,tail);
            enhancerFade_-=tail;
        }
    }
    void limit(float& l,float& r) noexcept {lim_.process(l,r);}
    float compressorReductionDb() const noexcept {return comp_.reductionDb();}
    float limiterGain() const noexcept {return lim_.linearGain();}
private:
    using EnhancerParameters=armix::builtin_fx::enhancer::Parameters;
    armix::builtin_fx::enhancer::Core enhancer_;
    std::array<float,9> previousEnhancer_{};
    unsigned enhancerRamp_=0,enhancerFade_=0;
    bool enhancerReady_=false,enhancerActive_=false;
    StereoEq eq_;
    StereoCompressor comp_;
    StereoPeakLimiter lim_;
    std::array<float,controls> previous_{};
    std::array<float,18> previousUpper_{};
    std::array<float,5> previousTone_{};
    bool fresh_=true, truePeak_=false;
};
}
