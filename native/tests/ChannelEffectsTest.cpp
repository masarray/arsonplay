#include "../dsp/ChannelEffects.h"
#include <array>
#include <cassert>
#include <cmath>
#include <iostream>

int main() {
    using namespace arsonplay::dsp;
    StereoEq eq;
    eq.prepare(48000);
    float bands[] = {1000, 6, 1, 2000, 0, 1, 8000, 0, 1};
    eq.set(true, bands);
    std::array<float, 4800> l{}, r{};
    const auto fill = [&] {
        for (unsigned i = 0; i < l.size(); ++i) {
            l[i] = .1f * std::sin(6.283185307179586 * i / 48);
            r[i] = .5f * l[i];
        }
    };
    fill(); eq.process(l.data(), r.data(), l.size());
    float max = 0;
    for (unsigned i = 2400; i < l.size(); ++i) {
        max = std::max(max, std::abs(l[i]));
        assert(std::abs(r[i] - .5f * l[i]) < 1e-5f);
    }
    assert(max > .19f && max < .21f);
    eq.set(false, bands);
    fill(); eq.process(l.data(), r.data(), l.size());
    for (unsigned i = 128; i < l.size(); ++i)
        assert(std::abs(l[i] - .1f * std::sin(6.283185307179586 * i / 48)) < 1e-6f);
    // Repeated extreme parameter changes must remain finite across sample rates.
    for (double rate : {8000., 44100., 48000., 192000.}) {
        eq.prepare(rate);
        for (int k = 0; k < 20; ++k) {
            float b[] = {20, 18, 12, 20000, -18, .2f, 1000, 12, 12};
            if (k % 2) b[0] = 18000;
            eq.set(true, b); fill(); eq.process(l.data(), r.data(), l.size());
            for (float v : l) assert(std::isfinite(v));
        }
    }
    StereoCompressor comp;
    comp.prepare(48000);
    float p[] = {-20, 4, 1, 100, 0};
    comp.set(true, p);
    l.fill(1); r.fill(.25f); comp.process(l.data(), r.data(), l.size());
    assert(std::abs(l.back() - std::pow(10.f, -15.f / 20)) < .005f);
    assert(std::abs(r.back() - l.back() * .25f) < 1e-6f);
    comp.set(false, p);
    l.fill(.5f); r.fill(.2f); comp.process(l.data(), r.data(), l.size());
    assert(l.back() == .5f && r.back() == .2f);
    // First three bands stay flat; the optional fourth band and each cut
    // are checked on both stereo lanes after the coefficient ramp.
    const float neutral[] = {155, 0, 1, 1800, 0, 1, 5000, 0, 1};
    const auto amplitude = [&](float hz, const float* tone, bool eqOn,
                               bool deEsserOn = false, float input = .1f,
                               const float* fifth = nullptr, float focus = 6500.f, unsigned upperCount = 1) {
        arsonplay::dsp::StereoEq eq;
        arsonplay::dsp::StereoDeEsser deEsser;
        eq.prepare(48000);
        deEsser.prepare(48000);
        eq.set(eqOn, neutral, tone, fifth, upperCount);
        deEsser.set(deEsserOn, -26, 12, focus);
        double signal = 0, transformed = 0;
        for (int block = 0; block < 125; ++block) {
            for (unsigned i = 0; i < l.size(); ++i) {
                l[i] = input * std::sin(6.283185307179586 * hz * (block * l.size() + i) / 48000.0);
                r[i] = -l[i] * .5f;
                if (block >= 100) signal += l[i] * l[i];
            }
            eq.process(l.data(), r.data(), static_cast<int>(l.size()));
            deEsser.process(l.data(), r.data(), static_cast<int>(l.size()));
            if (block >= 100) for (unsigned i = 0; i < l.size(); ++i) {
                assert(std::isfinite(l[i]) && std::abs(r[i] + l[i] * .5f) < .00003f);
                transformed += l[i] * l[i];
            }
        }
        return std::sqrt(transformed / signal);
    };
    const float fourth[] = {6500, 6, 1, 0, 0};
    const float fifth[] = {11000, -9, 2, 0, 0};
    assert(amplitude(11000, nullptr, true, false, .1f, fifth) < .37);
    assert(amplitude(11000, nullptr, false, false, .1f, fifth) == 1.);
    assert(amplitude(10000, nullptr, false, true, .35f, nullptr, 10000) < .5);
    assert(amplitude(3500, nullptr, false, true, .35f, nullptr, 10000) > .86);
    const float upper[] = {15500, 0, 1, 40, 0, 1, 330, 0, 1,
        800, 0, 1, 3100, 0, 1, 7400, 6, 2};
    assert(amplitude(7400, nullptr, true, false, .1f, upper, 6500, 6) > 1.95);
    assert(amplitude(7400, nullptr, false, false, .1f, upper, 6500, 6) == 1.);
    const float highPass[] = {6500, 0, 1, 150, 0};
    const float lowPass[] = {6500, 0, 1, 0, 3500};
    assert(amplitude(6500, fourth, true) > 1.95);
    assert(amplitude(6500, fourth, false) == 1.0);
    assert(amplitude(40, highPass, true) < .08 && amplitude(1000, highPass, true) > .98);
    assert(amplitude(10000, lowPass, true) < .1 && amplitude(400, lowPass, true) > .98);
    assert(amplitude(6500, nullptr, false, true, .35f) < .5);
    assert(amplitude(500, nullptr, false, true, .35f) > .97);
    assert(amplitude(6500, nullptr, false, false, .35f) == 1.0);
    std::cout << "Channel EQ, HPF/LPF, split-band de-esser and compressor: PASS\n";
}
