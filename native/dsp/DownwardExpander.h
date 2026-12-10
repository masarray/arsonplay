#pragma once
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace arsonplay::dsp {
struct ExpanderParams {
    float thresholdDb = -56.0f, depthDb = 31.0f, ratio = 3.0f, kneeDb = 12.0f;
    float attackMs = 18.0f, releaseMs = 470.0f, holdMs = 40.0f;
};

// Continuous downward expansion in dB, with a quadratic soft knee and finite range.
inline float expansionDb(float inputDb, const ExpanderParams& p) noexcept {
    if (!std::isfinite(inputDb)) inputDb = -160.0f;
    const float d = p.thresholdDb - inputDb, half = p.kneeDb * 0.5f;
    const float shaped = p.kneeDb > 0.0f && d > -half && d < half
        ? (d + half) * (d + half) / (2.0f * p.kneeDb) : std::max(0.0f, d);
    return std::clamp((p.ratio - 1.0f) * shaped, 0.0f, p.depthDb);
}

// One instance per linked stereo channel; prepare/reset/setParams belong to the
// audio owner, never concurrently with process(). No allocation, lock or I/O.
class DownwardExpander {
public:
    static constexpr int controlFrames = 16;
    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::isfinite(sampleRate) ? std::clamp(sampleRate, 8000.0, 384000.0) : 48000.0;
        setParams(params_); reset();
    }
    void setParams(ExpanderParams p) noexcept {
        const auto finite = [](float v, float fallback, float lo, float hi) {
            return std::clamp(std::isfinite(v) ? v : fallback, lo, hi);
        };
        p.thresholdDb = finite(p.thresholdDb, -56, -90, 0);
        p.depthDb = finite(p.depthDb, 31, 0, 80);
        p.ratio = finite(p.ratio, 3, 1, 20);
        p.kneeDb = finite(p.kneeDb, 12, 0, 24);
        p.attackMs = finite(p.attackMs, 18, 1, 100);
        p.releaseMs = finite(p.releaseMs, 470, 10, 1000);
        p.holdMs = finite(p.holdMs, 40, 0, 500);
        params_ = p;
        const auto coeff = [&](float ms) { return float(-std::expm1(-1000.0 * controlFrames / (sampleRate_ * ms))); };
        opening_ = coeff(p.attackMs); closing_ = coeff(p.releaseMs);
        detectorDecay_ = float(std::exp(-1000.0 / (sampleRate_ * 10.0)));
        holdFrames_ = std::uint32_t(sampleRate_ * p.holdMs / 1000.0);
        holdRemaining_ = std::min(holdRemaining_, holdFrames_);
    }
    void reset() noexcept {
        detector_ = attenuation_ = step_ = 0.0f; gain_ = nextGain_ = 1.0f;
        remaining_ = controlFrames; holdRemaining_ = 0;
    }
    const ExpanderParams& params() const noexcept { return params_; }
    float appliedGain() const noexcept { return gain_; }
    float appliedReductionDb() const noexcept { return -20.0f * std::log10(std::max(gain_, 1.0e-8f)); }
    void process(float* left, float* right, std::size_t frames) noexcept {
        if (!left) return;
        if (right == left) right = nullptr;
        for (std::size_t i = 0; i < frames; ++i) {
            const float l = std::isfinite(left[i]) ? left[i] : 0.0f;
            const float r = right && std::isfinite(right[i]) ? right[i] : 0.0f;
            detector_ = std::max(std::max(std::abs(l), std::abs(r)), detector_ * detectorDecay_);
            if (detector_ < 1.0e-8f) detector_ = 0.0f;
            gain_ += step_;
            left[i] = l * gain_;
            if (right) right[i] = r * gain_;
            if (--remaining_ == 0) {
                gain_ = nextGain_; // eliminate interpolation roundoff at interval boundary
                const float db = 20.0f * std::log10(std::max(detector_, 1.0e-8f));
                if (db >= params_.thresholdDb + params_.kneeDb * 0.5f) holdRemaining_ = holdFrames_;
                else holdRemaining_ = holdRemaining_ > controlFrames ? holdRemaining_ - controlFrames : 0;
                const float target = holdRemaining_ ? 0.0f : expansionDb(db, params_);
                attenuation_ += (target - attenuation_) * (target < attenuation_ ? opening_ : closing_);
                if (std::abs(attenuation_) < 1.0e-6f) attenuation_ = 0.0f;
                nextGain_ = std::pow(10.0f, -attenuation_ * 0.05f);
                step_ = (nextGain_ - gain_) / controlFrames;
                remaining_ = controlFrames;
            }
        }
    }
private:
    ExpanderParams params_{};
    double sampleRate_ = 48000.0;
    float detector_ = 0, detectorDecay_ = 0, attenuation_ = 0, opening_ = 0, closing_ = 0;
    float gain_ = 1, nextGain_ = 1, step_ = 0;
    int remaining_ = controlFrames;
    std::uint32_t holdFrames_ = 0, holdRemaining_ = 0;
};
} // namespace arsonplay::dsp
