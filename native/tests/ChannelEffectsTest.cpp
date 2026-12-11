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
    std::cout << "Channel EQ/compressor: PASS\n";
}
