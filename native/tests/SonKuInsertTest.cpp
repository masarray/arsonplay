#include "../dsp/SonKuInsert.h"
#include <array>
#include <cassert>
#include <cmath>
#include <iostream>

int main() {
    static arsonplay::dsp::SonKuInsert insert;
    constexpr int n=64;
    std::array<float,n> l{},r{},dryL{},dryR{};
    auto fill=[&](int block) {
        for(int i=0;i<n;++i) {
            const auto t=block*n+i;
            dryL[i]=l[i]=.12f*std::sin(t*.13f);
            dryR[i]=r[i]=.09f*std::cos(t*.07f);
        }
    };
    assert(insert.prepare(48000));
    fill(0); insert.process(l.data(),r.data(),n,false);
    assert(l==dryL && r==dryR);
    double difference=0.;
    for(int b=0;b<32;++b) {
        fill(b); insert.process(l.data(),r.data(),n,true);
        for(int i=0;i<n;++i) {
            assert(std::isfinite(l[i]) && std::isfinite(r[i]));
            difference+=std::abs(l[i]-dryL[i])+std::abs(r[i]-dryR[i]);
        }
    }
    assert(difference>1.);
    for(int b=0;b<5;++b) {
        fill(b); insert.process(l.data(),r.data(),n,false);
    }
    assert(l==dryL && r==dryR);
    assert(insert.prepare(44100));
    assert(!insert.prepare(96000));
    fill(0); insert.process(l.data(),r.data(),n,true);
    assert(l==dryL && r==dryR);
    std::cout << "SonKu original P9.9 core: prepare, audible PCM, finite, ramped bypass, unsupported-rate dry PASS\n";
}
