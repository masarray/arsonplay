#include "MediaPlaybackIngress.h"
#include "SonKuInsert.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>

namespace arsonplay {
namespace {
class MediaLane {
public:
    PcmSource queue;
    dsp::SonKuInsert spatial;
    std::atomic<bool> enabled{false};
    std::atomic<media::SpatialStatus> status{media::SpatialStatus::Waiting};
    unsigned preparedRate=0;
    bool prepared=false;
    void reset() noexcept {
        queue.reset();preparedRate=0;prepared=false;
        status.store(media::SpatialStatus::Waiting,std::memory_order_release);
    }
    unsigned push(const float* stereo,unsigned frames,unsigned rate) noexcept {
        constexpr unsigned block=256;
        const auto count=std::min({frames,queue.writable(),block});
        if(!count)return 0;
        const bool requested=enabled.load(std::memory_order_acquire);
        if(preparedRate!=rate){
            preparedRate=0;prepared=false;
            status.store(media::SpatialStatus::Waiting,std::memory_order_release);
        }
        if(requested&&preparedRate!=rate){
            preparedRate=rate;prepared=spatial.prepare(rate);
            status.store(prepared?media::SpatialStatus::Ready:media::SpatialStatus::UnsupportedRate,std::memory_order_release);
        }
        std::array<float,block> left{},right{};
        std::array<float,block*2> clean{};
        for(unsigned i=0;i<count;++i){
            left[i]=std::isfinite(stereo[2*i])?stereo[2*i]:0.f;
            right[i]=std::isfinite(stereo[2*i+1])?stereo[2*i+1]:0.f;
        }
        if(prepared)spatial.process(left.data(),right.data(),static_cast<int>(count),requested);
        for(unsigned i=0;i<count;++i){clean[2*i]=left[i];clean[2*i+1]=right[i];}
        return queue.push(clean.data(),count,rate);
    }
};
static_assert(std::atomic<media::SpatialStatus>::is_always_lock_free);
MediaLane playerLane,browserLane;
}
namespace media {
void resetDecoded() noexcept {playerLane.reset();}
void setPlaying(bool enabled) noexcept {playerLane.queue.playing(enabled);}
unsigned pending() noexcept {return playerLane.queue.pending();}
unsigned consumedFrames() noexcept {return playerLane.queue.consumedFrames();}
void setSpatialEnabled(bool enabled) noexcept {playerLane.enabled.store(enabled,std::memory_order_release);}
SpatialStatus spatialStatus() noexcept {return playerLane.status.load(std::memory_order_acquire);}
unsigned pushDecoded(const float* pcm,unsigned n,unsigned rate) noexcept {return playerLane.push(pcm,n,rate);}
void render(StereoFrame* out,unsigned n,unsigned rate) noexcept {playerLane.queue.render(out,n,rate);}
}
namespace browser {
void resetDecoded() noexcept {browserLane.reset();}
void setPlaying(bool enabled) noexcept {browserLane.queue.playing(enabled);}
unsigned pending() noexcept {return browserLane.queue.pending();}
void setSpatialEnabled(bool enabled) noexcept {browserLane.enabled.store(enabled,std::memory_order_release);}
unsigned pushDecoded(const float* pcm,unsigned n,unsigned rate) noexcept {return browserLane.push(pcm,n,rate);}
void render(StereoFrame* out,unsigned n,unsigned rate) noexcept {browserLane.queue.render(out,n,rate);}
}
}
