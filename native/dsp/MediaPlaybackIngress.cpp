#include "MediaPlaybackIngress.h"
#include "SonKuInsert.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>

namespace arsonplay::media {
namespace {
PcmSource queue;
dsp::SonKuInsert spatial;
std::atomic<bool> enabled{false};
std::atomic<SpatialStatus> status{SpatialStatus::Waiting};
static_assert(std::atomic<SpatialStatus>::is_always_lock_free);
// Exclusive decoder-side state; never read or modified by audio callbacks.
unsigned preparedRate = 0;
bool prepared = false;
}
void resetDecoded() noexcept {
    queue.reset();
    preparedRate = 0;
    prepared = false;
    status.store(SpatialStatus::Waiting, std::memory_order_release);
}
void setPlaying(bool value) noexcept { queue.playing(value); }
unsigned pending() noexcept { return queue.pending(); }
unsigned consumedFrames() noexcept { return queue.consumedFrames(); }
void setSpatialEnabled(bool value) noexcept { enabled.store(value, std::memory_order_release); }
SpatialStatus spatialStatus() noexcept { return status.load(std::memory_order_acquire); }

unsigned pushDecoded(const float* stereo, unsigned frames, unsigned rate) noexcept {
    // Reserve only what the existing SPSC queue can accept. Its sole
    // producer owns the write cursor; the consumer only frees capacity.
    // No processing of samples that would be discarded/retried on full.
    constexpr unsigned block = 256;
    const auto count = std::min({frames, queue.writable(), block});
    if (!count) return 0;
    const bool requested = enabled.load(std::memory_order_acquire);
    if (preparedRate != rate) {
        preparedRate = 0;
        prepared = false;
        status.store(SpatialStatus::Waiting, std::memory_order_release);
    }
    if (requested && preparedRate != rate) {
        preparedRate = rate;
        prepared = spatial.prepare(rate);
        status.store(prepared ? SpatialStatus::Ready : SpatialStatus::UnsupportedRate,
                     std::memory_order_release);
    }
    if (!prepared) return queue.push(stereo, count, rate);

    // Keep raw input intact. The existing playback queue is the only
    // transport; no additional buffering or deadline coupling to live DSP.
    std::array<float, block> left{}, right{};
    std::array<float, block * 2> interleaved{};
    for (unsigned i = 0; i < count; ++i) {
        left[i] = std::isfinite(stereo[2*i]) ? stereo[2*i] : 0.f;
        right[i] = std::isfinite(stereo[2*i+1]) ? stereo[2*i+1] : 0.f;
    }
    spatial.process(left.data(), right.data(), static_cast<int>(count), requested);
    for (unsigned i = 0; i < count; ++i) {
        interleaved[2*i] = left[i];
        interleaved[2*i+1] = right[i];
    }
    return queue.push(interleaved.data(), count, rate);
}
void render(StereoFrame* output, unsigned count, unsigned rate) noexcept {
    queue.render(output, count, rate);
}
}
