#include "../dsp/PcmSource.h"

#include <array>
#include <cassert>
#include <cmath>

int main() {
    arsonplay::PcmSource source;
    std::array<arsonplay::StereoFrame, 8> out{};
    const std::array<float, 8> stereo{0.f, .2f, .2f, .4f, .4f, .6f, .6f, .8f};

    assert(source.push(stereo.data(), 4, 24000) == 4);
    source.render(out.data(), out.size(), 48000);
    assert(source.pending() == 4);
    assert(source.consumedFrames() == 0);
    assert(out[2].left == 0.f && out[2].right == 0.f);

    source.playing(true);
    source.render(out.data(), out.size(), 48000);
    assert(std::abs(out[1].left - .1f) < .0001f);
    assert(std::abs(out[1].right - .3f) < .0001f);
    assert(out[6].left == .6f);
    assert(source.pending() == 0);
    assert(source.consumedFrames() == 4); // source rate, not output rate
    source.render(out.data(), out.size(), 48000);
    assert(source.consumedFrames() == 4); // underrun does not advance media time

    assert(source.push(stereo.data(), 4, 48000) == 4);
    source.reset();
    assert(source.consumedFrames() == 0);
    const std::array<float, 2> replacement{-.25f, .25f};
    assert(source.push(replacement.data(), 1, 48000) == 1);
    source.render(out.data(), 2, 48000);
    assert(out[0].left == -.25f && out[0].right == .25f);
    assert(out[1].left == 0.f && out[1].right == 0.f);
    assert(source.pending() == 0);
    assert(source.consumedFrames() == 1);
    source.playing(false);
    assert(source.push(stereo.data(), 4, 48000) == 4);
    source.render(out.data(), out.size(), 48000);
    assert(source.consumedFrames() == 1);
    source.playing(true);
    source.render(out.data(), out.size(), 24000);
    assert(source.consumedFrames() == 5);
}
