#include "../dsp/ConsoleSends.h"
#include <cassert>
#include <iostream>
using namespace arsonplay;
int main(){
    static dsp::ConsoleSends fx;fx.prepare(48000);
    std::array<StereoFrame,8> in{},out{};
    float targets[8]={1,1,1,1,1,1,1,1};
    in[0]={.25f,-.25f};in[5]={.5f,.5f};
    for(int i=0;i<1000;++i)fx.process(in,targets,out);
    assert(out[0].left>.24f&&out[0].right<-.24f);assert(out[1].left==0&&out[5].left==0);
    in[5]={};
    bool tail=false;for(int i=0;i<13000;++i){fx.process(in,targets,out);tail|=out[5].left>.1f;assert(std::isfinite(out[5].left));}
    assert(tail);targets[0]=0;
    for(int i=0;i<3000;++i)fx.process(in,targets,out);
    assert(std::abs(out[0].left)<.0001f);
    // Every processor supplies stereo wet output only to its own return.
    for (unsigned bus = 4; bus < 8; ++bus) {
        fx.prepare(48000);
        in = {};
        targets[0] = 1.f;
        for (int i = 0; i < 2000; ++i) fx.process(in, targets, out);
        in[bus] = bus == 5 ? StereoFrame{.5f, .5f} : StereoFrame{.5f, -.35f};
        fx.process(in, targets, out);
        assert(out[bus].left == 0.f && out[bus].right == 0.f);
        in[bus] = {};
        float left = 0.f, right = 0.f;
        const int duration = bus == 5 ? 26000 : 13000;
        for (int i = 0; i < duration; ++i) {
            fx.process(in, targets, out);
            assert(std::isfinite(out[bus].left) && std::isfinite(out[bus].right));
            left = std::max(left, std::abs(out[bus].left));
            right = std::max(right, std::abs(out[bus].right));
            for (unsigned other = 4; other < 8; ++other) {
                if (other != bus) assert(out[other].left == 0.f && out[other].right == 0.f);
            }
        }
        assert(left > .09f && right > .06f);
    }

    fx.prepare(48000);
    const float params[] = {71.f, 100.f, 31.f, 18.f, .55f, 0.f, .29f, 2.f};
    fx.setParameters(params);
    for (int i = 0; i < 24000; ++i) fx.process(in, targets, out);
    in[5] = {.5f, -.5f};
    fx.process(in, targets, out);
    in[5] = {};
    int onset = -1;
    for (int i = 1; i <= 12500; ++i) {
        fx.process(in, targets, out);
        if (onset < 0 && std::abs(out[5].left) > .1f) {
            onset = i;
            assert(out[5].left > .49f && out[5].right < -.49f);
        }
        if (i >= 6000) assert(std::abs(out[5].left) < .0001f && std::abs(out[5].right) < .0001f);
    }
    assert(onset >= 4799 && onset <= 4801);
    assert(std::abs(out[5].right) < .0001f);

    // 120 BPM at quarter-note subdivision. Dry remains outside this wet return.
    fx.prepare(48000);
    const float quarter[] = {71.f, 500.f, 31.f, 18.f, .55f, .5f, .29f, 2.f};
    fx.setParameters(quarter);
    for (int i = 0; i < 2000; ++i) fx.process(in, targets, out);
    in[5] = {.5f, .5f};
    fx.process(in, targets, out);
    in[5] = {};
    for (int i = 1; i <= 72000; ++i) {
        fx.process(in, targets, out);
        const float left = i == 24000 ? .5f : i == 72000 ? .125f : 0.f;
        const float right = i == 48000 ? .25f : 0.f;
        assert(std::abs(out[5].left - left) < .001f);
        assert(std::abs(out[5].right - right) < .001f);
        assert(out[4].left == 0.f && out[4].right == 0.f);
    }
    // A shorter pre-delay starts earlier; the diffuse tail remains stereo.
    auto decayEnergy = [&](float decay, float damping) {
        fx.prepare(48000);
        const float setting[] = {20.f, 250.f, 31.f, 18.f, decay, .38f, .29f, 2.f};
        fx.setParameters(setting, damping);
        for (int i = 0; i < 16000; ++i) fx.process(in, targets, out);
        in[4] = {.5f, 0.f};
        fx.process(in, targets, out);
        in[4] = {};
        int start = -1;
        float energy = 0;
        float opposite = 0;
        for (int i = 1; i < 34000; ++i) {
            fx.process(in, targets, out);
            if (start < 0 && std::abs(out[4].left) > .08f) start = i;
            opposite = std::max(opposite, std::abs(out[4].right));
            if (i > 12000) energy += out[4].left * out[4].left + out[4].right * out[4].right;
        }
        assert(start >= 959 && start <= 961 && opposite > .001f);
        return energy;
    };
    assert(decayEnergy(.6f, .45f) > decayEnergy(.1f, .45f));
    assert(decayEnergy(.6f, .1f) > decayEnergy(.6f, .95f));
    std::cout<<"Console AUX isolation, four stereo wet returns, adjustable delay, feedback and L/R/L ping-pong PASS\n";
}
