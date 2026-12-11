#include "../core/AcceptedControls.h"
#include <cassert>
#include <limits>
#include <thread>
#include <iostream>
using Bank=arsonplay::core::AcceptedControls<358>;
int main(){
    Bank bank;Bank::Snapshot initial{},read{};
    unsigned seen=~0u;
    assert(bank.readChanged(read,seen));
    initial.fill(1);assert(bank.replace(initial));assert(bank.readChanged(read,seen));
    const Bank::Change delta[]={{2,.5f},{3,.5f},{338,.75f}};
    assert(bank.patch(delta,3));assert(bank.readChanged(read,seen));
    assert(read[0]==1&&read[2]==.5f&&read[3]==.5f&&read[338]==.75f);
    assert(!bank.readChanged(read,seen));
    const Bank::Change invalid[]={{2,0},{358,1}};
    assert(!bank.patch(invalid,2));assert(!bank.readChanged(read,seen));
    const Bank::Change nan[]={{0,std::numeric_limits<float>::quiet_NaN()}};
    assert(!bank.patch(nan,1));
    bank.readAccepted(read);assert(read[2]==.5f&&read[0]==1);
    const Bank::Change reset[]={{2,0},{3,0}};
    assert(bank.patch(reset,2));
    std::atomic<bool> done{false};
    std::thread writer([&]{for(unsigned i=0;i<100000;++i){
        const float v=static_cast<float>(i);
        const Bank::Change pair[]={{2,v},{3,v}};assert(bank.patch(pair,2));
    }done.store(true);});
    do {if(bank.readChanged(read,seen))assert(read[2]==read[3]);}while(!done.load());
    writer.join();bank.readAccepted(read);assert(read[2]==99999&&read[3]==99999);
    std::cout<<"Accepted controls: atomic transactions, sparse edits, unchanged state, concurrent render PASS\n";
}
