# ArSonPlay — Professional Android Digital Mixer

**Status:** Android 0.7 FIELD candidate uses the canonical Ruby YouTube strip and native PCM PEQ/compressor.

ArSonPlay turns an Android phone and USB audio interface into a local digital mixing console with real-time vocal/instrument DSP, local file playback, and an integrated browser. Soundcraft Ui24R Phone is the interaction benchmark; ArSonMix is the hardware artwork source. Neither third-party branding nor remote-control hardware dependencies are required.

## Android FIELD

The app requires Android 9 or newer. The [Android FIELD workflow](https://github.com/masarray/arsonplay/actions/workflows/android-field.yml) builds a debug-signed APK with the exact commit in the artifact name. Extract the Actions artifact ZIP, then open the APK on the phone. Installing over another FIELD build requires the same debug certificate. Android rejects an in-place update when certificates differ.

- **Visual and touch** — In landscape, test channel banking and MAIN access, drag faders and DSP handles, and check mute/solo, routing, snapshots, and session restoration after relaunch. Demo meters are off by default, including for existing 0.1 sessions.
- **Live metering** — Tap ENABLE LIVE INPUT below the wordmark or in I/O, then grant microphone access. Built-in mic and supported USB input drive the meters with the monitor output closed. GAIN shows the input after trim and before fader, mute, and gate. MIX and MAIN show the processed mix.
- **Audio monitor** — Connect wired headphones or a USB interface, select the input and output in I/O, then enable MONITOR. Check L/R routing, gain, pan, mute/solo, MAIN, and the expander. Start with the MAIN fader down and raise it to a comfortable level. Test unplug/reconnect with the same route.
- **Player** — WEB and FILE share the header. WIDE hides the side strips. Web audio plays through Android by default, independently of the microphone permission, USB and mixer settings. The Ruby YouTube strip and VOL key control Android media volume, including supported Bluetooth and wired outputs. The meter is unlit and SOLO unavailable in direct mode; MAIN controls native PCM only. On supported WebView providers, MUTE controls web audio independently of Android volume. Web playback stays selected across mixer pages; FILE selects the native media source. SOURCE selects automatic playback, silent web or USB Player Return. Silent web playback requires an up-to-date WebView provider.
- **USB Player Return** — Connect a second player’s stereo line output to a class-compliant USB audio interface with two inputs. Connect that interface to the Android device running ArSonPlay and choose PLAYER → WEB → SOURCE → USB return. ArSonPlay reserves the captured L/R pair for Player Return while this source is active, avoiding duplicate feeds from the ordinary input strips. Watch the return and MAIN meters and confirm that MAIN mute affects the output. Select Silent web or Auto to restore the ordinary input assignments. The integrated WebView does not supply PCM to this return.
- **Local PCM** — Open a mono or stereo audio file in PLAYER → FILE. The selected LOCAL MEDIA strip drives the real channel and MAIN meters and responds to gain, fader, pan, mute, solo and expander. MAIN controls the Android, wired, or USB output. Mic monitoring still requires wired headphones or a USB output.
- **Online PCM** — Open a direct HTTPS audio-file link under PLAYER → FILE → OPEN LINK. ArSonPlay stages up to 64 MiB before decoding into the same mixer channel. Cancel is available during staging. A selected wired or USB output that disconnects waits for reconnection instead of falling back to the speaker. YouTube pages and live playlists stay in WEB.
- **Current DSP scope** — Three-band peaking EQ and stereo-linked compressor now process native input, local/direct-link media and USB return PCM, with no lookahead. Existing schema-1 preview settings are retained but EQ/COMP are bypassed on migration; enable explicitly in channel edit. AUX/FX, RTA and de-esser are not live DSP. Browser audio uses the Android playback route. Playback Capture provides a copy of eligible Android audio, not exclusive routing; WebView direct mode must not fabricate PCM telemetry. See [Android playback capture](https://developer.android.com/media/platform/av-capture) and [low latency audio](https://developer.android.com/games/sdk/oboe/low-latency-audio).

The approved hardware PNGs are staged from the existing prototype asset library at build time. The bundled Inter is a variable-font subset under the SIL Open Font License.

## Current design and engineering authority

- [PRD](docs/PRD.md) — scope, personas, workflows, feature priorities and acceptance.
- [ARD](docs/ARD.md) — native architecture, signal graph, player isolation, Smart I/O and lifecycle.
- [TRD](docs/TRD.md) — implementation contracts, DSP, latency, hardware capability and qualification.
- [Implementation strategy](docs/IMPLEMENTATION_STRATEGY.md) — staged field delivery and decision gates.
- [Research and benchmark](docs/RESEARCH.md) — source evidence, reference observations and open questions.
- [Figma V2 editable screen board](https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN?node-id=11-2) · [MIX](https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN?node-id=11-708) · [YouTube workspace](https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN?node-id=12-2709).

V2 supersedes V1's narrow channel layout. The old [V1 web prototype](prototype/index.html) and [layout contract](docs/MOBILE_LAYOUT_CONTRACT.md) remain historical, not the Android implementation specification. Original [asset provenance](prototype/asset-provenance.json) remains valid; do not redraw approved assets for production. Original Silver fader, V9 keys and graphite source texture are now present in Figma; V3 wordmark remains a visual candidate; navigation uses the owner-pasted Silver/Green and contextual color artwork; all logical strips are stereo with 102dp body + 6dp gap, 7+MAIN at 873×393. Demo levels are not live audio.

## Engineering principle

One authoritative engine; UI never owns audio state. First prove real USB duplex monitoring and player coexistence, then expand DSP/routing. Preserve valid user settings. Recover gracefully from route failure; don't silently substitute inputs or claim inaccessible hardware features. Keep desktop ArSonMix unchanged.

## Current hardware visual correction
- [Original-hardware visual prototype](prototype/v2/index.html) (open local clone; visual demo only).
- [V51 meter and original PNG visual contract](docs/HARDWARE_VISUAL_CONTRACT.md).

- [V3 raster assets](prototype/assets/hardware-v3) · [Figma asset masters](https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN?node-id=28-5238).

- [Owner-reference FLUX key assets](prototype/assets/hardware-flux) · [Exact Figma source and export masters](https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN?node-id=34-5192).

- [Current stereo hardware PNGs](prototype/assets/hardware-stereo) · [Figma hardware masters](https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN?node-id=44-5757). Earlier FLUX assets are historical only.

- Current visual refinement: [shared ArSonMix pocket and calibrated fader contract](docs/HARDWARE_VISUAL_CONTRACT.md); uniform command key geometry and PLAYER volume preview use shared fader rendering.
