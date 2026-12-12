// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "Parameters.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
namespace armix::builtin_fx::enhancer {
// Independently authored causal musical residual engine. Audio-thread-owned
// after prepare. No dynamic storage, device, framework or UI dependency.
class Core final {
    struct Biquad {
        float b0=0,b1=0,b2=0,a1=0,a2=0,z1=0,z2=0;
        void band(double fs,double hz,double q) noexcept {
            const double w=6.283185307179586*hz/fs, a=std::sin(w)/(2*q), d=1+a;
            b0=float(a/d); b1=0; b2=-b0; a1=float(-2*std::cos(w)/d); a2=float((1-a)/d); reset();
        }
        void reset() noexcept {z1=z2=0;}
        float tick(float x) noexcept {
            const float y=b0*x+z1;
            z1=b1*x-a1*y+z2; z2=b2*x-a2*y;
            if(!std::isfinite(y)||!std::isfinite(z1)||!std::isfinite(z2)){reset();return 0;}
            // Prevent denormal tails even outside the mixer FTZ scope.
            if(std::abs(z1)<1e-25f)z1=0;
            if(std::abs(z2)<1e-25f)z2=0;
            return y;
        }
    };
    struct Lane {
        Biquad low, body, chest, presence, clarity, air, bassParticle, detailSource, detailParticle;
        void prepare(double fs) noexcept {
            low.band(fs,78,.64); body.band(fs,390,.85); chest.band(fs,205,.87);
            presence.band(fs,1600,.85); clarity.band(fs,4300,.68); air.band(fs,9700,.70);
            bassParticle.band(fs,195,.85); detailSource.band(fs,1650,1.1);
            detailParticle.band(fs,4400,.85);
        }
        void reset() noexcept {low.reset();body.reset();chest.reset();presence.reset();clarity.reset();air.reset();bassParticle.reset();detailSource.reset();detailParticle.reset();}
    };
    struct Taps{float lo,body,chest,pres,clarity,air,detailSource;};
    struct Gains {
        float amount=0,bass=0,body=0,detail=0,width=0,trim=1,smart=1;
    };
    std::array<Lane,2> lanes_{};
    Biquad sideBand_{},sideAir_{};
    Parameters target_{};
    Gains g_{}, to_{}, step_{};
    unsigned rampSamples_=1, remaining_=0;
    float peakRelease_=0,powerA_=0,controlA_=0,fastA_=0,phraseA_=0,hitAttack_=0,hitRelease_=0;
    float peak_=0,power_=0,lowPower_=0,highPower_=0,sidePower_=0;
    float headroomPeak_=0,headroomRelease_=0;
    float lowFast_=0,bodyPower_=0,chestPower_=0,presPower_=0,presFast_=0,detailPower_=0;
    float drive_=1,invDrive_=1,lowPermission_=1,detailPermission_=1,widthPermission_=1;
    float bassNorm_=1,bassInv_=1,detailNorm_=1,detailInv_=1,kick_=0,bodyPermission_=1,articulation_=0;
    unsigned counter_=0,channels_=0;
    bool ready_=false;
    static float alpha(double fs,double seconds) noexcept {return float(-std::expm1(-1.0/(fs*seconds)));}
    static float finite(float x) noexcept {return std::isfinite(x)?x:0.f;}
    static float bounded(float x) noexcept {return std::clamp(x,-16.f,16.f);}
    static float unit(float x) noexcept {return std::clamp(x,0.f,1.f);}
    static float follow(float a,float b,float k) noexcept {const float v=a+k*(b-a);return std::abs(v)<1e-25f?0.f:v;}
    static Gains gains(Parameters p,float trim) noexcept {
        return {p.amount,p.bass,p.body,p.detail,p.width,trim,p.smart?1.f:0.f};
    }
    void beginRamp() noexcept {
        const float k=1.f/float(rampSamples_);
        step_={(to_.amount-g_.amount)*k,(to_.bass-g_.bass)*k,(to_.body-g_.body)*k,
               (to_.detail-g_.detail)*k,(to_.width-g_.width)*k,(to_.trim-g_.trim)*k,(to_.smart-g_.smart)*k};
        remaining_=rampSamples_;
    }
    void glide() noexcept {
        if(remaining_==0)return;
        if(--remaining_==0){g_=to_;return;}
        g_.amount+=step_.amount;g_.bass+=step_.bass;g_.body+=step_.body;
        g_.detail+=step_.detail;g_.width+=step_.width;g_.trim+=step_.trim;g_.smart+=step_.smart;
    }
    static Taps tap(Lane& s,float x) noexcept {
        const float pres=s.presence.tick(x);
        return {s.low.tick(x),s.body.tick(x),s.chest.tick(x),pres,s.clarity.tick(x),s.air.tick(x),s.detailSource.tick(pres)};
    }
    void context(float l,float r,const Taps& a,const Taps& b) noexcept {
        const float p=std::max(std::abs(l),std::abs(r));
        peak_=std::max(p,peak_*peakRelease_);
        // Do not let one upstream over silence enhancement for the 280 ms
        // harmonic-drive recovery. A separate bounded peak envelope releases
        // quickly after transients, while current dry/wet budget remains exact.
        headroomPeak_=std::max(std::min(p,1.f),headroomPeak_*headroomRelease_);
        const float e=.5f*(l*l+r*r);
        power_=follow(power_,e,powerA_);
        const float lo=.5f*(a.lo*a.lo+b.lo*b.lo),pr=.5f*(a.pres*a.pres+b.pres*b.pres);
        lowPower_=follow(lowPower_,lo,powerA_);lowFast_=follow(lowFast_,lo,fastA_);
        bodyPower_=follow(bodyPower_,.5f*(a.body*a.body+b.body*b.body),phraseA_);
        chestPower_=follow(chestPower_,.5f*(a.chest*a.chest+b.chest*b.chest),phraseA_);
        presPower_=follow(presPower_,pr,powerA_);presFast_=follow(presFast_,pr,fastA_);
        detailPower_=follow(detailPower_,.5f*(a.detailSource*a.detailSource+b.detailSource*b.detailSource),powerA_);
        highPower_=follow(highPower_,.5f*(a.air*a.air+b.air*b.air+.40f*(a.clarity*a.clarity+b.clarity*b.clarity)),powerA_);
        const float s=.5f*(l-r);
        sidePower_=follow(sidePower_,s*s,powerA_);
        // Peak immediately restricts nonlinear source, never programme gain.
        if((peak_+1e-9f)*drive_>.55f){
            const float pg=std::clamp(.55f/(peak_+1e-9f),.04f,1.f);
            if(pg<drive_){drive_=pg;invDrive_=1.f/drive_;}
        }
        if(++counter_==32){
            counter_=0;
            const float pg=std::clamp(.55f/(peak_+1e-9f),.04f,1.f);
            const float rms=std::sqrt(std::max(power_,1e-12f));
            const float goal=std::clamp(std::min(pg,.20f/rms),.04f,1.f);
            drive_=goal<drive_?goal:follow(drive_,goal,controlA_);
            invDrive_=1.f/drive_;
            const float den=power_+1e-9f;
            // Band-relative drive: weak musical notes retain proportional harmonic
            // contribution, while the programme level itself is never modified.
            const float bn=std::clamp(.22f/(std::sqrt(lowPower_+1e-10f)*drive_+.008f),.25f,12.f);
            const float hn=std::clamp(.18f/(std::sqrt(detailPower_+1e-10f)*drive_+.006f),.25f,16.f);
            bassNorm_=follow(bassNorm_,bn,controlA_);bassInv_=1.f/bassNorm_;
            detailNorm_=follow(detailNorm_,hn,controlA_);detailInv_=1.f/detailNorm_;
            lowPermission_=follow(lowPermission_,1.f-.40f*unit((lowPower_/den-.50f)*2.f),controlA_);
            detailPermission_=follow(detailPermission_,1.f-.65f*unit((highPower_/den-.23f)*2.7f),controlA_);
            widthPermission_=follow(widthPermission_,1.f-.85f*unit((sidePower_/den-.34f)*1.6f),controlA_);
            // Fast/slow bass onset (not an envelope applied to the dry signal).
            const float hit=unit((lowFast_/(lowPower_+1e-8f)-1.35f)*.6f);
            kick_=follow(kick_,hit,hit>kick_?hitAttack_:hitRelease_);
            const float bodyShare=(bodyPower_+.5f*chestPower_)/den;
            const float centre=1.f-unit(sidePower_/den);
            const float phrase=unit((presPower_+chestPower_)/(den+.000001f)*1.5f)*centre;
            bodyPermission_=follow(bodyPermission_,std::clamp(1.f-.43f*unit((bodyShare-.62f)*1.8f)+.18f*phrase,.55f,1.18f),controlA_);
            const float motion=unit((presFast_/(presPower_+1e-8f)-1.15f)*.7f);
            articulation_=follow(articulation_,motion,motion>articulation_?hitAttack_:hitRelease_);
        }
    }
    float residual(Lane& s,const Taps& t) noexcept {
        const float u=std::clamp(t.lo*drive_*bassNorm_,-1.f,1.f);
        const float v=std::clamp(t.detailSource*drive_*detailNorm_,-1.f,1.f);
        // A bounded polynomial on filtered, level-conditioned sources only.
        // Postfilters remove DC and select the musically useful particle bands.
        const float lowTexture=s.bassParticle.tick((.60f*u*u-.23f*u*u*u)*bassInv_*invDrive_);
        const float highTexture=s.detailParticle.tick((.57f*v*v-.20f*v*v*v)*detailInv_*invDrive_);
        const float lp=1.f-g_.smart*(1.f-lowPermission_), hp=1.f-g_.smart*(1.f-detailPermission_);
        const float bp=1.f+g_.smart*(bodyPermission_-1.f);
        const float transient=kick_*g_.smart, motion=articulation_*g_.smart;
        return g_.bass*(.61f*t.lo+lp*(.94f*lowTexture+.29f*transient*t.lo+.13f*transient*t.chest))
             + g_.body*bp*(.29f*t.body+.38f*t.chest+.065f*t.pres)
             + g_.detail*(.33f*t.pres+hp*(.78f*t.clarity+.90f*t.air+1.28f*highTexture*(1.f+.28f*motion)));
    }
    // Smart headroom acts only on enhancement, not dry PCM or explicit trim.
    // Stereo-linked soft knee plus an instantaneous residual budget.
    float residualPermission(float l,float r,float wl,float wr) const noexcept {
        if(g_.smart==0.f||g_.amount==0.f)return 1.f;
        const float dryPeak=std::max(std::abs(l),std::abs(r));
        const float wetPeak=g_.amount*std::max(std::abs(wl),std::abs(wr));
        if(wetPeak==0.f)return 1.f;
        const float k=unit((headroomPeak_-.60f)*2.5f);
        const float knee=1.f-k*k*(3.f-2.f*k);
        const float budget=std::max(0.f,1.f-dryPeak);
        const float safe=wetPeak>budget?std::min(knee,budget/wetPeak):knee;
        return 1.f-g_.smart*(1.f-safe);
    }
    float finish(float dry,float wet) const noexcept {
        if(g_.amount==0&&g_.trim==1)return dry;
        const float y=(dry+g_.amount*wet)*g_.trim;
        return std::isfinite(y)?y:dry;
    }
public:
    // Immutable prepared target record; conversion only on CONTROL or test caller.
    class PreparedTargets {
        friend class Core;
        Parameters params_{};
        float trim_=1;
        bool valid_=false;
    public:
        PreparedTargets()=default;
    };
    static bool prepareTargets(Parameters p,PreparedTargets& out) noexcept {
        if(!p.valid())return false;
        out.params_=p;out.trim_=std::pow(10.f,p.trimDb/20.f);out.valid_=true;return true;
    }
    // Android's accepted mixer snapshot carries the precomputed linear trim.
    static bool prepareTargets(Parameters p, float trim, PreparedTargets& out) noexcept {
        if (!p.valid() || !std::isfinite(trim) || trim <= 0.f) return false;
        out.params_=p;out.trim_=trim;out.valid_=true;return true;
    }
    static constexpr int latencySamples() noexcept {return 0;}
    bool prepare(double fs,unsigned channels,Parameters p={}) noexcept {
        if(!std::isfinite(fs)||fs<44100||fs>192000||channels<1||channels>2||!p.valid())return false;
        for(auto& lane:lanes_)lane.prepare(fs);
        sideBand_.band(fs,1700,.58);sideAir_.band(fs,7600,.63);
        rampSamples_=static_cast<unsigned>(std::ceil(fs*.022));peakRelease_=1.f-alpha(fs,.28);headroomRelease_=1.f-alpha(fs,.012);
        powerA_=alpha(fs,.065);controlA_=alpha(fs/32.,.12);fastA_=alpha(fs,.004);phraseA_=alpha(fs,.16);hitAttack_=alpha(fs/32.,.005);hitRelease_=alpha(fs/32.,.027);
        PreparedTargets t; (void)prepareTargets(p,t);
        channels_=channels; target_=p;to_=gains(p,t.trim_);ready_=true;reset();return true;
    }
    // AUDIO owner: only prevalidated, preconverted control values.
    bool applyPrepared(const PreparedTargets& t) noexcept {
        if(!ready_||!t.valid_)return false;
        target_=t.params_;to_=gains(target_,t.trim_);beginRamp();return true;
    }
    // Standalone test/setup convenience; host control uses prepareTargets off RT.
    bool setTargets(Parameters p) noexcept {
        PreparedTargets t;return prepareTargets(p,t)&&applyPrepared(t);
    }
    Parameters targets() const noexcept {return target_;}
    void reset() noexcept {
        for(auto& lane:lanes_)lane.reset();
        sideBand_.reset();sideAir_.reset();g_=to_;remaining_=0;
        peak_=power_=lowPower_=highPower_=sidePower_=headroomPeak_=0;
        lowFast_=bodyPower_=chestPower_=presPower_=presFast_=detailPower_=0;
        bassNorm_=bassInv_=detailNorm_=detailInv_=bodyPermission_=1;kick_=articulation_=0;
        drive_=invDrive_=lowPermission_=detailPermission_=widthPermission_=1;counter_=0;
    }
    bool process(float* left,float* right,std::size_t n) noexcept {
        if(!ready_||!left||(channels_==2&&(!right||left==right)))return false;
        for(std::size_t i=0;i<n;++i){
            const float l=finite(left[i]),r=channels_==2?finite(right[i]):l;
            if(!std::isfinite(left[i]))lanes_[0].reset();
            if(channels_==2&&!std::isfinite(right[i]))lanes_[1].reset();
            glide();
            const float dl=bounded(l),dr=bounded(r);
            const Taps a=tap(lanes_[0],dl),b=channels_==2?tap(lanes_[1],dr):a;
            context(dl,dr,a,b);
            const float wl=residual(lanes_[0],a);
            if(channels_==1){left[i]=finish(l,wl*residualPermission(l,l,wl,wl));continue;}
            const float wr=residual(lanes_[1],b);
            const float sd=.5f*(dl-dr);
            const float side=(.46f*sideBand_.tick(sd)+.35f*sideAir_.tick(sd))*g_.width*(1.f-g_.smart*(1.f-widthPermission_));
            const float wetL=wl+side,wetR=wr-side;
            const float permission=residualPermission(l,r,wetL,wetR);
            left[i]=finish(l,wetL*permission);right[i]=finish(r,wetR*permission);
        }
        return true;
    }
};
}
