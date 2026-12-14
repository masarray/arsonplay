#pragma once
#include "PcmSource.h"
#include <array>

namespace arsonplay::media {
// Separate ownership: only the serialized media decoder calls push/reset.
// The AAudio render callback can consume already-processed PCM; it has no
// spatial processor, preparation, worker waits or access to capture PCM.
enum class SpatialStatus : int { Waiting = 0, Ready = 1, UnsupportedRate = 2 };
void resetDecoded() noexcept;
unsigned pushDecoded(const float* stereo, unsigned frames, unsigned rate) noexcept;
void setPlaying(bool enabled) noexcept;
unsigned pending() noexcept;
unsigned consumedFrames() noexcept;
void setSpatialEnabled(bool enabled) noexcept;
SpatialStatus spatialStatus() noexcept;
void render(StereoFrame* output, unsigned count, unsigned rate) noexcept;
}

namespace arsonplay::browser {
using SpatialControls = std::array<float, 14>;
bool setSpatialControls(const SpatialControls& values) noexcept;
void resetDecoded() noexcept;
bool pushLive(const float* interleaved, unsigned frames, unsigned rate) noexcept;
unsigned pushDecoded(const float* stereo,unsigned frames,unsigned rate) noexcept;
void setPlaying(bool enabled) noexcept;
unsigned pending() noexcept;
void setSpatialEnabled(bool enabled) noexcept;
media::SpatialStatus spatialStatus() noexcept;
// Last SonKu position emitted into the mixer, or -1 while idle.
float azimuth() noexcept;
void render(StereoFrame* output,unsigned count,unsigned rate) noexcept;
}
