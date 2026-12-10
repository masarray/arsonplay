# Architecture Requirements / Decision Document — ArSonPlay V2
Date: 2026-12-10 | proposed architecture, no implemented native engine yet.
Links: [PRD](PRD.md), [TRD](TRD.md), [strategy](IMPLEMENTATION_STRATEGY.md).

## 1. Decision: local native engine; separate control plane
Soundcraft Ui24R phone is a thin browser client to remote hardware DSP. ArSonPlay is an Android-hosted audio processor. Emulate navigation and operator workflow, not the remote hardware dependency. Use Kotlin Android host + Jetpack Compose/Canvas for the dense landscape console; native C++20 or C++17 baseline as supported by pinned NDK, CMake + Gradle, JNI narrow control interface. Oboe/AAudio for primary real-time stream. Avoid porting Windows-specific audio/GUI dependencies. Audit portable ArSonMix DSP for sample-rate correctness, dependencies, allocations and license; extract pure DSP, not duplicate business logic or fork blindly. Android UI renderer may use cached bitmaps/atlases and Canvas; WebView only embedded media. No per-meter WebView bridge flood.

```mermaid
flowchart LR
  UI["Kotlin / Compose control surface"] --> CM["Commands / canonical session"]
  CM --> LC["Audio lifecycle controller"]
  CM --> RT["C++ real-time mixer"]
  IO["USB / wired / device input"] --> IN["Oboe / input FIFO"]
  IN --> RT
  LM["Local decoder worker"] --> RT
  RT --> DSP["Native MAIN / AUX / PFL buses"]
  DSP --> OUT["Oboe / Android output"]
  DSP --> REC["Recorder FIFO / writer"]
  DSP --> M["Meter snapshots"]
  M --> UI
  UI --> YT["Visible YouTube IFrame controller"]
  YT --> OS["Android media playback mixer"]
  OUT --> OS
  OS --> HW["Verified wired / USB output"]
```

Diagram depicts the shared Android route, not a promise that an exclusive/direct USB endpoint can mix Android player audio. Native MAIN is not YouTube master on this path.

## 2. Signal model
Source descriptors: PhysicalInput (device stable identity and channel index), LocalPcm, FxReturn, AppCapturePcm (conditional), PlayerControl (volume/transport only). The latter never becomes a fictitious PCM node. Physical mono/stereo source format and available taps explicit. All logical mixer channels are stereo: explicit mono-to-L/R mapping or genuine L/R pair mapping, linked controls, independent L/R meter data and stereo balance; no fabricated physical inputs. Input graph: input -> trim/polarity -> HPF -> gate -> PEQ -> compressor/de-esser (fixed initial order, validate) -> pre-fader tap -> pan/fader/mute -> post-fader tap -> MAIN + per-bus AUX/FX. Define solo/PFL separately, no accidental mute of live MAIN; if no distinct monitor output, indicate cue unavailable or explicit safe monitoring mode. FX send -> reverb/delay processors -> stereo return -> MAIN, do not allow unbounded feedback routing. MAIN -> master gain -> limiter -> meters -> output. Local media decodes PCM asynchronously; seek/underflow never blocks RT. Recording consumes bounded FIFO from native bus/selected taps; writer outside callback. Use explicit logical bus count and actual hardware channel count; no assumption 10 visible channels = 10 USB inputs.

## 3. State ownership and concurrency
Canonical session model owned by engine controller (stable ChannelId, BusId, source capabilities, parameters, routing, selection). UI has ephemeral navigation only; optimistic values reconcile with engine ack/revision. Control thread serializes commands; coalesce continuous parameter changes per control. Realtime callback reads atomic parameter targets or immutable/preallocated graph version, updates smoothed values; structural changes prepared off-thread and swapped at block boundary with safe lifetime reclamation. Bounded SPSC queues for parameter/telemetry and FIFO; no allocation, logging, locks, JNI, file/network, wait or UI calls on callback. Fixed maximum channels/FX budget established by measured admission; only explicit capacity limit, not artificial UI restrictions. Meter snapshots (peak/RMS/clip/GR with epoch/sequence) at 30–60Hz UI; no PCM copied to UI. Non-RT meter and diagnostics report underruns, route, sample rate, channel count, input silenced state, stream status. Lifecycle service remains independent from Activity rotation or tab changes. Foreground service started during eligible visible user action with notification, microphone permission and declared types where required; native session and local audio focus coordinated. Incoming call/interruption produces predictable ramp/stop and explicit recovery.

## 4. Smart I/O state machine
States: Idle, Discovering, Opening, Running, Recovering, Degraded, Stopped. One coordinator owns stream creation/close, device notifications and generation token; stale callbacks cannot mutate current route. Enumerate AudioManager devices and USB capabilities; request user permission when necessary. Prioritize current valid user selection, then last known-good matched device profile, then viable candidate. Validate returned stream device IDs, channel count, rate, buffer, callback health, and optional user physical test, not just API open success. Never treat quiet input as failure; use actual errors/silenced reports. When hotplug or disconnect occurs, ramp affected output to zero and reopen selected safe route with bounded attempts/backoff; keep parameters, preserve preferred profile and separate temporary fallback; do not unexpectedly reroute live microphone to phone speaker (feedback). Show actionable status and manual alternative; prompt for unsafe acoustic fallback. Recover individual sources independently. Store confirmed route after successful explicit use; don't overwrite with transient fallback. No indiscriminate all-channel mute. Rate/buffer changes on controller, not callback.

## 5. Audio backends
A. Primary system USB/Android: Oboe synchronized full duplex; actual negotiated input/output channels, rate, performance and sharing mode. Request low latency, prefer shared when YouTube coexists, test exclusive only for native-only mode or verified coexistence. AAudio/Oboe fallback to compatible shared/other system path. USB device connection does not guarantee all channels exposed.
B. Built-in/wired: same DSP graph and adapter, use UNPROCESSED or suitable supported preset, document OEM processing; Bluetooth music output optional but not live-monitor-qualified.
C. Advanced direct USB: separate later spike, USB host descriptors, explicit user permission, UAC1/UAC2 support and isochronous transfer strategy (Android Java USB bulk APIs alone are insufficient), feedback endpoints and clock sync, power/hub/disconnect, license review. Evaluate existing driver technology vs own implementation before committing. Never claim generic ASIO on Android. Avoid OS and direct driver contending for same endpoints. Direct USB output is not automatically available to WebView; verify route coexistence or use a system-shared backend/physical loopback where appropriate.
D. Optional playback capture: Android 10+ MediaProjection/AudioPlaybackCapture with user consent and source policy. Capture is not redirection; exclude own engine and measure whether source original playback still reaches output. Enable reinjection only when duplicate playback and feedback are resolved on verified route. No DRM bypass; no promise for YouTube capture. Capture revocation stops that source, not mixer.

## 6. Player architecture
Embed official visible IFrame inside isolated WebView, origin/referrer/app identity configured according to current API requirements. Narrow allowlisted JS commands and callbacks (ready, transport, volume, error); never expose privileged JNI bridge to arbitrary webpages. Debounce volume changes; UI displays confirmed player volume, not inferred audio amplitude. Separate PlayerController handles buffering/network/focus; never blocks DSP. On system shared route, native DSP output and player combine in Android audio mixer if device allows. App-level volume control remains independent. Native main limiter/EQ/recording do not include YouTube PCM; optional linked user control of native master and player volume is two commands, not real bus DSP, and not M1 requirement. Local PCM path provides full mixing, EQ/FX/recording and background audio. Keep YouTube video displayed, pause when hidden unless a documented allowed visible mode is supported; no audio extraction or download. For unsupported videos/network, present actionable source-specific message and local player fallback.

## 7. Persistence and interfaces
Versioned session file atomic temp-write/rename; migrate schemas and validate ranges; durable mixer settings vs device profile vs UI state separate. Snapshots include parameters/routing by stable IDs, exclude physical route and hardware controls by default; apply transaction with safe gain ramp, channel safes. Explicit route change can update device profile after verification. Graph schema and parameter IDs stable for future remote control; no remote server in M1. Local files use SAF/storage grants; diagnostics redact private media URLs/tokens. No external telemetry without user choice.

## 8. Tradeoffs and unresolved decisions
Native Compose Canvas vs porting WebView: prioritize native touch latency and isolation; reusable artwork and DSP, not desktop DOM structure. Candidate 2×2 first then multichannel; UAC driver licensing, supported hardware rates, output sharing, audio focus and latency are device-dependent and must be measured. Choose minSdk 29 proposal (AAudio + capture-era OS; capture optional), targetSdk set from current build/Play requirements at implementation. No fixed Android tool versions invented until pinned. All choices subject to physical M1 findings. 
