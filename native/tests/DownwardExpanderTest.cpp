#include "../dsp/DownwardExpander.h"
#include <cstdlib>
#include <iostream>
#include <limits>
#include <vector>
using namespace arsonplay::dsp;
static void check(bool ok, const char* message) { if (!ok) { std::cerr << message << '\n'; std::exit(1); } }
static float amp(float db) { return std::pow(10.0f, db / 20.0f); }
static bool near(float a, float b, float eps) { return std::abs(a-b) < eps; }
int main() {
    ExpanderParams p;
    check(near(expansionDb(-64,p),16,.001f),"expansion ratio");
    check(near(expansionDb(-56,p),3,.001f),"soft knee center");
    check(expansionDb(-20,p)==0 && expansionDb(-90,p)==31,"unity / range");
    float prev = expansionDb(-100,p);
    for(int i=1;i<=10000;++i) { float a=expansionDb(-100+i*.01f,p); check(a<=prev+.0001f && std::abs(a-prev)<.021f,"continuous monotonic curve"); prev=a; }
    for(double sr : {44100.,48000.,96000.}) {
        DownwardExpander e; e.prepare(sr); const auto n=std::size_t(sr*5);
        std::vector<float> l(n,amp(-64)),r(n,amp(-70));
        e.process(l.data(),r.data(),n);
        check(near(e.appliedReductionDb(),16,.01f),"steady attenuation");
        check(near(l.back()/amp(-64),r.back()/amp(-70),.0001f),"linked stereo");
        std::fill(l.begin(),l.end(),amp(-20)); std::fill(r.begin(),r.end(),amp(-40));
        e.process(l.data(),r.data(),n); check(e.appliedReductionDb()<.001f,"unity on voice");
        const auto holdN=std::size_t(sr*.02); std::fill(l.begin(),l.end(),amp(-64)); std::fill(r.begin(),r.end(),amp(-70));
        e.process(l.data(),r.data(),holdN); check(e.appliedReductionDb()<.001f,"hold preserves opening");
        e.process(l.data()+holdN,r.data()+holdN,n-holdN); check(near(e.appliedReductionDb(),16,.01f),"closes gradually");
        p.depthDb=0; e.setParams(p); std::fill(l.begin(),l.end(),amp(-64)); e.process(l.data(),nullptr,n); check(near(e.appliedGain(),1,.001f),"zero range transparent"); p.depthDb=31;
    }
    DownwardExpander a,b; a.prepare(48000); b.prepare(48000);
    std::vector<float> x(48000),y; for(std::size_t i=0;i<x.size();++i)x[i]=amp(i<12000?-20:-64)*std::sin(float(i)*.1f); y=x;
    a.process(x.data(),nullptr,x.size()); for(std::size_t i=0;i<y.size();i+=137)b.process(y.data()+i,nullptr,std::min<std::size_t>(137,y.size()-i));
    check(x==y,"block partition invariance");
    float invalid[2]={std::numeric_limits<float>::quiet_NaN(),std::numeric_limits<float>::infinity()}; a.process(invalid,invalid,2); check(invalid[0]==0&&invalid[1]==0&&std::isfinite(a.appliedGain()),"finite input guard / mono alias");
    std::cout << "Downward expander: gain law, knee, range, stereo link, hold, 44.1/48/96kHz, block invariance PASS\n";
}
