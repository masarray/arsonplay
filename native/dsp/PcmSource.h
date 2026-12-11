#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>

namespace arsonplay {
struct StereoFrame {
    float left = 0.f;
    float right = 0.f;
};

// The decoder owns write/reset. The audio callback owns read/phase.
class PcmSource {
public:
    unsigned writable() const noexcept {
        return capacity - (write_.load(std::memory_order_relaxed) - read_.load(std::memory_order_acquire));
    }

    unsigned push(const float* samples, unsigned frames, unsigned rate) noexcept {
        const auto write = write_.load(std::memory_order_relaxed);
        const auto room = capacity - (write - read_.load(std::memory_order_acquire));
        const auto count = std::min(room, frames);
        for (unsigned i = 0; i < count; ++i) {
            ring_[(write + i) % capacity] = {{samples[2 * i], samples[2 * i + 1]}, rate};
        }
        write_.store(write + count, std::memory_order_release);
        return count;
    }

    void reset() noexcept {
        flush_.store(write_.load(std::memory_order_relaxed), std::memory_order_relaxed);
        revision_.fetch_add(1, std::memory_order_release);
    }

    void playing(bool enabled) noexcept { playing_.store(enabled, std::memory_order_release); }

    unsigned pending() const noexcept {
        return write_.load(std::memory_order_acquire) - read_.load(std::memory_order_acquire);
    }

    // Decoder/playback-thread clock in SOURCE frames retired by the mixer.
    // Not a hardware presentation clock. Reset invalidates prior epochs
    // immediately; the RT owner publishes the new epoch after flushing.
    unsigned consumedFrames() const noexcept {
        const auto revision = revision_.load(std::memory_order_acquire);
        if (appliedRevision_.load(std::memory_order_acquire) != revision) return 0;
        return read_.load(std::memory_order_acquire) - flush_.load(std::memory_order_relaxed);
    }

    void render(StereoFrame* output, unsigned count, unsigned rate, unsigned liveTarget = 0) noexcept {
        auto read = read_.load(std::memory_order_relaxed);
        const auto revision = revision_.load(std::memory_order_acquire);
        if (revision != seenRevision_) {
            read = flush_.load(std::memory_order_relaxed);
            phase_ = 0;
            livePrimed_ = false;
            seenRevision_ = revision;
        }
        const auto write = write_.load(std::memory_order_acquire);
        const auto active = playing_.load(std::memory_order_acquire);
        // File playback follows its decoder clock. Live content prebuffers only
        // after start/underrun and tracks small independent clock differences.
        const auto buffered = write - read;
        double drift = 1.0;
        if (liveTarget != 0) {
            if (!active || buffered == 0) livePrimed_ = false;
            if (active && buffered >= liveTarget) livePrimed_ = true;
            const auto error = (static_cast<double>(buffered) - liveTarget) / liveTarget;
            drift += std::clamp(error * .004, -.004, .004);
        }
        for (unsigned i = 0; i < count; ++i) {
            output[i] = {};
            if (!active || read == write || (liveTarget != 0 && !livePrimed_)) continue;
            const auto& a = ring_[read % capacity];
            const auto& b = write - read > 1 ? ring_[(read + 1) % capacity] : a;
            const auto mix = static_cast<float>(phase_);
            output[i] = {
                a.sample.left + (b.sample.left - a.sample.left) * mix,
                a.sample.right + (b.sample.right - a.sample.right) * mix
            };
            phase_ += static_cast<double>(a.rate) / rate * drift;
            const auto advance = static_cast<unsigned>(phase_);
            read += std::min(advance, write - read);
            phase_ -= advance;
        }
        if (liveTarget != 0 && read == write) livePrimed_ = false;
        read_.store(read, std::memory_order_release);
        if (appliedRevision_.load(std::memory_order_relaxed) != seenRevision_)
            appliedRevision_.store(seenRevision_, std::memory_order_release);
    }

private:
    struct Sample { StereoFrame sample{}; unsigned rate = 48000; };
    static constexpr unsigned capacity = 16384;
    std::array<Sample, capacity> ring_{};
    std::atomic<unsigned> write_{0}, read_{0}, flush_{0}, revision_{0};
    std::atomic<bool> playing_{false};
    static_assert(std::atomic<unsigned>::is_always_lock_free);
    std::atomic<unsigned> appliedRevision_{0};
    unsigned seenRevision_ = 0;
    double phase_ = 0;
    bool livePrimed_ = false;
};
}
