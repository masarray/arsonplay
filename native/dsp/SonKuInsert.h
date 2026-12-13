// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
// Exact P9.9 main-product DSP profile from ArSonMix
// 69133189e0a2a7870569add466979347671d0da1 CMakeLists.txt.
// The JUCE host defines are not needed by the portable PCM core.
#define SONKU_P7_MEASURED_ELEVATION_RESEARCH 1
#define SONKU_P71_DIRECT_XYZ_RESEARCH 1
#define SONKU_P72_NATIVE_XYZ_RT 1
#define SONKU_P75_MUSIC_SAFE_RESEARCH 1
#define SONKU_P80_TRANSPARENT_BASS_RESEARCH 1
#define SONKU_P82_MULTIBAND_ROOM_RESEARCH 1
#define SONKU_P83_PHYSICAL_SPEAKER_RESEARCH 1
#define SONKU_P84_SINGLE_CORE_FUSION_RESEARCH 1
#define SONKU_P85_WORLD_COHERENCE_RESEARCH 1
#define SONKU_P86_HORIZONTAL_FOCUS_RESEARCH 1
#define SONKU_P87_MUSIC_BODY_RESEARCH 1
#define SONKU_P88_PERCEPTUAL_ALIGNMENT_RESEARCH 1
#define SONKU_P89_DEPTH_COHERENCE_RESEARCH 1
#define SONKU_P90_TRUE_EXTERNAL_RESEARCH 1
#define SONKU_P94_FRONT_BACK_DEPTH_RESEARCH 1
#define SONKU_P95_MUSICAL_PRESENCE_RESEARCH 1
#define SONKU_P96_DISTANCE_REINFORCEMENT_RESEARCH 1
#define SONKU_P97_STAGE_IMPACT_RESEARCH 1
#define SONKU_P98_SCENE_VOICING_RESEARCH 1
#define SONKU_P99_MUSICAL_VOCAL_DEPTH_RESEARCH 1
#include "sonku/SonKuP99DefaultOrbitStage.h"
#include <array>
#include <algorithm>
#include <cmath>

namespace arsonplay::dsp {
// Media-only processor. The existing decoder worker owns prepare and process.
// Never instantiate in a live capture, monitor, or MAIN callback.
// Enable/disable uses a bounded ramp; no additional audio FIFO.
class SonKuInsert final {
public:
    bool prepare(double rate) noexcept {
        blend_ = 0.f;
        core_.optInP99ForSonKuInsert();
        core_.optInSonKuP106(true, true);
        ready_ = core_.prepare(rate, armix::sonku::SonKuReflectionProfile::SixSurfaceKemarResearch)
            && core_.setSettings(armix::sonku::p99::DefaultOrbitStage::settings());
        return ready_;
    }
    void process(float* left, float* right, int frames, bool enabled) noexcept {
        if (!ready_ || (!enabled && blend_ == 0.f)) return;
        constexpr int block = 64;
        constexpr float step = 1.f / 256.f;
        std::array<float, block> dryL{}, dryR{};
        for (int offset = 0; offset < frames; offset += block) {
            const int count = std::min(block, frames - offset);
            if (!enabled && blend_ == 0.f) break;
            auto* l = left + offset;
            auto* r = right + offset;
            std::copy_n(l, count, dryL.data());
            std::copy_n(r, count, dryR.data());
            core_.process(l, r, count);
            for (int i = 0; i < count; ++i) {
                blend_ = enabled ? std::min(1.f, blend_ + step) : std::max(0.f, blend_ - step);
                l[i] = std::isfinite(l[i]) ? dryL[i] + (l[i] - dryL[i]) * blend_ : dryL[i];
                r[i] = std::isfinite(r[i]) ? dryR[i] + (r[i] - dryR[i]) * blend_ : dryR[i];
            }
        }
    }
    void applySettings(const armix::sonku::Settings& settings) noexcept {
        if (ready_) core_.setSettings(settings);
    }
    double azimuth() const noexcept { return core_.azimuthDegrees(); }
private:
    armix::sonku::SonKuSpatialCore core_{};
    float blend_ = 0.f;
    bool ready_ = false;
};
} // namespace arsonplay::dsp
