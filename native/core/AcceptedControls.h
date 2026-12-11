#pragma once
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cmath>

namespace arsonplay::core {
// Device-independent native accepted control state. One serialized intent
// writer; one render reader. Retain the preceding accepted block during a
// concurrent publication rather than spinning or silencing the renderer.
// Fixed-slot ABI is transitional; stable structural IDs are a later cutover.
template<std::size_t N>
class AcceptedControls final {
public:
    struct Change { unsigned index; float value; };
    using Snapshot=std::array<float,N>;
    bool replace(const Snapshot& next) noexcept {
        for(float v:next) if(!std::isfinite(v))return false;
        begin();
        for(std::size_t i=0;i<N;++i) values_[i].store(next[i]);
        end();return true;
    }
    bool patch(const Change* changes,std::size_t count) noexcept {
        if(!changes||count>N)return false;
        for(std::size_t i=0;i<count;++i)
            if(changes[i].index>=N||!std::isfinite(changes[i].value))return false;
        if(!count)return true;
        begin();
        for(std::size_t i=0;i<count;++i)values_[changes[i].index].store(changes[i].value);
        end();return true;
    }
    bool readChanged(Snapshot& out,unsigned& seen) const noexcept {
        const auto before=revision_.load();
        if((before&1u)||before==seen)return false;
        Snapshot next{};
        for(std::size_t i=0;i<N;++i)next[i]=values_[i].load();
        if(revision_.load()!=before)return false;
        out=next;seen=before;return true;
    }
    // Only the serialized intent writer calls this (not the audio callback).
    void readAccepted(Snapshot& out)const noexcept {
        for(std::size_t i=0;i<N;++i)out[i]=values_[i].load();
    }
private:
    static_assert(std::atomic<float>::is_always_lock_free);
    static_assert(std::atomic<unsigned>::is_always_lock_free);
    void begin() noexcept {revision_.fetch_add(1);}
    void end() noexcept {revision_.fetch_add(1);}
    std::array<std::atomic<float>,N> values_{};
    std::atomic<unsigned> revision_{0};
};
}
