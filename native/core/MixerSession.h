#pragma once
#include "AcceptedControls.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

namespace arsonplay::core {
// Stable device-independent identities. The existing Android roster and DSP
// slots remain fixed during this cutover. IDs never depend on viewport/bank.
enum class SourceId : unsigned { none=0, player=1, browser=3, physical=100, usbReturn=101 };
enum class Patch : unsigned { none=0, left=1, right=2, stereo=3, player=4, usbReturn=5, browser=6 };
using ChannelId=unsigned;
using EdgeId=unsigned;
constexpr ChannelId reserveId=100, mainId=101, browserId=102;
constexpr EdgeId mainEdge(ChannelId id) noexcept { return 0x1000u+id; }
constexpr ChannelId channelId(unsigned slot) noexcept { return slot<12?slot+1:slot==12?reserveId:browserId; }
constexpr SourceId sourceId(Patch patch) noexcept {
    switch(patch){
        case Patch::left: case Patch::right: case Patch::stereo: return SourceId::physical;
        case Patch::player: return SourceId::player;
        case Patch::browser: return SourceId::browser;
        case Patch::usbReturn: return SourceId::usbReturn;
        default:return SourceId::none;
    }
}

class MixerSession final {
public:
    static constexpr unsigned channels=14, dspStride=26, stride=29, masterSize=20;
    static constexpr unsigned main=channels*stride, flags=main+masterSize, sends=flags+6, buses=sends+channels*8;
    static constexpr unsigned sendMutes=buses+17, busMutes=sendMutes+channels*8, fxParams=busMutes+8;
    static constexpr unsigned extraPeq=8, extraPeqBands=6, dsFrequency=extraPeq+extraPeqBands*3;
    static constexpr unsigned toneStride=dsFrequency+1, tone=fxParams+8, pfl=tone+(channels+1)*toneStride, truePeak=pfl+1;
    static constexpr unsigned liveMuteMask=truePeak+1, liveFxMute=liveMuteMask+1, monitorSource=liveFxMute+1;
    static constexpr unsigned monitorMe=monitorSource+1, monitorBand=monitorMe+1, auxEq=monitorBand+1, reverbDamping=auxEq+12, enhancer=reverbDamping+1, enhancerSize=8, count=enhancer+enhancerSize;
    static constexpr unsigned renderMain=channels*dspStride, renderSends=renderMain+masterSize, renderBuses=renderSends+channels*16, renderFx=renderBuses+9, renderTone=renderFx+8, renderPfl=renderTone+(channels+1)*toneStride, renderTruePeak=renderPfl+1;
    static constexpr unsigned renderAuxEq=renderTruePeak+1, renderDamping=renderAuxEq+12, renderEnhancer=renderDamping+1, renderCount=renderEnhancer+enhancerSize+1;
    // Row: patch, trim dB, level dB, pan, existing DSP fields 4..25,
    // stable channel ID, mute, solo. MAIN uses level dB plus existing DSP.
    // Flags: return capture, capturing, monitoring, player playing, MAIN mute.
    using Intent=std::array<float,count>;
    using Controls=AcceptedControls<renderCount>;
    using Change=AcceptedControls<count>::Change;
    struct Edge { ChannelId channel=0; EdgeId id=0; SourceId source=SourceId::none; Patch route=Patch::none; };
    struct Graph {
        std::array<Edge,channels> edges{};
        ChannelId player=reserveId, usbReturn=0, firstSound=reserveId, browser=browserId;
    };
    explicit MixerSession(Controls& render) noexcept : render_(render) {}
    bool replace(const Intent& candidate) noexcept {
        return commit(candidate);
    }
    bool patch(const Change* changes,unsigned n) noexcept {
        if(!initialized_||!changes||n>count)return false;
        auto next=accepted_;
        for(unsigned i=0;i<n;++i){
            if(changes[i].index>=count||!std::isfinite(changes[i].value))return false;
            next[changes[i].index]=changes[i].value;
        }
        return commit(next);
    }
    bool hasAccepted() const noexcept {return initialized_;}
    const Intent& accepted() const noexcept {return accepted_;}
    const Graph& graph() const noexcept {return graph_;}
    unsigned graphRevision() const noexcept {return graphRevision_;}
    // Legacy instrumentation directly publishes prepared controls, so force
    // a full render publication on the next production session submission.
    void invalidateProjection() noexcept {projected_=false;}
private:
    Controls& render_;
    Intent accepted_{};
    Controls::Snapshot prepared_{};
    Graph graph_{};
    bool initialized_=false,projected_=false;
    unsigned graphRevision_=0;
    static bool valid(const Intent& in) noexcept {
        for(float v:in)if(!std::isfinite(v))return false;
        for(unsigned c=0;c<channels;++c){
            const auto* row=in.data()+c*stride;
            if(row[26]!=float(channelId(c))||row[0]<0||row[0]>6||std::floor(row[0])!=row[0])return false;
            if(c==12 && row[0]!=4)return false;
            if(c==13 && row[0]!=6)return false;
        }
        return true;
    }
    static float gain(float db) noexcept {return db<=-60.f?0.f:std::pow(10.f,std::clamp(db,-60.f,10.f)/20.f);}
    static bool sameGraph(const Graph& a,const Graph& b) noexcept {
        if(a.player!=b.player||a.usbReturn!=b.usbReturn||a.browser!=b.browser)return false;
        for(unsigned i=0;i<channels;++i)
            if(a.edges[i].route!=b.edges[i].route || a.edges[i].source!=b.edges[i].source)return false;
        return true;
    }
    bool commit(const Intent& in) noexcept {
        if(!valid(in))return false;
        Graph next{};
        unsigned player=12, ret=channels, free=12, browser=13;
        for(unsigned c=0;c<12;++c){
            const auto* row=in.data()+c*stride;
            if(row[0]==4 && player==12)player=c;
            if(row[0]==5 && ret==channels)ret=c;
            if(row[0]==6 && browser==13)browser=c;
            if(row[0]==0 && row[27]<=.5f && row[2]>-60.f && free==12)free=c;
        }
        next.player=channelId(player); next.browser=channelId(browser);
        next.usbReturn=ret==channels?0:channelId(ret);
        next.firstSound=channelId(player!=12?player:free);
        const bool returning=in[flags]>.5f && ret!=channels;
        const bool capturing=in[flags+1]>.5f, monitoring=in[flags+2]>.5f, playing=in[flags+3]>.5f;
        const auto muted = static_cast<unsigned>(std::clamp(in[liveMuteMask], 0.f, float((1u << channels)-1)));
        bool anySolo=false;
        for(unsigned c=0;c<channels;++c){
            const auto* row=in.data()+c*stride;
            const auto requested=static_cast<Patch>(unsigned(row[0]));
            auto route=requested;
            if((requested==Patch::player&&c!=player)||
               (requested==Patch::usbReturn&&(!returning||c!=ret))||
               (requested==Patch::browser&&c!=browser)||
               (sourceId(requested)==SourceId::physical&&returning))route=Patch::none;
            next.edges[c]={channelId(c),mainEdge(channelId(c)),sourceId(requested),route};
            const bool active=route==Patch::player?playing:
                route==Patch::browser?in[flags+5]>.5f:
                route==Patch::usbReturn?capturing:
                sourceId(route)==SourceId::physical?capturing&&(monitoring||(!playing&&in[flags+5]<=.5f)):false;
            anySolo|=active&&row[28]>.5f&&!(muted & (1u << c));
        }
        const auto monitored = static_cast<unsigned>(std::clamp(in[monitorSource], 0.f, float(channels)));
        const auto patch = static_cast<unsigned>(std::clamp(in[buses+16], 0.f, 9.f));
        const int monitorBus = monitored > 0 && patch >= 5 && patch <= 8 ? static_cast<int>(patch)-5 : -1;
        const float me = gain(in[monitorMe]), band = gain(in[monitorBand]);
        Controls::Snapshot out{};
        for(unsigned c=0;c<channels;++c){
            const auto* row=in.data()+c*stride;
            auto* p=out.data()+c*dspStride;
            std::copy_n(row,dspStride,p);
            p[0]=float(unsigned(next.edges[c].route));
            p[1]=std::pow(10.f,std::clamp(row[1],-24.f,24.f)/20.f);
            const bool channelMuted = row[27] > .5f || (muted & (1u << c));
            const float amplitude=channelMuted||(anySolo&&row[28]<=.5f)?0.f:gain(row[2]);
            const float pan=std::clamp(row[3],-1.f,1.f);
            p[2]=amplitude*(1.f-std::max(0.f,pan));
            p[3]=amplitude*(1.f+std::min(0.f,pan));
            for(unsigned b=0;b<8;++b){
                const bool pre=in[buses+8+b]>.5f;
                const float send=gain(in[sends+c*8+b]);
                const bool audible=!channelMuted&&(!anySolo||row[28]>.5f);
                const float balance = static_cast<int>(b) == monitorBus ? (c+1 == monitored ? me : band) : 1.f;
                const float scalar=audible && in[sendMutes+c*8+b]<=.5f ? send*(pre?1.f:gain(row[2]))*balance : 0.f;
                out[renderSends+c*16+b*2]=scalar*(1.f-std::max(0.f,pan));
                out[renderSends+c*16+b*2+1]=scalar*(1.f+std::min(0.f,pan));
            }
        }
        std::copy_n(in.data()+main,masterSize,out.data()+renderMain);
        out[renderMain]=in[flags+4]>.5f?0.f:gain(in[main]);
        for(unsigned b=0;b<8;++b)out[renderBuses+b]=(in[busMutes+b]>.5f || (b>=4 && in[liveFxMute]>.5f)) ? 0.f : gain(in[buses+b]);
        std::copy_n(in.data()+fxParams,8,out.data()+renderFx);
        std::copy_n(in.data()+tone,(channels+1)*toneStride,out.data()+renderTone);
        out[renderBuses+8]=std::clamp(std::floor(in[buses+16]),0.f,9.f);
        out[renderPfl]=std::clamp(std::floor(in[pfl]),-1.f,float(channels-1));
        out[renderTruePeak]=in[truePeak]>.5f?1.f:0.f;
        std::copy_n(in.data()+auxEq,12,out.data()+renderAuxEq);
        out[renderDamping]=std::clamp(in[reverbDamping],0.f,1.f);
        auto* enh = out.data() + renderEnhancer;
        enh[0] = in[enhancer] > .5f ? 1.f : 0.f;
        for (unsigned i=1;i<=5;++i) enh[i]=std::clamp(in[enhancer+i],0.f,1.f);
        enh[6]=std::clamp(in[enhancer+6],-12.f,6.f);
        enh[7]=in[enhancer+7]>.5f?1.f:0.f;
        enh[8]=std::pow(10.f,enh[6]/20.f);
        // Fixed-size preparation on intent thread, not audio callback. Publish
        // one atomic transaction; unchanged effective controls need no write.
        if(!projected_){
            if(!render_.replace(out))return false;
        }else{
            std::array<Controls::Change,renderCount> delta{};
            unsigned n=0;
            for(unsigned i=0;i<renderCount;++i)if(out[i]!=prepared_[i])delta[n++]={i,out[i]};
            if(n&&!render_.patch(delta.data(),n))return false;
        }
        if(!initialized_||!sameGraph(graph_,next))++graphRevision_;
        accepted_=in;prepared_=out;graph_=next;initialized_=projected_=true;
        return true;
    }
};
}
