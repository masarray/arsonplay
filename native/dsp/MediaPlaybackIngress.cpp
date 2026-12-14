#include "MediaPlaybackIngress.h"
#include "SonKuInsert.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>

namespace arsonplay {
namespace {
// One Android UI writer, one Browser PCM producer. Copy only on a new
// revision. A concurrent edit leaves the previous scene active until the
// next block, with no retry loop and no access from the render callback.
class BrowserSpatialSettings {
public:
    bool publish(const browser::SpatialControls& values) noexcept {
        for (const auto value : values) if (!std::isfinite(value)) return false;
        if (values[9]<0.f || values[9]>1.f || values[10]<0.f || values[10]>1.f ||
            values[11]<0.f || values[11]>3.f || values[12]<0.f || values[12]>3.f) return false;
        if (!armix::sonku::valid(decode(values))) return false;
        revision_.fetch_add(1);
        for (size_t i=0; i<values.size(); ++i) values_[i].store(values[i]);
        revision_.fetch_add(1);
        return true;
    }

    void apply(dsp::SonKuInsert& spatial, unsigned& applied) const noexcept {
        const auto revision = revision_.load();
        if (revision == applied || revision % 2 != 0) return;
        browser::SpatialControls values{};
        for (size_t i=0; i<values.size(); ++i) values[i] = values_[i].load();
        if (revision_.load() != revision) return;
        spatial.applySettings(decode(values));
        applied = revision;
    }

private:
    static armix::sonku::Settings decode(const browser::SpatialControls& values) noexcept {
        auto settings = armix::sonku::p99::DefaultOrbitStage::settings();
        settings.revolutionSeconds = values[0];
        settings.stereoSpreadDegrees = values[1];
        settings.headYawDegrees = values[2];
        settings.outputTrim = std::pow(10.f, values[3] / 20.f);
        settings.sourceDistanceMeters = values[4];
        settings.directElevationDegrees = values[5];
        settings.hrtfElevationTrimDegrees = values[6];
        settings.roomAmount = values[7];
        settings.ambience = values[8];
        settings.moving = values[9] == 1.f;
        settings.clockwise = values[10] == 1.f;
        settings.spacePreset = static_cast<int>(values[11]);
        settings.sceneVoicing = static_cast<int>(values[12]);
        settings.startAzimuthDegrees = values[13];
        return settings;
    }

    std::atomic<unsigned> revision_{0};
    std::array<std::atomic<float>, browser::SpatialControls{}.size()> values_{};
};

BrowserSpatialSettings browserSpatialSettings;

template<bool TrackAzimuth>
class MediaLane {
public:
    explicit MediaLane(const BrowserSpatialSettings* controls = nullptr) : settings(controls) {}

    PcmSource<TrackAzimuth> queue;
    dsp::SonKuInsert spatial;
    std::atomic<bool> enabled{false};
    std::atomic<media::SpatialStatus> status{media::SpatialStatus::Waiting};
    const BrowserSpatialSettings* settings = nullptr;
    unsigned appliedSettings = 0;
    unsigned preparedRate=0;
    bool prepared=false;
    std::atomic<unsigned> liveTarget{0};
    void reset() noexcept {
        queue.reset();preparedRate=0;prepared=false;
        liveTarget.store(0, std::memory_order_release);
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
            appliedSettings = 0;
            status.store(prepared?media::SpatialStatus::Ready:media::SpatialStatus::UnsupportedRate,std::memory_order_release);
        }
        std::array<float,block> left{},right{};
        std::array<float,block*2> clean{};
        for(unsigned i=0;i<count;++i){
            left[i]=std::isfinite(stereo[2*i])?stereo[2*i]:0.f;
            right[i]=std::isfinite(stereo[2*i+1])?stereo[2*i+1]:0.f;
        }
        float firstAngle = -1.f, endAngle = -1.f;
        if (prepared) {
            if (requested && settings) settings->apply(spatial, appliedSettings);
            if constexpr (TrackAzimuth) if (requested) firstAngle = wrapAzimuth(spatial.azimuth());
            spatial.process(left.data(), right.data(), static_cast<int>(count), requested);
            if constexpr (TrackAzimuth) if (requested) endAngle = wrapAzimuth(spatial.azimuth());
        }
        for(unsigned i=0;i<count;++i){clean[2*i]=left[i];clean[2*i+1]=right[i];}
        return queue.push(clean.data(),count,rate,firstAngle,endAngle);
    }

private:
    static float wrapAzimuth(double angle) noexcept {
        return static_cast<float>(std::fmod(angle + 360., 360.));
    }
};
static_assert(std::atomic<media::SpatialStatus>::is_always_lock_free);
MediaLane<false> playerLane;
MediaLane<true> browserLane{&browserSpatialSettings};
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
bool setSpatialControls(const SpatialControls& values) noexcept { return browserSpatialSettings.publish(values); }
bool pushLive(const float* pcm, unsigned frames, unsigned rate) noexcept {
    // Bound live latency. File decoders may fill the deeper playback buffer.
    // Only this lane's producer writes, so available room can't shrink here.
    constexpr unsigned maxBufferedMs = 100;
    const auto limit = rate * maxBufferedMs / 1000;
    if (!pcm || !frames || browserLane.queue.pending() + frames > limit ||
        browserLane.queue.writable() < frames) return false;
    browserLane.liveTarget.store(rate * 40 / 1000, std::memory_order_release);
    unsigned offset = 0;
    while (offset < frames) {
        const auto written = browserLane.push(pcm + 2 * offset, frames - offset, rate);
        if (!written) return false;
        offset += written;
    }
    return true;
}

void resetDecoded() noexcept {browserLane.reset();}
void setPlaying(bool enabled) noexcept {browserLane.queue.playing(enabled);}
unsigned pending() noexcept {return browserLane.queue.pending();}
void setSpatialEnabled(bool enabled) noexcept {browserLane.enabled.store(enabled,std::memory_order_release);}
media::SpatialStatus spatialStatus() noexcept {return browserLane.status.load(std::memory_order_acquire);}
float azimuth() noexcept {return browserLane.queue.renderedAzimuth();}
unsigned pushDecoded(const float* pcm,unsigned n,unsigned rate) noexcept {return browserLane.push(pcm,n,rate);}
void render(StereoFrame* out,unsigned n,unsigned rate) noexcept {browserLane.queue.render(out,n,rate,browserLane.liveTarget.load(std::memory_order_acquire));}
}
}
