// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include "Parameters.h"
#include <array>
#include <string_view>
namespace armix::builtin_fx::enhancer {
struct Preset {std::string_view id,name; Parameters params;};
inline constexpr std::array<Preset,7> presets{{
 {"neutral","Neutral",Parameters::neutral()},
 {"signature","Signature Finish",Parameters{}},
 {"warm","Warm & Full",{.72f,.66f,.82f,.37f,.20f,0,true}},
 {"open","Open & Airy",{.72f,.39f,.40f,.87f,.55f,0,true}},
 {"punch","Punch & Definition",{.78f,.84f,.49f,.62f,.25f,0,true}},
 {"vocal","Vocal Focus",{.70f,.32f,.85f,.68f,.15f,0,true}},
 {"mixbus","Mix Bus",{.42f,.48f,.50f,.49f,.23f,0,true}}
}};
}
