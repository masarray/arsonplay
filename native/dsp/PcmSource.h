#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <type_traits>

namespace arsonplay {
struct StereoFrame {
    float left = 0.f;
    float right = 0.f;
};

// The decoder owns write/reset. The audio callback owns read/phase.
template<bool TrackAzimuth = false>
class PcmSource {
public:
    unsigned writable() const noexcept {
        return capacity - (write_.load(std::memory_order_relaxed) - read_.load(std::memory_order_acquire));
    }

    unsigned push(const float* samples, unsigned frames, unsigned rate,
                  float firstAngle = -1.f, float endAngle = -1.f) noexcept {
        const auto write = write_.load(std::memory_order_relaxed);
        const auto room = capacity - (write - read_.load(std::memory_order_acquire));
        const auto count = std::min(room, frames);
        float angleStep = 0.f;
        if constexpr (TrackAzimuth) {
            if (firstAngle >= 0.f && count != 0) {
                // The producer measures the start and end of the DSP block.
                // Follow its short arc even when crossing north in either direction.
                auto delta = endAngle - firstAngle;
                if (delta > 180.f) delta -= 360.f;
                if (delta < -180.f) delta += 360.f;
                angleStep = delta / frames;
            }
        }
        for (unsigned i = 0; i < count; ++i) {
            const auto index = (write + i) % capacity;
            ring_[index] = {{samples[2 * i], samples[2 * i + 1]}, rate};
            if constexpr (TrackAzimuth) {
                auto angle = firstAngle;
                if (angle >= 0.f) {
                    angle += angleStep * i;
                    if (angle < 0.f) angle += 360.f;
                    if (angle >= 360.f) angle -= 360.f;
                }
                angles_[index] = angle;
            }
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

    float renderedAzimuth() const noexcept {
        static_assert(TrackAzimuth);
        const auto revision = revision_.load(std::memory_order_acquire);
        if (!playing_.load(std::memory_order_acquire) ||
            appliedRevision_.load(std::memory_order_acquire) != revision) return -1.f;
        return renderedAngle_.load(std::memory_order_relaxed);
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
        // Remember the final emitted sample, including a partial output block.
        // Read its tag before releasing the slots back to the producer.
        unsigned lastEmitted = capacity;
        for (unsigned i = 0; i < count; ++i) {
            output[i] = {};
            if (!active || read == write || (liveTarget != 0 && !livePrimed_)) continue;
            if constexpr (TrackAzimuth) lastEmitted = read % capacity;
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
        if constexpr (TrackAzimuth)
            renderedAngle_.store(lastEmitted == capacity ? -1.f : angles_[lastEmitted], std::memory_order_relaxed);
        read_.store(read, std::memory_order_release);
        if (appliedRevision_.load(std::memory_order_relaxed) != seenRevision_)
            appliedRevision_.store(seenRevision_, std::memory_order_release);
    }

private:
    struct Sample { StereoFrame sample{}; unsigned rate = 48000; };
    static constexpr unsigned capacity = 16384;
    std::array<Sample, capacity> ring_{};
    std::conditional_t<TrackAzimuth, std::array<float, capacity>, std::array<float, 0>> angles_{};
    static_assert(!TrackAzimuth || std::atomic<float>::is_always_lock_free);
    std::atomic<float> renderedAngle_{-1.f};
    std::atomic<unsigned> write_{0}, read_{0}, flush_{0}, revision_{0};
    std::atomic<bool> playing_{false};
    static_assert(std::atomic<unsigned>::is_always_lock_free);
    std::atomic<unsigned> appliedRevision_{0};
    unsigned seenRevision_ = 0;
    double phase_ = 0;
    bool livePrimed_ = false;
};
}
