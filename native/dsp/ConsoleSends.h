#pragma once
#include "PcmSource.h"
#include <algorithm>
#include <array>
#include <cmath>

namespace arsonplay::dsp {

// Conventional wet returns. The callback only updates preallocated delay lines.
class ConsoleSends {
    static constexpr unsigned capacity = 65536, mask = capacity - 1;
    static constexpr std::array<float, 4> defaultTime{71.f, 250.f, 31.f, 18.f};
    static constexpr std::array<float, 4> minTime{40.f, 40.f, 12.f, 8.f};
    static constexpr std::array<float, 4> maxTime{145.f, 650.f, 80.f, 30.f};
    static constexpr std::array<float, 4> defaultShape{.55f, .38f, .29f, 2.f};
    static constexpr std::array<float, 4> maxShape{.72f, .72f, .65f, 6.f};

    struct Delay {
        std::array<StereoFrame, capacity> ring{};
        unsigned pos = 0;

        StereoFrame tap(unsigned n) const noexcept { return ring[(pos - n) & mask]; }
        void write(StereoFrame f) noexcept { ring[pos] = f; pos = (pos + 1) & mask; }

        StereoFrame interpolate(float samples) const noexcept {
            const auto offset = static_cast<unsigned>(samples);
            const auto a = tap(offset);
            const auto b = tap(offset + 1);
            const auto fraction = samples - static_cast<float>(offset);
            return {a.left + (b.left - a.left) * fraction, a.right + (b.right - a.right) * fraction};
        }
    };

    std::array<Delay, 4> delays{};
    std::array<float, 8> gain{};
    std::array<float, 4> length{}, shape{}, targetLength{}, targetShape{};
    float samplesPerMs = 48.f;
    float parameterSmoothing = .001f;
    unsigned phase = 0, period = 2;

public:
    void prepare(unsigned rate) noexcept {
        for (auto& delay : delays) {
            delay.ring.fill({});
            delay.pos = 0;
        }
        samplesPerMs = static_cast<float>(rate) * .001f;
        parameterSmoothing = 1.f / std::max(1.f, samplesPerMs * 20.f);
        period = std::max(2u, rate * 3u);
        phase = 0;
        gain.fill(0.f);
        setParameters(defaultTime, defaultShape);
        length = targetLength;
        shape = targetShape;
    }

    void setParameters(const float* values) noexcept {
        std::array<float, 4> time{}, shape{};
        for (unsigned b = 0; b < 4; ++b) {
            // Zero time is reserved for older prepared-control fixtures.
            time[b] = values[b] > 0.f ? values[b] : defaultTime[b];
            shape[b] = values[b] > 0.f ? values[b + 4] : defaultShape[b];
        }
        setParameters(time, shape);
    }

    void process(const std::array<StereoFrame, 8>& in, const float* targets,
                 std::array<StereoFrame, 8>& out) noexcept {
        for (unsigned b = 0; b < 8; ++b) gain[b] += (targets[b] - gain[b]) * .006f;
        for (unsigned b = 0; b < 4; ++b) out[b] = {in[b].left * gain[b], in[b].right * gain[b]};
        for (unsigned b = 0; b < 4; ++b) {
            auto& delay = delays[b];
            const auto x = in[b + 4];
            length[b] += (targetLength[b] - length[b]) * parameterSmoothing;
            shape[b] += (targetShape[b] - shape[b]) * parameterSmoothing;
            const auto triangle = static_cast<float>(std::min(phase, period - phase)) / static_cast<float>(period / 2);
            const float modulation = b == 3 ? triangle * shape[b] * samplesPerMs : 0.f;
            const float samples = std::clamp(length[b] + modulation, 1.f, float(capacity - 2));
            auto wet = delay.interpolate(samples);
            if (b == 0 || b == 2) {
                const auto early = delay.tap(std::max(1u, static_cast<unsigned>(samples) / 2));
                wet = {wet.left * .65f + early.right * .35f, wet.right * .65f + early.left * .35f};
            }
            const float feedback = b == 3 ? 0.f : shape[b];
            delay.write({std::clamp(x.left + wet.right * feedback, -4.f, 4.f),
                         std::clamp(x.right + wet.left * feedback, -4.f, 4.f)});
            out[b + 4] = {wet.left * gain[b + 4], wet.right * gain[b + 4]};
        }
        if (++phase >= period) phase = 0;
    }

private:
    void setParameters(const std::array<float, 4>& time, const std::array<float, 4>& settings) noexcept {
        for (unsigned b = 0; b < 4; ++b) {
            targetLength[b] = std::clamp(std::clamp(time[b], minTime[b], maxTime[b]) * samplesPerMs,
                                         1.f, float(capacity - 2));
            targetShape[b] = std::clamp(settings[b], 0.f, maxShape[b]);
        }
    }
};
}
