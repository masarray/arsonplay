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
enum class Patch : unsigned { none=0, left=1, right=2, stereo=3, player=4, usbReturn=5 };
using ChannelId=unsigned;
using EdgeId=unsigned;
constexpr ChannelId reserveId=100, mainId=101;
constexpr EdgeId mainEdge(ChannelId id) noexcept { return 0x1000u+id; }
constexpr ChannelId channelId(unsigned slot) noexcept { return slot<12?slot+1:reserveId; }
constexpr SourceId sourceId(Patch patch) noexcept {
    switch(patch){
        case Patch::left: case Patch::right: case Patch::stereo: return SourceId::physical;
        case Patch::player: return SourceId::player;
        case Patch::usbReturn: return SourceId::usbReturn;
        default:return SourceId::none;
    }
}

class MixerSession final {
public:
    static constexpr unsigned channels=13, dspStride=26, stride=29, masterSize=20;
    static constexpr unsigned main=channels*stride, flags=main+masterSize, count=flags+5;
    static constexpr unsigned renderMain=channels*dspStride, renderCount=renderMain+masterSize;
    // Row: patch, trim dB, level dB, pan, existing DSP fields 4..25,
    // stable channel ID, mute, solo. MAIN uses level dB plus existing DSP.
    // Flags: return capture, capturing, monitoring, player playing, MAIN mute.
    using Intent=std::array<float,count>;
    using Controls=AcceptedControls<renderCount>;
    using Change=AcceptedControls<count>::Change;
    struct Edge { ChannelId channel=0; EdgeId id=0; SourceId source=SourceId::none; Patch route=Patch::none; };
    struct Graph {
        std::array<Edge,channels> edges{};
        ChannelId player=reserveId, usbReturn=0, firstSound=reserveId;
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
            if(row[26]!=float(channelId(c))||row[0]<0||row[0]>5||std::floor(row[0])!=row[0])return false;
            if(c==channels-1 && row[0]!=4)return false;
        }
        return true;
    }
    static float gain(float db) noexcept {return db<=-60.f?0.f:std::pow(10.f,std::clamp(db,-60.f,10.f)/20.f);}
    static bool sameGraph(const Graph& a,const Graph& b) noexcept {
        if(a.player!=b.player||a.usbReturn!=b.usbReturn)return false;
        for(unsigned i=0;i<channels;++i)
            if(a.edges[i].route!=b.edges[i].route || a.edges[i].source!=b.edges[i].source)return false;
        return true;
    }
    bool commit(const Intent& in) noexcept {
        if(!valid(in))return false;
        Graph next{};
        unsigned player=channels-1, ret=channels, free=channels-1;
        for(unsigned c=0;c<channels-1;++c){
            const auto* row=in.data()+c*stride;
            if(row[0]==4 && player==channels-1)player=c;
            if(row[0]==5 && ret==channels)ret=c;
            if(row[0]==0 && row[27]<=.5f && row[2]>-60.f && free==channels-1)free=c;
        }
        next.player=channelId(player);
        next.usbReturn=ret==channels?0:channelId(ret);
        next.firstSound=channelId(player!=channels-1?player:free);
        const bool returning=in[flags]>.5f && ret!=channels;
        const bool capturing=in[flags+1]>.5f, monitoring=in[flags+2]>.5f, playing=in[flags+3]>.5f;
        bool anySolo=false;
        for(unsigned c=0;c<channels;++c){
            const auto* row=in.data()+c*stride;
            const auto requested=static_cast<Patch>(unsigned(row[0]));
            auto route=requested;
            if((requested==Patch::player&&c!=player)||
               (requested==Patch::usbReturn&&(!returning||c!=ret))||
               (sourceId(requested)==SourceId::physical&&returning))route=Patch::none;
            next.edges[c]={channelId(c),mainEdge(channelId(c)),sourceId(requested),route};
            const bool active=route==Patch::player?playing:
                route==Patch::usbReturn?capturing:
                sourceId(route)==SourceId::physical?capturing&&(monitoring||!playing):false;
            anySolo|=active&&row[28]>.5f;
        }
        Controls::Snapshot out{};
        for(unsigned c=0;c<channels;++c){
            const auto* row=in.data()+c*stride;
            auto* p=out.data()+c*dspStride;
            std::copy_n(row,dspStride,p);
            p[0]=float(unsigned(next.edges[c].route));
            p[1]=std::pow(10.f,std::clamp(row[1],-24.f,24.f)/20.f);
            const float amplitude=row[27]>.5f||(anySolo&&row[28]<=.5f)?0.f:gain(row[2]);
            const float pan=std::clamp(row[3],-1.f,1.f);
            p[2]=amplitude*(1.f-std::max(0.f,pan));
            p[3]=amplitude*(1.f+std::min(0.f,pan));
        }
        std::copy_n(in.data()+main,masterSize,out.data()+renderMain);
        out[renderMain]=in[flags+4]>.5f?0.f:gain(in[main]);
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
