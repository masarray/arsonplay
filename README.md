# ArSonPlay — Professional Android Digital Mixer

**Status:** Android M1 FIELD candidate. Hardware and visual acceptance are pending.

ArSonPlay turns an Android phone and USB audio interface into a local digital mixing console with real-time vocal/instrument DSP, local PCM media, and an embedded YouTube player. Soundcraft Ui24R Phone is the interaction benchmark; ArSonMix is the hardware artwork source. Neither third-party branding nor remote-control hardware dependencies are required.

## Android FIELD

The app requires Android 9 or newer. The [Android FIELD workflow](https://github.com/masarray/arsonplay/actions/workflows/android-field.yml) builds a debug-signed APK with the exact commit in the artifact name. Extract the Actions artifact ZIP, then open the APK on the phone.

- **Visual and touch** — In landscape, test channel banking and MAIN access, drag faders and DSP handles, and check mute/solo, routing, snapshots, and session restoration after relaunch. DEMO SIGNALS can be disabled in I/O.
- **Audio monitor** — Connect wired headphones or a USB interface, select the input and output in I/O, then enable MONITOR and grant mic access. Check L/R routing, gain, pan, mute/solo, MAIN, and the expander. Start with the MAIN fader down and raise it to a comfortable level. Test unplug/reconnect with the same route.
- **Player** — Select a local audio file and try transport and level. LOCAL MEDIA uses direct volume control. YouTube opens externally.
- **Current DSP scope** — Input monitor, channel gain/fader/pan, mute/solo, MAIN, and stereo expander process PCM. PEQ, compressor, AUX/FX and their pending DSP operations are editable previews. Meter DEMO, PEQ RTA DEMO, and compressor GR DEMO are synthesized. The expander PRE/POST and mixer meters read monitored PCM when LIVE.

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
