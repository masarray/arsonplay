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

// Linked controls with independent left and right biquad states.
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
    std::array<Band, 10> bands{};
    Band highPass, lowPass;
    double rate = 48000;
public:
    void prepare(double sampleRate) noexcept {
        rate = std::clamp(sampleRate, 8000.0, 384000.0);
        bands = {}; highPass = {}; lowPass = {};
    }
    // The first three bands keep the original control layout. Extra holds
    // band four (Hz, dB, Q), HPF cutoff and LPF cutoff. Zero cutoff bypasses.
    // Upper bands are independent Hz, dB, Q triples.
    void set(bool enabled, const float* p, const float* extra = nullptr, const float* upper = nullptr, unsigned upperCount = 1) noexcept {
        for (unsigned i = 0; i < bands.size(); ++i) {
            const auto* b = i < 3 ? p + i * 3 : i == 3 ? extra :
                upper && i - 4 < upperCount ? upper + (i - 4) * 3 : nullptr;
            if (!enabled || !b || std::abs(detail::finite(b[1], 0, -18, 18)) < 1e-5) {
                bands[i].set({1, 0, 0, 0, 0});
                continue;
            }
            const double gain = detail::finite(b[1], 0, -18, 18);
            const double w = radians(b[0]);
            const double q = detail::finite(b[2], 1, .2f, 12);
            const double a = std::pow(10.0, gain / 40);
            const double alpha = std::sin(w) / (2 * q), b1 = -2 * std::cos(w), a0 = 1 + alpha / a;
            bands[i].set({(1 + alpha * a) / a0, b1 / a0, (1 - alpha * a) / a0,
                b1 / a0, (1 - alpha / a) / a0});
        }
        setCut(highPass, true, enabled && extra ? extra[3] : 0.f);
        setCut(lowPass, false, enabled && extra ? extra[4] : 0.f);
    }
    void process(float* l, float* r, int n) noexcept {
        highPass.process(l, r, n);
        lowPass.process(l, r, n);
        for (auto& b : bands) b.process(l, r, n);
    }
private:
    double radians(float hz) const noexcept {
        constexpr double twoPi = 6.28318530717958647692;
        return twoPi * std::min<double>(detail::finite(hz, 1000, 20, 20000), rate * .475) / rate;
    }
    void setCut(Band& band, bool high, float hz) noexcept {
        if (hz <= 0.f) {
            band.set({1, 0, 0, 0, 0});
            return;
        }
        const double w = radians(hz), cosine = std::cos(w);
        const double alpha = std::sin(w) * .7071067811865475;
        const double a0 = 1 + alpha;
        const double b = (high ? 1 + cosine : 1 - cosine) * .5 / a0;
        band.set({b, (high ? -2 : 2) * b, b, -2 * cosine / a0, (1 - alpha) / a0});
    }
};

// Stereo-linked split-band de-esser. A residual sibilance band is attenuated
// while the complementary signal remains dry. No delay or PCM buffering.
class StereoDeEsser {
    std::array<float, 2> z1{}, z2{};
    std::array<float, 3> coeff{}, target{}, step{};
    double rate = 48000;
    float focus = 6500.f;
    int ramp = 0;
    float attack = 0.f, release = 0.f;
    float threshold = .1f, maxAttenuation = 0.f, attenuation = 0.f;
public:
    void prepare(double sampleRate) noexcept {
        rate = std::clamp(sampleRate, 8000.0, 384000.0);
        focus = 6500.f;
        target = coefficients(focus);
        coeff = target;
        ramp = 0;
        attack = static_cast<float>(-std::expm1(-1000.0 / (rate * 2.5)));
        release = static_cast<float>(-std::expm1(-1000.0 / (rate * 68.0)));
        z1 = {}; z2 = {}; maxAttenuation = attenuation = 0.f;
    }
    void set(bool enabled, float thresholdDb, float reductionDb, float hz = 6500.f) noexcept {
        const auto next = detail::finite(hz, 6500.f, 2500.f, 12000.f);
        if (next != focus) {
            focus = next;
            target = coefficients(focus);
            ramp = 128;
            for (unsigned i = 0; i < coeff.size(); ++i) step[i] = (target[i] - coeff[i]) / ramp;
        }
        threshold = std::pow(10.f, detail::finite(thresholdDb, -26.f, -54.f, -6.f) * .05f);
        maxAttenuation = enabled ? 1.f - std::pow(10.f, -detail::finite(reductionDb, 8.f, 0.f, 15.f) * .05f) : 0.f;
    }
    void process(float* l, float* r, int n) noexcept {
        if (maxAttenuation == 0.f && attenuation < 1e-5f) {
            if (attenuation != 0.f) { z1 = {}; z2 = {}; attenuation = 0.f; }
            return;
        }
        for (int i = 0; i < n; ++i) {
            if (ramp > 0) {
                for (unsigned j = 0; j < coeff.size(); ++j) coeff[j] += step[j];
                if (--ramp == 0) coeff = target;
            }
            const float left = band(l[i], 0), right = band(r[i], 1);
            const float peak = std::max(std::abs(left), std::abs(right));
            const float reduction = peak > threshold ? std::min(maxAttenuation, .85f * (1.f - threshold / peak)) : 0.f;
            attenuation += (reduction - attenuation) * (reduction > attenuation ? attack : release);
            l[i] -= left * attenuation;
            r[i] -= right * attenuation;
        }
    }
private:
    std::array<float, 3> coefficients(float hz) const noexcept {
        const double w = 6.283185307179586 * std::min<double>(hz, rate * .34) / rate;
        const double alpha = std::sin(w) / 1.9;
        return {static_cast<float>(alpha / (1 + alpha)),
            static_cast<float>(-2 * std::cos(w) / (1 + alpha)),
            static_cast<float>((1 - alpha) / (1 + alpha))};
    }
    float band(float input, unsigned lane) noexcept {
        const float y = coeff[0] * input + z1[lane];
        const float next1 = z2[lane] - coeff[1] * y;
        const float next2 = -coeff[0] * input - coeff[2] * y;
        z1[lane] = std::abs(next1) > 1e-24f ? next1 : 0.f;
        z2[lane] = std::abs(next2) > 1e-24f ? next2 : 0.f;
        return y;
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
