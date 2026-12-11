#include "../dsp/ConsoleSends.h"
#include <cassert>
#include <iostream>
using namespace arsonplay;
int main(){
    static dsp::ConsoleSends fx;fx.prepare(48000);
    std::array<StereoFrame,8> in{},out{};
    float targets[8]={1,1,1,1,1,1,1,1};
    in[0]={.25f,-.25f};in[5]={.5f,.5f};
    for(int i=0;i<1000;++i)fx.process(in,targets,out);
    assert(out[0].left>.24f&&out[0].right<-.24f);assert(out[1].left==0&&out[5].left==0);
    in[5]={};
    bool tail=false;for(int i=0;i<13000;++i){fx.process(in,targets,out);tail|=out[5].left>.1f;assert(std::isfinite(out[5].left));}
    assert(tail);targets[0]=0;
    for(int i=0;i<3000;++i)fx.process(in,targets,out);
    assert(std::abs(out[0].left)<.0001f);
    std::cout<<"Console AUX isolation, FX delayed return, master gain PASS\n";
}
