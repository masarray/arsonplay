// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <cmath>
#include <type_traits>
namespace armix::builtin_fx::enhancer {
struct Parameters {
    float amount=.65f, bass=.55f, body=.55f, detail=.60f, width=.30f, trimDb=0.f;
    bool smart=true;
    static constexpr unsigned schema=1;
    static constexpr Parameters neutral() noexcept;
    bool valid() const noexcept {
        const auto unit=[](float v){return std::isfinite(v)&&v>=0.f&&v<=1.f;};
        return unit(amount)&&unit(bass)&&unit(body)&&unit(detail)&&unit(width)
            &&std::isfinite(trimDb)&&trimDb>=-12.f&&trimDb<=6.f;
    }
};
constexpr Parameters Parameters::neutral() noexcept {return {0,0,0,0,0,0,true};}
static_assert(std::is_trivially_copyable_v<Parameters>);
}
