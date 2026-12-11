#include "../dsp/BrowserPcmIngress.h"
#include <cassert>
#include <iostream>
using namespace arsonplay;
int main() {
    BrowserPcmIngress browser;
    PcmSource player;
    std::array<float,4096> b{},p{};
    b.fill(.25f);p.fill(-.5f);
    std::array<StereoFrame,64> bo{},po{};
    browser.start();player.playing(true);
    browser.render(bo.data(),64,48000);
    assert(browser.push(b.data(),2048,48000)==2048);
    assert(player.push(p.data(),2048,48000)==2048);
    browser.render(bo.data(),64,48000);player.render(po.data(),64,48000);
    for(unsigned i=0;i<64;++i){assert(bo[i].left==.25f);assert(po[i].left==-.5f);}
    browser.stop();
    browser.render(bo.data(),64,48000);player.render(po.data(),64,48000);
    for(unsigned i=0;i<64;++i){assert(bo[i].left==0.f);assert(po[i].left==-.5f);}
    browser.start();browser.render(bo.data(),64,48000);
    for(int i=0;i<8;++i)assert(browser.push(b.data(),2048,48000)==2048);
    assert(browser.push(b.data(),2048,48000)==0);
    assert(browser.pending()==16384);
    browser.render(bo.data(),64,48000);
    assert(browser.push(b.data(),2048,48000)==0); // no partial packet loss
    for(int i=0;i<31;++i)browser.render(bo.data(),64,48000);
    assert(browser.push(b.data(),2048,48000)==2048);
    std::cout<<"Independent browser/player source lifetime and whole-packet admission PASS\n";
}
