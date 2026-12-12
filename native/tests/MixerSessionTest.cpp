#include "../core/MixerSession.h"
#include "../dsp/OutputPatch.h"
#include <cassert>
#include <iostream>
using namespace arsonplay::core;
int main(){
    MixerSession::Controls controls;
    MixerSession session(controls);
    MixerSession::Intent in{};
    for(unsigned c=0;c<MixerSession::channels;++c)in[c*29+26]=float(channelId(c));
    in[0]=1;in[29]=2;in[58]=4;in[87]=4;in[116]=5;
    in[12*29]=4;in[13*29]=6;in[MixerSession::flags+3]=1;
    for(unsigned j=MixerSession::sends;j<MixerSession::buses;++j)in[j]=-60.f;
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
    assert(session.graph().browser==browserId);
    const MixerSession::Change send[]={{58,4},{MixerSession::sends+8*2,0},{MixerSession::buses+8,1},{58+2,-60}};
    assert(session.patch(send,4));assert(controls.readChanged(render,seen));assert(render[MixerSession::renderSends+2*16]==1.f);
    const MixerSession::Change post[]={{MixerSession::buses+8,0}};assert(session.patch(post,1));assert(controls.readChanged(render,seen));assert(render[MixerSession::renderSends+2*16]==0.f);
    // Run identical FX controls over every fixed channel slot, including both media reserves.
    in[0] = 1;
    for (unsigned channel = 0; channel < MixerSession::channels; ++channel) {
        const auto row = channel * MixerSession::stride;
        for (unsigned fx = 0; fx < 4; ++fx) {
            const auto send = MixerSession::sends + channel * 8 + 4 + fx;
            const auto sendMute = MixerSession::sendMutes + channel * 8 + 4 + fx;
            const auto returnMute = MixerSession::busMutes + 4 + fx;
            const auto stereo = MixerSession::renderSends + channel * 16 + 8 + fx * 2;
            const auto wet = MixerSession::renderBuses + 4 + fx;
            assert(session.replace(in));
            const MixerSession::Change enable[] = {{send, 0.f}, {row + 2, -6.f}, {row + 3, .25f}};
            assert(session.patch(enable, 3));
            assert(controls.readChanged(render, seen));
            const auto dry = channel * MixerSession::dspStride;
            assert(std::abs(render[stereo] - .37589f) < .001f && std::abs(render[stereo + 1] - .50119f) < .001f);
            assert(render[dry + 2] == render[stereo] && render[dry + 3] == render[stereo + 1]);
            const MixerSession::Change isolate[] = {{sendMute, 1.f}, {returnMute, 1.f}};
            assert(session.patch(isolate, 2));
            assert(controls.readChanged(render, seen));
            assert(render[stereo] == 0.f && render[stereo + 1] == 0.f && render[wet] == 0.f);
            assert(render[dry + 2] > .37f && render[dry + 3] > .50f && session.accepted()[send] == 0.f);
            const MixerSession::Change restore[] = {{sendMute, 0.f}, {returnMute, 0.f}};
            assert(session.patch(restore, 2));
            assert(controls.readChanged(render, seen));
            assert(render[stereo] == render[dry + 2] && render[stereo + 1] == render[dry + 3] && render[wet] == 1.f);
        }
    }
    in[MixerSession::sends] = 0.f;
    in[MixerSession::sends + 1] = 0.f;
    in[MixerSession::sends + 8] = 0.f;
    in[MixerSession::sends + 4] = 0.f;
    in[MixerSession::buses + 16] = 5.f;
    assert(session.replace(in));
    assert(controls.readChanged(render, seen));
    const MixerSession::Change live[] = {
        {MixerSession::monitorSource, 1.f}, {MixerSession::monitorMe, -6.f},
        {MixerSession::monitorBand, -12.f}, {MixerSession::liveFxMute, 1.f}
    };
    assert(session.patch(live, 4));
    assert(controls.readChanged(render, seen));
    assert(render[2] == 1.f && render[MixerSession::dspStride+2] == 1.f);  // MAIN contribution remains dry.
    assert(std::abs(render[MixerSession::renderSends] - .50119f) < .001f);
    assert(std::abs(render[MixerSession::renderSends + 16] - .25119f) < .001f);
    assert(render[MixerSession::renderSends + 2] == 1.f);
    assert(render[MixerSession::renderBuses+4] == 0.f && render[MixerSession::renderBuses] == 1.f);
    const MixerSession::Change group[] = {{MixerSession::liveMuteMask, 1.f}};
    assert(session.patch(group, 1));
    assert(controls.readChanged(render, seen));
    assert(render[2] == 0.f && render[MixerSession::renderSends] == 0.f);
    assert(session.accepted()[27] == 0.f && session.accepted()[MixerSession::busMutes + 4] == 0.f);

    std::array<arsonplay::StereoFrame, 8> buses{};
    buses[2] = {.31f, -.47f};
    const arsonplay::StereoFrame main{.6f, -.8f}, cue{-.19f, .23f};
    std::array<float,4> output{0.f, 0.f, 99.f, 99.f};
    using arsonplay::dsp::writeStereoPairs;
    writeStereoPairs(output.data(), 2, 7, main, buses, cue);
    assert((output == std::array<float,4>{.6f, -.8f, 99.f, 99.f}));
    writeStereoPairs(output.data(), 4, 7, main, buses, cue);
    assert((output == std::array<float,4>{.6f, -.8f, .31f, -.47f}));
    writeStereoPairs(output.data(), 4, 9, main, buses, cue);
    assert((output == std::array<float,4>{.6f, -.8f, -.19f, .23f}));
    writeStereoPairs(output.data(), 4, 0, main, buses, cue);
    assert((output == std::array<float,4>{.6f, -.8f, 0.f, 0.f}));
    writeStereoPairs(output.data(), 2, 3, main, buses, cue);
    assert(output[0] == .31f && output[1] == -.47f);
    std::cout<<"Canonical mixer: stable IDs, exclusive patch, solo, MAIN mute, hotplug and scalar revision and 14 × 4 independent sends PASS\n";
}
