#pragma once

#include "PcmSource.h"
#include <algorithm>
#include <array>

namespace arsonplay::dsp {
inline constexpr unsigned firstSplitAux = 5;
inline constexpr unsigned splitPfl = 9;

// Android supplies one interleaved stream. Pair 1 carries MAIN; pair 2
// carries a single AUX or PFL only on a negotiated four-channel stream.
inline void writeStereoPairs(float* out, unsigned channels, unsigned patch,
                             StereoFrame main, const std::array<StereoFrame, 8>& buses,
                             StereoFrame pfl) noexcept {
    constexpr auto clamp = [](float value) { return std::clamp(value, -1.f, 1.f); };
    const auto primary = patch >= 1 && patch < firstSplitAux ? buses[patch - 1] : main;
    out[0] = clamp(primary.left);
    out[1] = clamp(primary.right);
    if (channels == 4) {
        StereoFrame secondary{};
        if (patch == splitPfl) secondary = pfl;
        else if (patch >= firstSplitAux && patch < splitPfl) secondary = buses[patch - firstSplitAux];
        out[2] = clamp(secondary.left);
        out[3] = clamp(secondary.right);
    }
}
}
