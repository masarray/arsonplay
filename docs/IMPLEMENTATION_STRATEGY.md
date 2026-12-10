# Implementation strategy — ArSonPlay V2
Date: 2026-12-10 | status: M0 specification and visual candidate; no APK yet.

## Sequence and exit criteria
| Milestone | Work and deliverable | Gate / exit |
|---|---|---|
| M0 | Research, PRD/ARD/TRD, editable landscape Figma, source asset inventory | Owner visual review; architecture decisions recorded; no desktop edits |
| M1a | Minimal native Android app + Oboe full-duplex backend; diagnostics; USB 2×2; physical input selection and safe gain/mute; route recovery | Exact-source debug APK; analog loopback and real mic evidence on phone/interface. Confirm system shared and low-latency route, actual device/channel mapping |
| M1b | Visible YouTube player workspace, volume controller, native mic coexistence; local PCM decoder proof | Same APK family; verify independent audio on common USB output, actual player behavior and network error isolation. If shared route latency poor, compare supported device/buffer or alternate output, document tradeoff; do not block native mixer |
| M2a | Real-time graph, portable DSP audit and core channel/FX buses, DSP tests, local PCM music | No callback blocking, correct audio and parameter binding, basic stereo output/limiter |
| M2b | Landscape console and contextual EQ/COMP/GATE/FX/player, banked channels, Smart I/O persistence and original artwork | Real UI screenshots, touch tests, meaningful live meters, no fake states; FIELD candidate with 30-min session |
| M3 | AUX/FX routing, PFL on supported monitor route, snapshots, meters, recording, actual multichannel system backend | Physical channel mapping, pre/post semantics and recording evidence; compatibility report |
| M4 | Advanced direct USB driver evaluation, capture/remote/advanced DSP, polished release | Separate backend decision with measured coexistence, license and compatibility; public release only after FIELD acceptance |

## First concrete implementation backlog (M1)
1. Scaffold Gradle/CMake Kotlin service + native library, pin versions, one fast build workflow; no large UI rewrite before audio proof.
2. Implement IAudioBackend and Oboe adapter using FullDuplexStream or equivalent; bounded input/output callback, dry pass-through, gain ramp and actual route telemetry. Unit tests for mute/gain and queue boundaries.
3. Implement DeviceInventory and RouteController; persist verified profile, detect disconnect, prevent unsafe speaker fallback; UI simple route selector and live PCM meter. Verify on a physical USB 2×2 interface.
4. Integrate official visible YouTube IFrame and small player volume control; qualify shared route. Record actual audio focus, sharing mode and output route. If player cannot share exclusive backend, switch shared or isolate alternative verified path. Native mixer remains usable.
5. Deliver one debug/FIELD APK per significant milestone with commit, artifact link, device notes and remaining limitations; do not label successful build as hardware acceptance.

## Parallel but bounded
Visual designer develops original asset-based native controls and screens in ArSonPlay Figma only; don't modify ArSonMix PC. DSP portability audit can run while M1 hardware trial progresses; defer major engine expansion until duplex path proven. One canonical session and route planner, no duplicate UI state or separate per-tab audio engines. V1 HTML is historical; no need to repeatedly repair it to become production Android. Reuse verified assets and pure DSP where appropriate, not desktop-specific GUI or I/O.

## Gates / release discipline
Refresh HEAD main, AGENTS.md if present, open PRs and relevant diffs before changes. Atomic coherent commits; non-force expected-HEAD updates, preserve parallel changes. Targeted unit/compile checks based on change impact, actual phone tests for hardware. Release APK signing and public distribution separate from field artifacts. Document unqualified devices, source-specific limitations, and fallback. 
