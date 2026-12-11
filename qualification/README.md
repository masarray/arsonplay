# Custom audio sink qualification — decision and scope

Issue #17 remains open. PR #19 only handles explicit HTTPS audio-file navigation. This isolated qualification does not change the PLAYER GUI or route arbitrary webpages.

## Backend decision
- Android System WebView's public mute API is not a replacement PCM sink. AudioPlaybackCapture copies eligible audio and does not exclusively route it.
- Media3 1.9.3 exposes AudioOutputProvider and AudioOutput: the adapter can replace AudioTrack entirely for app-owned audiovisual files. It is NOT a general web engine or YouTube playback implementation. This qualification uses synthetic, non-DRM material only.
- A maintained custom Chromium embedding would need a dedicated checkout/build, renderer/audio-service IPC, sandbox preservation, security update process, and device presentation clock. No Chromium build or patch is claimed here. The local execution container has ~30 GB free and no GitHub DNS/Android SDK; upstream Android build instructions require at least 100 GB free. Do not add it to the lightweight FIELD pipeline without a viable build/maintenance plan.
- Owner clarification: this product performs ordinary listening-time routing, volume, EQ and metering, not media file editing or downloading. Evaluate actual browser playback capabilities first. The ordinary WebView fallback still does not fulfill the mixer requirement.

## Reproducible qualification
A test-only Media3 adapter (1.9.3 exact dependency) runs in an isolated instrumentation invocation without MainActivity. It consumes decoded PCM16/float, mono/stereo, routes it into the existing native media ingress, and leaves unaccepted bytes in Media3's buffer. No AudioTrack is created by the adapter. Only one producer is admitted. The ordinary app has no Media3 runtime dependency. Native source-frame clock resets with queue epoch and does not advance on silence from pause/underrun. It is NOT a hardware presentation timestamp or a general multi-rate timeline; fixed source rate per epoch is assumed. Counter wraps after roughly 24.8h at 48k; test is 20s. No SonKu is enabled in this A/V test; its group delay and output device latency are unqualified.

The workflow generates its own synthetic H.264/AAC test media, builds test APKs, runs an API 35 emulator, verifies decoded video scheduling and native channel/main peaks, MAIN mute/unmute, pause and seek. Video scheduling vs mixer clock is not optical A/V sync, and internal peaks are not proof of speaker output exclusivity. A physical device test must measure acoustic/electrical A/V alignment, endpoint changes, no parallel dry output, and SonKu timing independently. No release/acceptance based only on this test.

Sources:
- https://github.com/androidx/media/blob/1.9.3/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/AudioOutput.java
- https://github.com/androidx/media/blob/1.9.3/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/AudioOutputProvider.java
- https://developer.android.com/reference/androidx/webkit/WebViewCompat
- https://developer.android.com/media/platform/av-capture
- https://chromium.googlesource.com/chromium/src/+/master/docs/android_build_instructions.md
- https://developers.google.com/youtube/terms/developer-policies

## Standard WebView PCM experiment (owner correction)
Before custom Chromium, test the existing Android WebView using standard Web Audio: HTMLVideoElement -> MediaElementAudioSourceNode -> AudioWorklet -> bounded binary message -> native media ingress. The worklet's output is silence; it does not connect a parallel audible dry path. The fixture is served through WebViewAssetLoader at its local HTTPS origin. The bridge is scoped to that origin and only one block can be in flight, with native queue pressure dropping the block rather than blocking render. Test asserts actual channel and MAIN meters, MAIN fader/mute and native PEQ attenuation, with no microphone. This is an experiment, not a production backend; the Web Audio standard can return silence for cross-origin media without CORS access, and a media element can already be attached to another graph. Do not change CORS or DRM behavior. No claim of YouTube compatibility, physical output exclusivity, continuous A/V timing or SonKu qualification. References: https://www.w3.org/TR/webaudio/ ; https://developer.android.com/reference/androidx/webkit/WebMessageCompat .
