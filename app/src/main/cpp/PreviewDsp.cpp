#include <aaudio/AAudio.h>
#include <jni.h>
#include <array>
#include <atomic>
#include <cmath>
#include <algorithm>
#include <thread>
#include <chrono>
#include <cerrno>
#include <fcntl.h>
#include <sys/eventfd.h>
#include <unistd.h>
#include "DownwardExpander.h"
#include "MediaPlaybackIngress.h"
#include "enhancer/Presets.h"
#include "ChannelEffects.h"
#include "MainBusEffects.h"
#include "RtaTap.h"
#include "ConsoleSends.h"
#include "OutputPatch.h"
#include "../../../../native/core/MixerSession.h"

namespace {
constexpr int channelCount = arsonplay::core::MixerSession::channels;
constexpr int controls = 26;
constexpr int mainOffset = channelCount * controls;
constexpr int parameterCount = arsonplay::core::MixerSession::renderCount;
constexpr unsigned ringSize = 4096;
constexpr int chunkSize = 64;
static_assert(std::atomic<float>::is_always_lock_free);
static_assert(std::atomic<unsigned>::is_always_lock_free);

// Each lane has one callback producer and one UI consumer.
void publishPeak(std::atomic<float>& meter, float peak) noexcept {
    auto previous = meter.load(std::memory_order_relaxed);
    if (peak > previous && !meter.compare_exchange_strong(previous, peak, std::memory_order_relaxed)) {
        meter.store(peak, std::memory_order_relaxed);
    }
}

using Frame = arsonplay::StereoFrame;
struct Channel {
    arsonplay::dsp::DownwardExpander gate;
    arsonplay::dsp::StereoEq eq;
    arsonplay::dsp::StereoDeEsser deEsser;
    std::array<float, arsonplay::core::MixerSession::toneStride> tone{};
    arsonplay::dsp::StereoCompressor comp;
    std::array<float, controls> applied{};
    float leftGain = 0, rightGain = 0;
    float trim = 1, cueGain = 0.f;
};

class Monitor {
    struct OutputSlot {
        Monitor* monitor;
        unsigned channels = 2;
        std::atomic<bool> failed{false};
    };
    OutputSlot outputA{this}, outputB{this};
    std::atomic<OutputSlot*> renderOwner{nullptr};

public:
    ~Monitor() {
        stop();
        if (faultEvent >= 0) ::close(faultEvent);
    }

    int duplicateFaultEvents() const noexcept {
        return faultEvent >= 0 ? fcntl(faultEvent, F_DUPFD_CLOEXEC, 0) : -1;
    }

    void drainFaultEvents() const noexcept {
        if (faultEvent < 0) return;
        uint64_t count;
        while (::read(faultEvent, &count, sizeof(count)) < 0 && errno == EINTR) {}
    }

    using Controls = arsonplay::core::AcceptedControls<parameterCount>;
    using Session = arsonplay::core::MixerSession;
    bool publish(const Controls::Snapshot& values) noexcept { if(!accepted.replace(values))return false;session.invalidateProjection();return true; }
    bool patch(const Controls::Change* values, unsigned count) noexcept { if(!accepted.patch(values,count))return false;session.invalidateProjection();return true; }
    bool submit(const Session::Intent& values) noexcept {return session.replace(values);}
    bool submitChanges(const Session::Change* values,unsigned count) noexcept {return session.patch(values,count);}
    const Session& acceptedSession() const noexcept {return session;}
    void readAccepted(Controls::Snapshot& values) const noexcept { accepted.readAccepted(values); }

    int start(int inputId, int outputId, bool monitorMic, bool returnInput, bool splitOutput) {
        const auto permit = micSafetyEpoch.load(std::memory_order_acquire);
        const bool sameOutput = output && outputRequest == outputId && (!splitOutput || outputSplitRequest || outputChannels == 4) && !(faultMask() & 2);
        if (sameOutput) {
            configureInput(inputId, returnInput);
            micPermitEpoch.store(permit, std::memory_order_release);
            includeMicInBus.store(monitorMic && input != nullptr, std::memory_order_release);
            return AAUDIO_OK;
        }
        if (!output && outputId < 0 && input && inputRequest == inputId &&
            returnInput == useReturn.load() && !(faults.load() & 1)) return AAUDIO_OK;

        // Probe and start the candidate with silence. Only the admitted slot
        // may touch DSP or consume PCM, including during device transitions.
        AAudioStream* nextOutput = nullptr;
        auto& nextSlot = renderOwner.load() == &outputA ? outputB : outputA;
        int nextBurst = 0;
        if (outputId >= 0) {
            const auto result = openOutput(&nextOutput, nextSlot, outputId, splitOutput,
                                           output && !(faultMask() & 2), nextBurst);
            if (result != AAUDIO_OK) return result;
        }

        // Transfer render ownership off capture before touching DSP state.
        // No callback waits; only the serialized worker may wait for quiescence.
        suspendCaptureRender();
        close(output);
        renderOwner.store(nullptr, std::memory_order_release);
        outputRequest = -1;
        includeMicInBus.store(false);
        if (nextOutput) {
            output = nextOutput;
            outputChannels = nextSlot.channels;
            outputSplitRequest = splitOutput;
            const auto rate = AAudioStream_getSampleRate(output);
            prepareRender(rate);
            outputRequest = outputId;
            inputEpoch.fetch_add(1, std::memory_order_release);
            outputBurst = nextBurst;
            maxOutputBuffer = std::min(AAudioStream_getBufferCapacityInFrames(output), outputBurst * 4);
            lastOutputXruns = AAudioStream_getXRunCount(output);
            outputXrunDelta = 0;
            renderOwner.store(&nextSlot, std::memory_order_release);
            // The output callback can consume media before a driver opens capture.
            // Keep the microphone disarmed until the independent input is admitted.
            configureInput(inputId, returnInput);
            micPermitEpoch.store(permit, std::memory_order_release);
            includeMicInBus.store(monitorMic && input != nullptr && !nextSlot.failed.load(std::memory_order_acquire));
            if (nextSlot.failed.load(std::memory_order_acquire)) wakeRouting();
            return AAUDIO_OK;
        }
        if (inputId < 0) { stop(); return AAUDIO_ERROR_UNAVAILABLE; }
        // Capture-only mode retains a compatible live capture stream.
        if (input && inputRequest == inputId && !(faults.load() & 1) &&
            (!returnInput || inputChannels >= 2)) {
            useReturn.store(returnInput);
            resumeCapture();
            return AAUDIO_OK;
        }
        close(input);
        inputRequest = -1; useReturn.store(false); faults.fetch_and(~1u);
        auto result = open(&input, true, inputId, 0, inputCallback);
        if (result != AAUDIO_OK) { close(input); return result; }
        if ((inputId > 0 && AAudioStream_getDeviceId(input) != inputId) ||
            (returnInput && AAudioStream_getChannelCount(input) < 2)) {
            close(input); return AAUDIO_ERROR_UNAVAILABLE;
        }
        const auto rate = AAudioStream_getSampleRate(input);
        if (rate <= 0) { close(input); return AAUDIO_ERROR_INVALID_RATE; }
        prepareRender(rate);
        inputRequest = inputId;
        inputChannels = AAudioStream_getChannelCount(input);
        useReturn.store(returnInput);
        includeMicInBus.store(true);
        captureOnly.store(true);
        result = AAudioStream_requestStart(input);
        if (result != AAUDIO_OK) {
            captureOnly.store(false); close(input); inputRequest = -1; useReturn.store(false);
            return result;
        }
        return AAUDIO_OK;
    }

    // Route worker only. Keep the smallest working buffer for this stream.
    // A new route starts at two bursts again. Never resize in the callback.
    using Health = std::array<jlong, 10>;

    Health health() const noexcept {
        Health result{output ? outputBurst : -1,
            output ? AAudioStream_getBufferSizeInFrames(output) : -1,
            output ? AAudioStream_getXRunCount(output) : -1,
            output ? static_cast<jlong>(outputXrunDelta) : 0,
            static_cast<jlong>(producerDrops.load(std::memory_order_relaxed)),
            static_cast<jlong>(staleDrops.load(std::memory_order_relaxed)),
            static_cast<jlong>(emptyCapture.load(std::memory_order_relaxed)), 0, -1, 0};
        std::array<unsigned, 21> bins{};
        for (unsigned i=0;i<bins.size();++i) {
            bins[i] = callbackHistogram[i].load(std::memory_order_relaxed);
            result[7] += bins[i];
        }
        if (result[7] > 0) {
            const auto rank = (result[7] * 99 + 99) / 100;
            jlong running = 0;
            for (unsigned i=0;i<bins.size();++i) {
                running += bins[i];
                if (running >= rank) { result[8] = static_cast<jlong>(i + 1) * 5; break; }
            }
        }
        result[9] = callbackOverBudget.load(std::memory_order_relaxed);
        return result;
    }

    void profile(bool enabled) noexcept {
        profiling.store(false, std::memory_order_relaxed);
        if (enabled) {
            for (auto& bin : callbackHistogram) bin.store(0, std::memory_order_relaxed);
            callbackOverBudget.store(0, std::memory_order_relaxed);
        }
        profiling.store(enabled, std::memory_order_relaxed);
    }

    void tuneOutputBuffer() noexcept {
        if (!output || outputBurst <= 0 || (faultMask() & 2)) return;
        const auto xruns = AAudioStream_getXRunCount(output);
        if (xruns < 0) return;
        if (lastOutputXruns >= 0 && xruns > lastOutputXruns) {
            outputXrunDelta += static_cast<unsigned>(xruns - lastOutputXruns);
            const auto current = AAudioStream_getBufferSizeInFrames(output);
            if (current > 0 && current < maxOutputBuffer)
                AAudioStream_setBufferSizeInFrames(output, std::min(current + outputBurst, maxOutputBuffer));
        }
        lastOutputXruns = xruns;
    }

    void stop() noexcept {
        captureOnly.store(false);
        close(output);
        renderOwner.store(nullptr, std::memory_order_release);
        close(input);
        prepared = false;
        read.store(0); write.store(0);
        inputEpoch.store(0); seenInputEpoch = 0;
        outputRequest = inputRequest = -1;
        includeMicInBus.store(false); useReturn.store(false);
        faults.store(0);
        for (auto& value : peaks) value.store(0.f);
        for (auto& value : inputPeaks) value.store(0.f);
        for (auto& value : gateActivity) value.store(0.f);
        for (auto& value : compGr) value.store(0.f);
        mainCompGr.store(0.f); mainLimiterGain.store(1.f);
    }

    std::array<std::atomic<float>, (channelCount + 1) * 2> peaks{};
    std::array<std::atomic<float>, channelCount * 2> inputPeaks{};
    std::array<std::atomic<float>,16> sendPeaks{};
    std::array<std::atomic<float>, channelCount * 2> gateActivity{};
    std::array<std::atomic<float>, channelCount> compGr{};
    arsonplay::dsp::RtaTap rta;
    std::atomic<unsigned> actualRate{48000};
    std::atomic<unsigned> faults{0};
    std::atomic<float> mainCompGr{0.f}, mainLimiterGain{1.f};
    unsigned faultMask() const noexcept {
        const auto* owner = renderOwner.load(std::memory_order_acquire);
        return faults.load(std::memory_order_acquire) |
            (owner && owner->failed.load(std::memory_order_acquire) ? 2u : 0u);
    }
    void disarmMicMonitor() noexcept {
        micSafetyEpoch.fetch_add(1, std::memory_order_acq_rel);
        includeMicInBus.store(false, std::memory_order_release);
    }
    bool monitoringMic() const noexcept {
        return includeMicInBus.load(std::memory_order_acquire) &&
            micPermitEpoch.load(std::memory_order_acquire) == micSafetyEpoch.load(std::memory_order_acquire);
    }

    int outputDeviceId() const noexcept { return output ? AAudioStream_getDeviceId(output) : -1; }
    int outputChannelCount() const noexcept { return output ? static_cast<int>(outputChannels) : 0; }
    int inputDeviceId() const noexcept { return input ? AAudioStream_getDeviceId(input) : -1; }
    bool returning() const noexcept { return useReturn.load(); }

private:
    const int faultEvent = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    AAudioStream* input = nullptr;
    AAudioStream* output = nullptr;
    int inputChannels = 2;
    unsigned outputChannels = 2;
    bool outputSplitRequest = false;
    unsigned streamRate = 48000;
    std::atomic<bool> includeMicInBus{false}, useReturn{false};
    std::atomic<unsigned> micSafetyEpoch{0}, micPermitEpoch{0};
    std::atomic<bool> captureOnly{false}, captureRendering{false};
    static_assert(std::atomic<bool>::is_always_lock_free);
    bool prepared = false;
    int inputRequest = -1, outputRequest = -1;
    std::atomic<unsigned> inputEpoch{0};
    unsigned seenInputEpoch = 0;
    std::array<Frame, ringSize> ring{};
    std::atomic<unsigned> read{0}, write{0};
    Controls accepted;
    Session session{accepted};
    std::array<Channel, channelCount> channels{};
    unsigned seenVersion = ~0u;
    arsonplay::dsp::MainBusEffects mainBus;
    arsonplay::dsp::ConsoleSends sendEngine;
    std::array<float,channelCount*16> sendGain{},sendTarget{};
    std::array<float,8> busTargets{};
    unsigned outputPatch=0;
    int pflChannel=-1;
    float master = 0;
    float masterGain = 0;
    std::array<arsonplay::dsp::StereoEq, 4> auxEq{};
    std::array<float, 12> appliedAuxEq{};
    std::array<bool, 4> auxEqActive{};
    std::array<float, 9> appliedFx{};

    int outputBurst = 0;
    int maxOutputBuffer = 0;
    int lastOutputXruns = -1;
    unsigned outputXrunDelta = 0;
    std::atomic<unsigned> producerDrops{0}, staleDrops{0}, emptyCapture{0};
    std::atomic<bool> profiling{false};
    std::array<std::atomic<unsigned>, 21> callbackHistogram{};
    std::atomic<unsigned> callbackOverBudget{0};

    // Only the route worker owns stream pointers. Input callback is quiesced
    // before its stride is changed. Output owns the ring read cursor.
    void suspendCaptureRender() {
        captureOnly.store(false);
        // seq_cst handshake: a callback that observed true has announced
        // itself first. Later callbacks only write the SPSC capture ring.
        for (int i = 0; captureRendering.load() && i < 100; ++i)
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        if (captureRendering.load()) { close(input); inputRequest = -1; useReturn.store(false); }
    }

    void prepareRender(unsigned rate) {
        if (prepared && streamRate == rate) return;
        streamRate = rate;
        actualRate.store(rate,std::memory_order_relaxed);
        for (auto& channel : channels) {
            channel = Channel{};
            channel.gate.prepare(streamRate);
            channel.eq.prepare(streamRate);
            channel.comp.prepare(streamRate);
            channel.deEsser.prepare(streamRate);
        }
        mainBus.prepare(streamRate);
        for (auto& eq : auxEq) eq.prepare(streamRate);
        appliedAuxEq.fill(0.f);
        auxEqActive.fill(false);
        sendEngine.prepare(streamRate);sendGain.fill(0.f);
        appliedFx.fill(-1.f);
        seenVersion = ~0u;
        masterGain = 0.f;
        prepared = true;
    }

    void resumeCapture() {
        if (!input || (faults.load() & 1)) return;
        const auto rate = AAudioStream_getSampleRate(input);
        if (rate <= 0) return;
        prepareRender(rate);
        includeMicInBus.store(true);
        captureOnly.store(true);
    }

    void configureInput(int id, bool returning) {
        if (!input && id < 0 && !(faults.load() & 1)) return;
        if (input && inputRequest == id && !(faults.load() & 1) &&
            AAudioStream_getSampleRate(input) == static_cast<int>(streamRate) &&
            (!returning || inputChannels >= 2)) {
            useReturn.store(returning);
            return;
        }
        includeMicInBus.store(false, std::memory_order_release);
        useReturn.store(false, std::memory_order_release);
        close(input);
        inputRequest = -1;
        faults.fetch_and(~1u);
        inputEpoch.fetch_add(1, std::memory_order_release);
        if (id < 0) return;
        auto result = open(&input, true, id, streamRate, inputCallback);
        if (result != AAUDIO_OK) { close(input); return; }
        if ((id > 0 && AAudioStream_getDeviceId(input) != id) ||
            AAudioStream_getSampleRate(input) != static_cast<int>(streamRate) ||
            (returning && AAudioStream_getChannelCount(input) < 2)) {
            close(input); return;
        }
        inputChannels = AAudioStream_getChannelCount(input);
        result = AAudioStream_requestStart(input);
        if (result != AAUDIO_OK) { close(input); return; }
        inputRequest = id;
        useReturn.store(returning, std::memory_order_release);
    }

    static void close(AAudioStream*& stream) noexcept {
        if (!stream) return;
        AAudioStream_requestStop(stream);
        AAudioStream_close(stream);
        stream = nullptr;
    }

    int openOutput(AAudioStream** candidate, OutputSlot& slot, int id, bool splitOutput,
                   bool hasHealthyOutput, int& burst) {
        aaudio_result_t result = AAUDIO_ERROR_UNAVAILABLE;
        for (int channels : {4, 2}) {
            if (channels == 4 && (!splitOutput || id <= 0)) continue;
            for (const auto mode : {AAUDIO_PERFORMANCE_MODE_LOW_LATENCY, AAUDIO_PERFORMANCE_MODE_NONE}) {
                slot.channels = static_cast<unsigned>(channels);
                slot.failed.store(false, std::memory_order_relaxed);
                result = open(candidate, false, id, 0, outputCallback, mode, channels, &slot);
                if (result != AAUDIO_OK) { close(*candidate); continue; }
                if ((id == 0 || AAudioStream_getDeviceId(*candidate) == id) &&
                    AAudioStream_getSampleRate(*candidate) > 0) {
                    burst = AAudioStream_getFramesPerBurst(*candidate);
                    if (burst > 0) AAudioStream_setBufferSizeInFrames(*candidate, burst * 2);
                    result = AAudioStream_requestStart(*candidate);
                    if (result == AAUDIO_OK && hasHealthyOutput) {
                        const auto current = AAudioStream_getState(*candidate);
                        if (current == AAUDIO_STREAM_STATE_STARTING || current == AAUDIO_STREAM_STATE_OPEN) {
                            aaudio_stream_state_t nextState = AAUDIO_STREAM_STATE_UNKNOWN;
                            AAudioStream_waitForStateChange(*candidate, current, &nextState, 100000000);
                        }
                        if (AAudioStream_getState(*candidate) != AAUDIO_STREAM_STATE_STARTED)
                            result = AAUDIO_ERROR_UNAVAILABLE;
                    }
                    if (result == AAUDIO_OK && !slot.failed.load(std::memory_order_acquire)) return result;
                }
                if (result == AAUDIO_OK) result = AAUDIO_ERROR_UNAVAILABLE;
                close(*candidate);
            }
        }
        return result;
    }

    int open(AAudioStream** stream, bool capture, int id, int rate, AAudioStream_dataCallback callback,
        aaudio_performance_mode_t mode = AAUDIO_PERFORMANCE_MODE_LOW_LATENCY, int channels = 2,
        OutputSlot* slot = nullptr) {
        AAudioStreamBuilder* builder = nullptr;
        auto result = AAudio_createStreamBuilder(&builder);
        if (result != AAUDIO_OK) return result;
        AAudioStreamBuilder_setDirection(builder, capture ? AAUDIO_DIRECTION_INPUT : AAUDIO_DIRECTION_OUTPUT);
        AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
        AAudioStreamBuilder_setPerformanceMode(builder, mode);
        AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
        AAudioStreamBuilder_setChannelCount(builder, channels);
        if (!capture) {
            AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
            AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);
        }
        if (capture) AAudioStreamBuilder_setInputPreset(builder, AAUDIO_INPUT_PRESET_UNPROCESSED);
        if (id > 0) AAudioStreamBuilder_setDeviceId(builder, id);
        if (rate > 0) AAudioStreamBuilder_setSampleRate(builder, rate);
        auto* context = slot ? static_cast<void*>(slot) : static_cast<void*>(this);
        AAudioStreamBuilder_setDataCallback(builder, callback, context);
        AAudioStreamBuilder_setErrorCallback(builder, slot ? outputErrorCallback : inputErrorCallback, context);
        result = AAudioStreamBuilder_openStream(builder, stream);
        if (capture && result != AAUDIO_OK) {
            AAudioStreamBuilder_setChannelCount(builder, 1);
            AAudioStreamBuilder_setInputPreset(builder, AAUDIO_INPUT_PRESET_VOICE_RECOGNITION);
            result = AAudioStreamBuilder_openStream(builder, stream);
        }
        AAudioStreamBuilder_delete(builder);
        if (result == AAUDIO_OK && (AAudioStream_getFormat(*stream) != AAUDIO_FORMAT_PCM_FLOAT
            || (!capture && AAudioStream_getChannelCount(*stream) != channels))) {
            close(*stream);
            return AAUDIO_ERROR_INVALID_FORMAT;
        }
        return result;
    }

    void wakeRouting() const noexcept {
        if (faultEvent < 0) return;
        const uint64_t wake = 1;
        // Nonblocking eventfd. EAGAIN means it is already readable.
        while (::write(faultEvent, &wake, sizeof(wake)) < 0 && errno == EINTR) {}
    }

    static void inputErrorCallback(AAudioStream*, void* user, aaudio_result_t) {
        auto& self = *static_cast<Monitor*>(user);
        self.faults.fetch_or(1u, std::memory_order_release);
        self.wakeRouting();
    }

    static void outputErrorCallback(AAudioStream*, void* user, aaudio_result_t) {
        auto& slot = *static_cast<OutputSlot*>(user);
        slot.failed.store(true, std::memory_order_release);
        if (slot.monitor->renderOwner.load(std::memory_order_acquire) == &slot)
            slot.monitor->wakeRouting();
    }

    static aaudio_data_callback_result_t inputCallback(AAudioStream*, void* user, void* buffer, int32_t frames) {
        auto& self = *static_cast<Monitor*>(user);
        const auto* samples = static_cast<const float*>(buffer);
        self.captureRendering.store(true);
        if (self.captureOnly.load()) {
            self.render(nullptr, frames, samples);
            self.captureRendering.store(false);
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }
        self.captureRendering.store(false);
        const auto head = self.write.load(std::memory_order_relaxed);
        const auto tail = self.read.load(std::memory_order_acquire);
        const auto count = std::min(static_cast<unsigned>(frames), ringSize - (head - tail));
        if (count < static_cast<unsigned>(frames))
            self.producerDrops.fetch_add(static_cast<unsigned>(frames) - count, std::memory_order_relaxed);
        const int stride = self.inputChannels;
        for (unsigned i = 0; i < count; ++i) {
            self.ring[(head + i) % ringSize] = { samples[i * stride], stride > 1 ? samples[i * stride + 1] : samples[i * stride] };
        }
        self.write.store(head + count, std::memory_order_release);
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    static aaudio_data_callback_result_t outputCallback(AAudioStream*, void* user, void* buffer, int32_t frames) {
        auto& slot = *static_cast<OutputSlot*>(user);
        auto* samples = static_cast<float*>(buffer);
        if (slot.monitor->renderOwner.load(std::memory_order_acquire) == &slot)
            slot.monitor->renderOutput(samples, frames);
        else
            std::fill_n(samples, static_cast<size_t>(frames) * slot.channels, 0.f);
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    void readControls() noexcept {
        Controls::Snapshot snapshot{};
        if (!accepted.readChanged(snapshot,seenVersion)) return;
        for (int i = 0; i < channelCount; ++i) {
            auto& channel = channels[i];
            const auto* next = snapshot.data() + i * controls;
            const auto* old = channel.applied.data();
            if (!std::equal(next + 5, next + 10, old + 5)) {
                channel.gate.setParams({next[5], next[6], 3.f, 12.f, next[7], next[8], next[9]});
            }
            const auto* tone = snapshot.data() + Session::renderTone + i * Session::toneStride;
            if (!std::equal(next + 10, next + 20, old + 10) ||
                !std::equal(tone, tone + 5, channel.tone.begin()) ||
                !std::equal(tone + Session::extraPeq, tone + Session::dsFrequency,
                    channel.tone.begin() + Session::extraPeq)) {
                channel.eq.set(next[10] > .5f, next + 11, tone, tone + Session::extraPeq, Session::extraPeqBands);
            }
            if (!std::equal(tone + 5, tone + 8, channel.tone.begin() + 5) || tone[Session::dsFrequency] != channel.tone[Session::dsFrequency]) {
                channel.deEsser.set(tone[5] > .5f, tone[6], tone[7], tone[Session::dsFrequency]);
            }
            std::copy_n(tone, Session::toneStride, channel.tone.begin());
            if (!std::equal(next + 20, next + 26, old + 20)) {
                channel.comp.set(next[20] > .5f, next + 21);
            }
            std::copy_n(next, controls, channel.applied.data());
        }
        master = snapshot[mainOffset];
        mainBus.set(snapshot.data()+mainOffset, snapshot.data()+Session::renderTone+channelCount*Session::toneStride,
            snapshot[Session::renderTruePeak] > .5f,
            snapshot.data()+Session::renderTone+channelCount*Session::toneStride+Session::extraPeq, Session::extraPeqBands);
        mainBus.setEnhancer(snapshot.data()+Session::renderEnhancer);
        std::copy_n(snapshot.data()+Session::renderSends,sendTarget.size(),sendTarget.data());
        std::copy_n(snapshot.data()+Session::renderBuses,8,busTargets.data());
        const auto* fx = snapshot.data() + Session::renderFx;
        const auto damping = snapshot[Session::renderDamping];
        if (damping != appliedFx[8] || !std::equal(fx,fx+8,appliedFx.begin())) {
            sendEngine.setParameters(fx, damping);
            std::copy_n(fx,8,appliedFx.begin());
            appliedFx[8] = damping;
        }
        for (unsigned bus = 0; bus < auxEq.size(); ++bus) {
            const auto* db = snapshot.data()+Session::renderAuxEq+bus*3;
            auto* old = appliedAuxEq.data()+bus*3;
            if (std::equal(db,db+3,old)) continue;
            const float bands[] = {100.f, db[0], .8f, 1000.f, db[1], .8f, 8000.f, db[2], .8f};
            auxEq[bus].set(true, bands);
            auxEqActive[bus] = true;
            std::copy_n(db, 3, old);
        }
        outputPatch=static_cast<unsigned>(std::clamp(snapshot[Session::renderBuses+8],0.f,9.f));
        pflChannel=static_cast<int>(std::clamp(snapshot[Session::renderPfl],-1.f,float(channelCount-1)));
    }

    void renderOutput(float* outputData, int frames) noexcept {
        if (!profiling.load(std::memory_order_relaxed) || frames <= 0) {
            render(outputData, frames);
            return;
        }
        const auto start = std::chrono::steady_clock::now();
        render(outputData, frames);
        const auto ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - start).count();
        const auto budget = 1000000000LL * frames / std::max(1u, streamRate);
        const auto bin = std::min(20LL, ns * 20 / budget);
        callbackHistogram[static_cast<unsigned>(bin)].fetch_add(1, std::memory_order_relaxed);
        if (ns >= budget) callbackOverBudget.fetch_add(1, std::memory_order_relaxed);
    }

    void render(float* outputData, int frames, const float* inputData = nullptr) noexcept {
        readControls();
        auto tail = read.load(std::memory_order_relaxed);
        const auto epoch = inputEpoch.load(std::memory_order_acquire);
        const auto head = write.load(std::memory_order_acquire);
        if (!inputData && epoch != seenInputEpoch) { tail = head; seenInputEpoch = epoch; }
        const bool returning = useReturn.load(std::memory_order_acquire);
        const bool monitorMic = outputData ? monitoringMic() : includeMicInBus.load(std::memory_order_acquire);
        const auto available = head - tail;
        if (available > static_cast<unsigned>(frames) * 3u) {
            staleDrops.fetch_add(available - static_cast<unsigned>(frames), std::memory_order_relaxed);
            tail = head - static_cast<unsigned>(frames);
        } else if (!inputData && (monitorMic || returning) && available < static_cast<unsigned>(frames)) {
            emptyCapture.fetch_add(static_cast<unsigned>(frames) - available, std::memory_order_relaxed);
        }
        std::array<float, (channelCount + 1) * 2> peak{};
        std::array<float, channelCount * 2> inputPeak{};
        std::array<float, channelCount * 2> activity{};
        std::array<Frame, chunkSize> source{}, file{}, web{}, cue{};
        const bool cueOutput = outputData && outputChannels == 4 && outputPatch == arsonplay::dsp::splitPfl;
        std::array<float,16> busPeak{};
        std::array<std::array<Frame,8>,chunkSize> sends{},busOutput{};
        std::array<float, chunkSize> sumL{}, sumR{}, l{}, r{};
        const int spectrumChannel = rta.target();
        std::array<float,channelCount> reduction{};
        const float nextMaster = master;
        const float smooth = .006f;
        for (int offset = 0; offset < frames; offset += chunkSize) {
            const int count = std::min(chunkSize, frames - offset);
            if (outputData) { arsonplay::media::render(file.data(),count,streamRate); arsonplay::browser::render(web.data(),count,streamRate); }
            for (int i = 0; i < count; ++i) {
                if (inputData) {
                    const auto* frame = inputData + (offset + i) * inputChannels;
                    source[i] = {frame[0], frame[inputChannels > 1 ? 1 : 0]};
                } else {
                    source[i] = tail != head ? ring[tail++ % ringSize] : Frame{};
                }
                sumL[i] = sumR[i] = 0.f; sends[i].fill({});
                if (cueOutput) cue[i] = {};
            }
            for (int c = 0; c < channelCount; ++c) {
                auto& ch = channels[c];
                const auto& p = ch.applied;
                const int route = static_cast<int>(p[0]);
                if (route == 0 || (route == 5 && !returning) || (route < 4 && returning)) {
                    if (c == spectrumChannel) rta.push(c,streamRate,nullptr,nullptr,count);
                    ch.cueGain = 0.f;
                    continue;
                }
                for (int i = 0; i < count; ++i) {
                    ch.trim += (p[1] - ch.trim) * smooth;
                    auto frame = route == 6 ? web[i] : route == 4 ? file[i] : source[i];
                    if (!std::isfinite(frame.left)) frame.left = 0.f;
                    if (!std::isfinite(frame.right)) frame.right = 0.f;
                    l[i] = (route == 2 ? frame.right : frame.left) * ch.trim;
                    r[i] = (route == 1 ? frame.left : frame.right) * ch.trim;
                    inputPeak[c * 2] = std::max(inputPeak[c * 2], std::abs(l[i]));
                    inputPeak[c * 2 + 1] = std::max(inputPeak[c * 2 + 1], std::abs(r[i]));
                    activity[c * 2] = std::max(inputPeak[c * 2], inputPeak[c * 2 + 1]);
                }
                if (p[4] > .5f) ch.gate.process(l.data(), r.data(), static_cast<unsigned>(count));
                for (int i = 0; i < count; ++i) {
                    activity[c * 2 + 1] = std::max({activity[c * 2 + 1], std::abs(l[i]), std::abs(r[i])});
                }
                if (c == spectrumChannel) rta.push(c,streamRate,l.data(),r.data(),count);
                ch.eq.process(l.data(), r.data(), count);
                ch.deEsser.process(l.data(), r.data(), count);
                ch.comp.process(l.data(), r.data(), count);
                reduction[c]=ch.comp.reductionDb();
                const float cueTarget = c == pflChannel && (route >= 4 || monitorMic) ? .5f : 0.f;
                if (cueOutput && (cueTarget > 0.f || ch.cueGain > 1e-6f)) {
                    for (int i = 0; i < count; ++i) {
                        ch.cueGain += (cueTarget - ch.cueGain) * smooth;
                        cue[i].left += l[i] * ch.cueGain;
                        cue[i].right += r[i] * ch.cueGain;
                    }
                } else ch.cueGain = 0.f;
                const bool feedsBus = route >= 4 || monitorMic;
                std::array<unsigned, 8> activeSends;
                unsigned activeSendCount = 0;
                if (feedsBus) {
                    for (unsigned b = 0; b < activeSends.size(); ++b) {
                        const auto j = c * 16 + b * 2;
                        if (sendTarget[j] != 0.f || sendTarget[j + 1] != 0.f ||
                            std::abs(sendGain[j]) >= 1e-7f || std::abs(sendGain[j + 1]) >= 1e-7f) {
                            activeSends[activeSendCount++] = b;
                        } else {
                            sendGain[j] = sendGain[j + 1] = 0.f;
                        }
                    }
                }
                for (int i = 0; i < count; ++i) {
                    ch.leftGain += (p[2] - ch.leftGain) * smooth;
                    ch.rightGain += (p[3] - ch.rightGain) * smooth;
                    const float left = l[i] * ch.leftGain;
                    const float right = r[i] * ch.rightGain;
                    peak[c * 2] = std::max(peak[c * 2], std::abs(left));
                    peak[c * 2 + 1] = std::max(peak[c * 2 + 1], std::abs(right));
                    if (feedsBus) {
                        for (unsigned k = 0; k < activeSendCount; ++k) {
                            const auto b = activeSends[k];
                            const auto j = c * 16 + b * 2;
                            sendGain[j] += (sendTarget[j] - sendGain[j]) * smooth;
                            sendGain[j + 1] += (sendTarget[j + 1] - sendGain[j + 1]) * smooth;
                            sends[i][b].left += l[i] * sendGain[j];
                            sends[i][b].right += r[i] * sendGain[j + 1];
                        }
                        sumL[i] += left;
                        sumR[i] += right;
                    }
                }
            }
            for (int i=0;i<count;++i) sendEngine.process(sends[i],busTargets.data(),busOutput[i]);
            for (unsigned bus = 0; bus < auxEq.size(); ++bus) {
                const int outputTarget = channelCount + 1 + static_cast<int>(bus);
                if (!auxEqActive[bus] && spectrumChannel != outputTarget) continue;
                for (int i=0;i<count;++i) { l[i]=busOutput[i][bus].left; r[i]=busOutput[i][bus].right; }
                auxEq[bus].process(l.data(),r.data(),count);
                if (spectrumChannel == outputTarget) rta.push(outputTarget,streamRate,l.data(),r.data(),count);
                for (int i=0;i<count;++i) busOutput[i][bus] = {l[i],r[i]};
            }
            for(int i=0;i<count;++i){
                for(unsigned b=0;b<8;++b){
                    const auto f=busOutput[i][b];
                    busPeak[b*2]=std::max(busPeak[b*2],std::abs(f.left));
                    busPeak[b*2+1]=std::max(busPeak[b*2+1],std::abs(f.right));
                    if(b>=4){sumL[i]+=f.left;sumR[i]+=f.right;}
                }
            }
            mainBus.processPreFader(sumL.data(),sumR.data(),count);
            for (int i = 0; i < count; ++i) {
                masterGain += (nextMaster - masterGain) * smooth;
                float left = sumL[i] * masterGain;
                float right = sumR[i] * masterGain;
                mainBus.limit(left,right);
                if (spectrumChannel == channelCount) { l[i] = left; r[i] = right; }
                peak[channelCount * 2] = std::max(peak[channelCount * 2], std::abs(left));
                peak[channelCount * 2 + 1] = std::max(peak[channelCount * 2 + 1], std::abs(right));
                if (outputData) {
                    arsonplay::dsp::writeStereoPairs(outputData + outputChannels * (offset + i),
                        outputChannels, outputPatch, {left, right}, busOutput[i], cue[i]);
                }
            }
            if (spectrumChannel == channelCount) rta.push(channelCount,streamRate,l.data(),r.data(),count);
        }
        for(unsigned b=0;b<16;++b)publishPeak(sendPeaks[b],busPeak[b]);
        for(int c=0;c<channelCount;++c)compGr[c].store(reduction[c],std::memory_order_relaxed);
        mainCompGr.store(mainBus.compressorReductionDb(),std::memory_order_relaxed);
        mainLimiterGain.store(mainBus.limiterGain(),std::memory_order_relaxed);
        if (!inputData) read.store(tail, std::memory_order_release);
        for (unsigned i = 0; i < peak.size(); ++i) publishPeak(peaks[i], peak[i]);
        for (unsigned i = 0; i < inputPeak.size(); ++i) publishPeak(inputPeaks[i], inputPeak[i]);
        for (unsigned i = 0; i < activity.size(); ++i) gateActivity[i].store(activity[i], std::memory_order_relaxed);
    }
};

Monitor monitor;
}

extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_open(JNIEnv*, jobject, jint input, jint output, jboolean listenMic, jboolean returnInput, jboolean splitOutput) {
    return monitor.start(input, output, listenMic, returnInput, splitOutput);
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_close(JNIEnv*, jobject) {
    monitor.stop();
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_tuneOutputBuffer(JNIEnv*, jobject) {
    monitor.tuneOutputBuffer();
}
extern "C" JNIEXPORT jlongArray JNICALL Java_com_arsonplay_mixer_NativeAudio_readAudioHealth(JNIEnv* env, jobject) {
    const auto health = monitor.health();
    const auto size = static_cast<jsize>(health.size());
    const auto result = env->NewLongArray(size);
    if (result) env->SetLongArrayRegion(result, 0, size, health.data());
    return result;
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_profileAudio(JNIEnv*, jobject, jboolean enabled) {
    monitor.profile(enabled);
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_disarmMicMonitor(JNIEnv*, jobject) {
    monitor.disarmMicMonitor();
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_monitorActive(JNIEnv*, jobject) {
    return monitor.monitoringMic();
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_fault(JNIEnv*, jobject) {
    return static_cast<jint>(monitor.faultMask());
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_openFaultEvents(JNIEnv*, jobject) {
    return monitor.duplicateFaultEvents();
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_drainFaultEvents(JNIEnv*, jobject) {
    monitor.drainFaultEvents();
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_com_arsonplay_mixer_NativeAudio_enhancerPreset(JNIEnv* env,jobject,jint index) {
    using namespace armix::builtin_fx::enhancer;
    if (index<0 || static_cast<std::size_t>(index)>=presets.size()) return nullptr;
    const auto& p=presets[static_cast<std::size_t>(index)].params;
    const float data[]={p.amount,p.bass,p.body,p.detail,p.width,p.trimDb,p.smart?1.f:0.f};
    auto result=env->NewFloatArray(7);
    if (result) env->SetFloatArrayRegion(result,0,7,data);
    return result;
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_setSonKuEnabled(JNIEnv*, jobject, jboolean enabled) {
    arsonplay::media::setSpatialEnabled(enabled);
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_setBrowserSonKuEnabled(JNIEnv*, jobject, jboolean enabled) {
    arsonplay::browser::setSpatialEnabled(enabled);
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_setBrowserSonKuControls(JNIEnv* env, jobject, jfloatArray controls) {
    arsonplay::browser::SpatialControls values{};
    const auto count = static_cast<jsize>(values.size());
    if (!controls || env->GetArrayLength(controls) != count) return;
    env->GetFloatArrayRegion(controls, 0, count, values.data());
    if (!env->ExceptionCheck()) arsonplay::browser::setSpatialControls(values);
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_arsonplay_mixer_NativeAudio_browserSonKuAzimuth(JNIEnv*, jobject) {
    return arsonplay::browser::azimuth();
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_browserSonKuStatus(JNIEnv*, jobject) {
    return static_cast<jint>(arsonplay::browser::spatialStatus());
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_sonKuStatus(JNIEnv*, jobject) {
    return static_cast<jint>(arsonplay::media::spatialStatus());
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_outputDeviceId(JNIEnv*, jobject) {
    // Only queried by the serialized route worker immediately after open.
    return monitor.outputDeviceId();
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_outputChannelCount(JNIEnv*, jobject) {
    return monitor.outputChannelCount();
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_inputDeviceId(JNIEnv*, jobject) {
    return monitor.inputDeviceId();
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_returnActive(JNIEnv*, jobject) {
    return monitor.returning();
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_apply(JNIEnv* env, jobject, jfloatArray array) {
    Monitor::Controls::Snapshot copy{};
    if (!array || env->GetArrayLength(array)!=parameterCount) return JNI_FALSE;
    env->GetFloatArrayRegion(array, 0, static_cast<jsize>(copy.size()), copy.data());
    return !env->ExceptionCheck() && monitor.publish(copy);
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_applyChanges(JNIEnv* env,jobject,jfloatArray array,jint count) {
    if (!array || count<0 || count>parameterCount || env->GetArrayLength(array)<count*2) return JNI_FALSE;
    std::array<float,parameterCount*2> raw{};
    std::array<Monitor::Controls::Change,parameterCount> changes{};
    env->GetFloatArrayRegion(array,0,count*2,raw.data());
    if(env->ExceptionCheck())return JNI_FALSE;
    for(int i=0;i<count;++i){
        const auto index=raw[i*2];
        if(!std::isfinite(index)||index<0||index>=parameterCount||std::floor(index)!=index)return JNI_FALSE;
        changes[i]={static_cast<unsigned>(index),raw[i*2+1]};
    }
    return monitor.patch(changes.data(),static_cast<unsigned>(count));
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_readAcceptedControls(JNIEnv* env,jobject,jfloatArray array) {
    if(!array||env->GetArrayLength(array)!=parameterCount)return;
    Monitor::Controls::Snapshot copy{};
    monitor.readAccepted(copy);
    env->SetFloatArrayRegion(array,0,parameterCount,copy.data());
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_submitSession(JNIEnv* env,jobject,jfloatArray array) {
    Monitor::Session::Intent in{};
    if(!array||env->GetArrayLength(array)!=static_cast<jsize>(in.size()))return JNI_FALSE;
    env->GetFloatArrayRegion(array,0,in.size(),in.data());
    return !env->ExceptionCheck()&&monitor.submit(in);
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_submitSessionChanges(JNIEnv* env,jobject,jfloatArray array,jint count) {
    constexpr auto size=Monitor::Session::count;
    if(!array||count<0||static_cast<unsigned>(count)>size||env->GetArrayLength(array)<count*2)return JNI_FALSE;
    std::array<float,size*2> raw{};
    std::array<Monitor::Session::Change,size> changes{};
    env->GetFloatArrayRegion(array,0,count*2,raw.data());
    if(env->ExceptionCheck())return JNI_FALSE;
    for(int i=0;i<count;++i){
        const float index=raw[i*2];
        if(!std::isfinite(index)||index<0||index>=size||std::floor(index)!=index)return JNI_FALSE;
        changes[i]={static_cast<unsigned>(index),raw[i*2+1]};
    }
    return monitor.submitChanges(changes.data(),static_cast<unsigned>(count));
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_readSession(JNIEnv* env,jobject,jfloatArray array) {
    const auto& session=monitor.acceptedSession();
    const auto& in=session.accepted();
    if(!session.hasAccepted()||!array||env->GetArrayLength(array)!=static_cast<jsize>(in.size()))return JNI_FALSE;
    env->SetFloatArrayRegion(array,0,in.size(),in.data());
    return !env->ExceptionCheck();
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_readSessionOwners(JNIEnv* env,jobject,jintArray array) {
    const auto& graph=monitor.acceptedSession().graph();
    const jint ids[]={static_cast<jint>(graph.player),static_cast<jint>(graph.usbReturn),static_cast<jint>(graph.firstSound),static_cast<jint>(graph.browser)};
    if(array&&env->GetArrayLength(array)==4)env->SetIntArrayRegion(array,0,4,ids);
}

extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_readMainDynamics(JNIEnv* env,jobject,jfloatArray array) {
    const float values[]={monitor.mainCompGr.load(std::memory_order_relaxed),monitor.mainLimiterGain.load(std::memory_order_relaxed)};
    env->SetFloatArrayRegion(array,0,2,values);
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_readPeaks(JNIEnv* env, jobject, jfloatArray array, jboolean preFader) {
    std::array<float, (channelCount + 1) * 2> copy{};
    for (unsigned i = 0; i < copy.size(); ++i) {
        const auto output = monitor.peaks[i].exchange(0.f, std::memory_order_relaxed);
        if (i >= monitor.inputPeaks.size()) {
            copy[i] = output;
        } else {
            const auto input = monitor.inputPeaks[i].exchange(0.f, std::memory_order_relaxed);
            copy[i] = preFader ? input : output;
        }
    }
    env->SetFloatArrayRegion(array, 0, static_cast<jsize>(copy.size()), copy.data());
}

extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_setRtaTarget(JNIEnv*,jobject,jint token) {
    monitor.rta.request(token);
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_readRta(JNIEnv* env,jobject,jint token,jfloatArray values) {
    // Called only by analysis worker, not from render.
    thread_local arsonplay::dsp::RtaTap::Snapshot snapshot;
    if(!monitor.rta.take(token,snapshot))return JNI_FALSE;
    thread_local arsonplay::dsp::RtaAnalyzer analyzer;
    std::array<float,arsonplay::dsp::RtaTap::bins> result{};
    analyzer.analyze(snapshot,result.data());
    env->SetFloatArrayRegion(values,0,result.size(),result.data());
    return JNI_TRUE;
}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_renderRate(JNIEnv*,jobject) {
    return monitor.actualRate.load(std::memory_order_relaxed);
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_arsonplay_mixer_NativeAudio_channelReduction(JNIEnv*,jobject,jint channel) {
    return channel>=0&&channel<channelCount?monitor.compGr[channel].load(std::memory_order_relaxed):0.f;
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_readGateActivity(JNIEnv* env, jobject, jint channel, jfloatArray array) {
    if (channel < 0 || channel >= channelCount) return;
    const int index = channel * 2;
    const float result[] = {monitor.gateActivity[index].load(std::memory_order_relaxed),
        monitor.gateActivity[index + 1].load(std::memory_order_relaxed)};
    env->SetFloatArrayRegion(array, 0, 2, result);
}


extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_resetMedia(JNIEnv*, jobject) {
    arsonplay::media::resetDecoded();
}

extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_setMediaPlaying(JNIEnv*, jobject, jboolean enabled) {
    arsonplay::media::setPlaying(enabled);
}

extern "C" JNIEXPORT jlong JNICALL Java_com_arsonplay_mixer_NativeAudio_consumedMediaFrames(JNIEnv*, jobject) {
    return static_cast<jlong>(arsonplay::media::consumedFrames());
}

extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_pendingMedia(JNIEnv*, jobject) {
    return static_cast<jint>(arsonplay::media::pending());
}

extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_pushMedia(
    JNIEnv* env, jobject, jobject buffer, jint offset, jint frames, jint rate) {
    auto* pcm = static_cast<const float*>(env->GetDirectBufferAddress(buffer));
    const auto size = env->GetDirectBufferCapacity(buffer);
    if (!pcm || offset < 0 || frames <= 0 || rate < 8000 || rate > 384000 ||
        (static_cast<jlong>(offset) + frames) * 2 * static_cast<jlong>(sizeof(float)) > size) return 0;
    return static_cast<jint>(arsonplay::media::pushDecoded(pcm + offset * 2, frames, rate));
}

extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_setBrowserPlaying(JNIEnv*,jobject,jboolean enabled){arsonplay::browser::setPlaying(enabled);}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_resetBrowser(JNIEnv*,jobject){arsonplay::browser::resetDecoded();}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_pendingBrowser(JNIEnv*,jobject){return arsonplay::browser::pending();}
extern "C" JNIEXPORT jint JNICALL Java_com_arsonplay_mixer_NativeAudio_pushBrowser(JNIEnv* env,jobject,jobject buffer,jint offset,jint frames,jint rate){
    auto* pcm=static_cast<const float*>(env->GetDirectBufferAddress(buffer));
    const auto size=env->GetDirectBufferCapacity(buffer);
    if(!pcm||offset<0||frames<=0||rate<8000||rate>384000||(static_cast<jlong>(offset)+frames)*2*static_cast<jlong>(sizeof(float))>size)return 0;
    return arsonplay::browser::pushDecoded(pcm+static_cast<std::size_t>(offset)*2,frames,rate);
}
extern "C" JNIEXPORT void JNICALL Java_com_arsonplay_mixer_NativeAudio_readSendPeaks(JNIEnv* env,jobject,jfloatArray array){
    if(!array||env->GetArrayLength(array)!=16)return;
    float out[16]{};for(unsigned i=0;i<16;++i)out[i]=monitor.sendPeaks[i].exchange(0.f,std::memory_order_relaxed);
    env->SetFloatArrayRegion(array,0,16,out);
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_arsonplay_mixer_NativeAudio_pushBrowserLive(
    JNIEnv* env, jobject, jobject buffer, jint frames, jint rate) {
    if (!buffer || frames <= 0 || frames > 1024 || rate < 8000 || rate > 192000) return JNI_FALSE;
    const auto* pcm = static_cast<const float*>(env->GetDirectBufferAddress(buffer));
    if (!pcm || env->GetDirectBufferCapacity(buffer) < frames * 2 * static_cast<jlong>(sizeof(float))) {
        return JNI_FALSE;
    }
    return arsonplay::browser::pushLive(pcm, frames, rate) ? JNI_TRUE : JNI_FALSE;
}
