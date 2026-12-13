#include "../dsp/MediaPlaybackIngress.h"
#include <array>
#include <cassert>
#include <cmath>
#include <iostream>
using namespace arsonplay;
int main() {
    constexpr unsigned n=256;
    std::array<float,n*2> input{};
    std::array<StereoFrame,n> out{};
    for(unsigned i=0;i<n;++i){ input[2*i]=.12f*std::sin(i*.13f);input[2*i+1]=.09f*std::cos(i*.07f); }
    media::setPlaying(true);
    media::setSpatialEnabled(false);
    media::resetDecoded();
    assert(media::pushDecoded(input.data(),n,48000)==n);
    media::render(out.data(),n,48000);
    for(unsigned i=0;i<n;++i) assert(out[i].left==input[2*i] && out[i].right==input[2*i+1]);
    media::setSpatialEnabled(true);
    media::resetDecoded();
    double delta=0.;
    for(int b=0;b<8;++b){
        assert(media::pushDecoded(input.data(),n,48000)==n);
        media::render(out.data(),n,48000);
        for(unsigned i=0;i<n;++i){
            assert(std::isfinite(out[i].left) && std::isfinite(out[i].right));
            delta+=std::abs(out[i].left-input[2*i])+std::abs(out[i].right-input[2*i+1]);
        }
    }
    assert(delta>1. && media::spatialStatus()==media::SpatialStatus::Ready);
    media::setSpatialEnabled(false);
    for(int b=0;b<2;++b){
        assert(media::pushDecoded(input.data(),n,48000)==n);
        media::render(out.data(),n,48000);
    }
    for(unsigned i=0;i<n;++i) assert(out[i].left==input[2*i] && out[i].right==input[2*i+1]);
    media::setSpatialEnabled(true);
    media::resetDecoded();
    assert(media::pushDecoded(input.data(),n,96000)==n);
    assert(media::spatialStatus()==media::SpatialStatus::UnsupportedRate);
    media::render(out.data(),n,96000);
    for(unsigned i=0;i<n;++i) assert(out[i].left==input[2*i] && out[i].right==input[2*i+1]);
    media::resetDecoded();
    media::setSpatialEnabled(false);
    unsigned total=0;
    while(auto written=media::pushDecoded(input.data(),n,48000))total+=written;
    assert(total==16384 && media::pending()==total);
    media::render(out.data(),n,48000);
    assert(media::pushDecoded(input.data(),n,48000)==n);
    browser::setSpatialEnabled(false);browser::setPlaying(true);browser::resetDecoded();
    std::array<float,n*2> other{};other.fill(.25f);
    assert(browser::pushDecoded(other.data(),n,48000)==n);
    const auto queued=media::pending();browser::render(out.data(),n,48000);
    assert(out[0].left==.25f&&media::pending()==queued);
    browser::resetDecoded();browser::setPlaying(false);assert(media::pending()==queued);
    // The live lane primes separately and applies backpressure by packet.
    constexpr unsigned packet = 1024;
    std::array<float, packet * 2> live{};
    for (unsigned i = 0; i < packet; ++i) {
        live[2 * i] = .25f;
        live[2 * i + 1] = -.5f;
    }
    browser::setPlaying(true);
    browser::render(out.data(), n, 48000); // apply the previous reset
    assert(browser::pushLive(live.data(), packet, 48000));
    browser::render(out.data(), n, 48000);
    assert(out[0].left == 0.f && browser::pending() == packet);
    assert(browser::pushLive(live.data(), packet, 48000));
    browser::render(out.data(), n, 48000);
    assert(out[0].left == .25f && out[0].right == -.5f && media::pending() == queued);
    assert(browser::pushLive(live.data(), packet, 48000));
    assert(browser::pushLive(live.data(), packet, 48000));
    const auto buffered = browser::pending();
    assert(!browser::pushLive(live.data(), packet, 48000) && browser::pending() == buffered);
    browser::resetDecoded();
    browser::render(out.data(), n, 48000);
    assert(out[0].left == 0.f && browser::pending() == 0 && media::pending() == queued);
    browser::setSpatialEnabled(true);
    delta = 0.;
    for (unsigned b = 0; b < 10; ++b) {
        assert(browser::pushLive(live.data(), packet, 48000));
        for (unsigned i = 0; i < packet; i += n) {
            browser::render(out.data(), n, 48000);
            if (b >= 2) for (const auto& frame : out) {
                assert(std::isfinite(frame.left) && std::isfinite(frame.right));
                delta += std::abs(frame.left - .25f) + std::abs(frame.right + .5f);
            }
        }
    }
    assert(delta > 1. && browser::azimuth() >= 0);
    assert(browser::spatialStatus() == media::SpatialStatus::Ready && media::pending() == queued);
    // Update the Browser processor while both sources own queued PCM.
    const browser::SpatialControls fixed{12.f, 127.f, 24.f, -12.f, 2.7f, 7.f, 2.f, .4f, .63f, 0.f, 1.f, 3.f, 1.f, -60.f};
    assert(browser::setSpatialControls(fixed));
    assert(browser::pushLive(live.data(), packet, 48000));
    assert(browser::azimuth() == 300 && media::pending() == queued);
    auto invalid = fixed;
    invalid[4] = .5f;
    assert(!browser::setSpatialControls(invalid));
    browser::resetDecoded();
    browser::render(out.data(), n, 48000);
    assert(browser::pushLive(live.data(), packet, 48000));
    assert(browser::azimuth() == 300);
    browser::resetDecoded();
    browser::render(out.data(), n, 96000);
    assert(browser::pushLive(live.data(), packet, 96000));
    assert(browser::spatialStatus() == media::SpatialStatus::UnsupportedRate && browser::azimuth() == -1);
    std::cout<<"Player and Browser SonKu ingress: PCM, bypass, rate fallback and bounded queue PASS\n";
}
