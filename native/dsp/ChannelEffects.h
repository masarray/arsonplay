#pragma once
#include <algorithm>
#include <array>
#include <cmath>

namespace arsonplay::dsp {
namespace detail {
inline float finite(float x, float fallback, float lo, float hi) noexcept {
    return std::clamp(std::isfinite(x) ? x : fallback, lo, hi);
}
}

// Three linked-control, independent-state stereo peaking biquads.
// Coefficients change only on a new control snapshot; interpolation is bounded,
// and no allocation, lock, lookahead or extra buffering occurs in process().
class StereoEq {
    struct Band {
        using Coeff = std::array<double, 5>;
        Coeff value{1, 0, 0, 0, 0}, target{1, 0, 0, 0, 0}, step{};
        std::array<double, 2> z1{}, z2{};
        int remaining = 0;
        bool flat = true;
        void set(const Coeff& c) noexcept {
            if (c == target) return;
            target = c;
            remaining = 128;
            flat = false;
            for (int i = 0; i < 5; ++i) step[i] = (target[i] - value[i]) / remaining;
        }
        float sample(float x, int lane) noexcept {
            const double y = value[0] * x + z1[lane];
            z1[lane] = value[1] * x - value[3] * y + z2[lane];
            z2[lane] = value[2] * x - value[4] * y;
            if (std::abs(z1[lane]) < 1e-24) z1[lane] = 0;
            if (std::abs(z2[lane]) < 1e-24) z2[lane] = 0;
            return static_cast<float>(y);
        }
        void process(float* l, float* r, int n) noexcept {
            if (flat) return;
            for (int i = 0; i < n; ++i) {
                if (remaining > 0) {
                    for (int j = 0; j < 5; ++j) value[j] += step[j];
                    if (--remaining == 0) {
                        value = target;
                        if (target == Coeff{1, 0, 0, 0, 0}) {
                            z1 = {}; z2 = {}; flat = true;
                            return; // remaining samples already contain dry signal
                        }
                    }
                }
                l[i] = sample(l[i], 0);
                r[i] = sample(r[i], 1);
            }
        }
    };
    std::array<Band, 3> bands{};
    double rate = 48000;
public:
    void prepare(double sampleRate) noexcept {
        rate = std::clamp(sampleRate, 8000.0, 384000.0);
        bands = {};
    }
    void set(bool enabled, const float* p) noexcept {
        constexpr double pi = 3.14159265358979323846;
        for (int i = 0; i < 3; ++i) {
            const auto* b = p + i * 3;
            const double gain = detail::finite(b[1], 0, -18, 18);
            if (!enabled || std::abs(gain) < 1e-5) {
                bands[i].set({1, 0, 0, 0, 0}); continue;
            }
            const double hz = std::min<double>(detail::finite(b[0], 1000, 20, 20000), rate * .475);
            const double q = detail::finite(b[2], 1, .2f, 12);
            const double a = std::pow(10.0, gain / 40), w = 2 * pi * hz / rate;
            const double alpha = std::sin(w) / (2 * q), b1 = -2 * std::cos(w), a0 = 1 + alpha / a;
            bands[i].set({(1 + alpha * a) / a0, b1 / a0, (1 - alpha * a) / a0,
                b1 / a0, (1 - alpha / a) / a0});
        }
    }
    void process(float* l, float* r, int n) noexcept {
        for (auto& b : bands) b.process(l, r, n);
    }
};

// Stereo-linked peak compressor, fixed 16-sample control interval and gain
// interpolation. Attack/release affect attenuation, not signal buffering.
class StereoCompressor {
    static constexpr int interval = 16;
    double rate = 48000;
    float threshold = -34, ratio = 2, makeup = 0, attack = 0, release = 0;
    float peak = 0, reduction = 0, gain = 1, target = 1, step = 0;
    int remaining = interval;
    bool enabled = false;
public:
    void prepare(double sampleRate) noexcept {
        rate = std::clamp(sampleRate, 8000.0, 384000.0);
        peak = reduction = step = 0; gain = target = 1; remaining = interval; enabled = false;
    }
    void set(bool on, const float* p) noexcept {
        enabled = on;
        threshold = detail::finite(p[0], -34, -90, 0);
        ratio = detail::finite(p[1], 2, 1, 12);
        const auto coefficient = [&](float ms) {
            return static_cast<float>(-std::expm1(-1000.0 * interval / (rate * ms)));
        };
        attack = coefficient(detail::finite(p[2], 13, 1, 100));
        release = coefficient(detail::finite(p[3], 120, 10, 1000));
        makeup = detail::finite(p[4], 0, 0, 24);
        if (!enabled) {
            peak = reduction = 0; target = 1; remaining = interval;
            step = (1 - gain) / interval;
        }
    }
    float reductionDb() const noexcept { return enabled ? reduction : 0.f; }
    void process(float* l, float* r, int n) noexcept {
        if (!enabled && gain == 1 && target == 1) return;
        for (int i = 0; i < n; ++i) {
            if (enabled) peak = std::max({peak, std::abs(l[i]), std::abs(r[i])});
            gain += step;
            l[i] *= gain; r[i] *= gain;
            if (--remaining == 0) {
                gain = target;
                if (enabled) {
                    const float db = 20.f * std::log10(std::max(peak, 1e-8f));
                    const float desired = std::max(0.f, db - threshold) * (1.f - 1.f / ratio);
                    reduction += (desired - reduction) * (desired > reduction ? attack : release);
                    target = std::pow(10.f, (makeup - reduction) * .05f);
                } else { target = 1; }
                peak = 0; step = (target - gain) / interval; remaining = interval;
            }
        }
    }
};
} // namespace arsonplay::dsp
