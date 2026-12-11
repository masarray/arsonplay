#include "../core/MixerSession.h"
#include <cassert>
#include <iostream>
using namespace arsonplay::core;
int main(){
    MixerSession::Controls controls;
    MixerSession session(controls);
    MixerSession::Intent in{};
    for(unsigned c=0;c<MixerSession::channels;++c)in[c*29+26]=float(channelId(c));
    in[0]=1;in[29]=2;in[58]=4;in[87]=4;in[116]=5;
    in[12*29]=4;in[MixerSession::flags+3]=1;
    assert(session.replace(in));
    auto graph=session.graph();assert(graph.player==3&&graph.usbReturn==5);
    assert(graph.edges[2].source==SourceId::player&&graph.edges[2].id==mainEdge(3));
    assert(graph.edges[3].route==Patch::none&&graph.edges[12].route==Patch::none);
    MixerSession::Controls::Snapshot render{};unsigned seen=~0u;
    assert(controls.readChanged(render,seen));assert(render[52]==4&&render[78]==0&&render[54]==1);
    const auto rev=session.graphRevision();
    const MixerSession::Change pan[]={{58+3,.5f}};
    assert(session.patch(pan,1));assert(controls.readChanged(render,seen));
    assert(render[54]==.5f&&render[55]==1&&session.graphRevision()==rev);
    const MixerSession::Change invalid[]={{26,2},{58+2,-20}};
    assert(!session.patch(invalid,2));assert(!controls.readChanged(render,seen));
    const MixerSession::Change solo[]={{28,1}};
    assert(session.patch(solo,1));assert(!controls.readChanged(render,seen)); // inactive mic solo
    const MixerSession::Change capture[]={{MixerSession::flags+1,1},{MixerSession::flags+2,1}};
    assert(session.patch(capture,2));assert(controls.readChanged(render,seen));
    assert(render[54]==0&&render[2]==1);
    const MixerSession::Change usb[]={{MixerSession::flags,1},{116+28,1}};
    assert(session.patch(usb,2));assert(controls.readChanged(render,seen));
    assert(render[0]==0&&render[26]==0&&render[104]==5&&render[106]==1&&render[54]==0);
    const MixerSession::Change mute[]={{MixerSession::flags+4,1}};
    assert(session.patch(mute,1));assert(controls.readChanged(render,seen));assert(render[MixerSession::renderMain]==0);
    // Unplug preserves requested source IDs; restore returns to same patch.
    const MixerSession::Change unplug[]={{MixerSession::flags,0},{MixerSession::flags+1,0}};
    assert(session.patch(unplug,2));assert(session.graph().edges[4].source==SourceId::usbReturn);
    assert(session.graph().edges[4].route==Patch::none);
    in[58]=0;in[87]=0;assert(session.replace(in));assert(session.graph().player==reserveId&&session.graph().firstSound==3);
    std::cout<<"Canonical mixer: stable IDs, exclusive patch, solo, MAIN mute, hotplug and scalar revision PASS\n";
}
