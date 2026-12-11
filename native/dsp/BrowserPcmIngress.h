#pragma once
#include "PcmSource.h"
#include <cmath>
#include <array>

namespace arsonplay {
// Stable virtual source identities are independent of channel ordinals.
// The legacy renderer translates its route codes at the boundary only.
enum class VirtualSourceId : unsigned { Player = 1, Browser = 3 };
constexpr int browserRoute = 6;

// Separate browser producer/consumer transport; no second renderer or output.
// One non-RT browser producer owns begin/end/push. The render owner drains
// once per block, including when no channel has a browser patch.
// Initial qualification uses fixed-rate PCM. Independent-clock drift and
// device presentation timing need qualification before production admission.
class BrowserPcmIngress final {
public:
    void start() noexcept { queue.playing(false); queue.reset(); queue.playing(true); }
    void stop() noexcept { queue.playing(false); queue.reset(); }
    unsigned pending() const noexcept { return queue.pending(); }
    unsigned push(const float* pcm, unsigned frames, unsigned rate) noexcept {
        if (!pcm || rate < 8000 || rate > 384000) return 0;
        // Admit an entire packet or leave it with the producer, never an
        // unnoticed partial write. Fixed-size scratch and bounded work.
        if (frames == 0 || frames > maxPacket || frames > queue.writable()) return 0;
        for (unsigned i = 0; i < frames * 2; ++i)
            scratch[i] = std::isfinite(pcm[i]) ? pcm[i] : 0.f;
        return queue.push(scratch.data(),frames,rate);
    }
    void render(StereoFrame* out,unsigned count,unsigned rate) noexcept {
        queue.render(out,count,rate);
    }
    static constexpr unsigned maxPacket=2048;
private:
    PcmSource queue;
    std::array<float,maxPacket*2> scratch{};
};
}
