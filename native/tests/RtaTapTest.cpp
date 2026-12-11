#include "../dsp/RtaTap.h"
#include <cassert>
#include <iostream>
using namespace arsonplay::dsp;
int main(){
 RtaTap tap;RtaTap::Snapshot s;RtaAnalyzer fft;float out[RtaTap::bins];
 std::array<float,64> l{},r{};const int token=257;
 tap.request(token);
 for(unsigned offset=0;offset<RtaTap::size;offset+=64){
  for(unsigned i=0;i<64;++i){l[i]=.5f*std::sin(2*3.141592653589793*1024*(offset+i)/48000);r[i]=-l[i];}
  tap.push(0,48000,l.data(),r.data(),64);
 }
 assert(tap.take(token,s));fft.analyze(s,out);
 unsigned peak=std::max_element(out,out+RtaTap::bins)-out;
 double hz=20*std::pow(1000.,double(peak)/(RtaTap::bins-1));
 assert(hz>900&&hz<1150&&out[peak]>-8&&out[peak]<-5);
 assert(!tap.take(token,s));
 tap.request(513);
 for(unsigned i=0;i<RtaTap::size;i+=64)tap.push(0,44100,nullptr,nullptr,64);
 assert(!tap.take(token,s)); // obsolete consumer cannot drain current frame
 assert(tap.take(513,s)&&s.rate==44100);
 tap.request(769);
 for(unsigned i=0;i<RtaTap::size;i+=64)tap.push(0,48000,nullptr,nullptr,64);
 tap.request(1025);
 assert(!tap.take(1025,s)); // current consumer drains stale producer frame
 for(unsigned i=0;i<RtaTap::size;i+=64)tap.push(0,44100,nullptr,nullptr,64);
 assert(tap.take(1025,s)&&s.rate==44100);fft.analyze(s,out);
 for(float x:out)assert(x==-120.f);
 std::cout<<"RTA stereo anti-phase, calibrated sine, stale token and silence PASS\n";
}
