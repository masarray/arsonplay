# Product Requirements Document — ArSonPlay V2
Date: 2026-12-10 | Status: proposed engineering baseline, owner visual acceptance pending.
References: [Research](RESEARCH.md), [ARD](ARD.md), [TRD](TRD.md), [Roadmap](IMPLEMENTATION_STRATEGY.md).

## 1. Product intent and target users
A smartphone is the audio processor, not merely a network remote. Primary users: karaoke/vocal performers and mobile content creators with USB 2×2 interfaces, then live sound engineers with compatible multichannel hardware. Standalone operation without a PC, external digital mixer, account or internet for native mixing. YouTube requires connectivity. First launch leads to usable monitoring on a suitable wired route, with understandable source/output choices, no configuration maze.

## 2. Jobs to be done
- Connect class-compliant USB interface via OTG/USB-C (powered hub when necessary); choose input/output; verify actual route; hear a dry mic with low latency and add FX.
- Every logical mixer channel is stereo (L/R with one linked fader and independent meters); mono hardware sources can be explicitly mapped to both lanes without claiming a physical stereo input. Mix two vocals and stereo music, control mute, solo, trim, pan, faders, FX sends and master; change view without dropping audio.
- Play a local track or supported embedded YouTube video with independent volume; retain visible player while YouTube plays. For YouTube control-only path, distinguish volume from PCM DSP and master bus.
- Edit a selected channel in full landscape workspace; adjust EQ/comp/gate directly; return to mixer in one action.
- Save/recall session and presets, preserve valid user configuration across app restart and device reconnect; review actual I/O status and resolve faults without resetting mix.

## 3. Scope and priority
| ID | Priority / milestone | Requirement | Acceptance |
|---|---|---|---|
| P-01 | M1 | USB/built-in/wired route detection and actual route validation | Open supported 2×2 route; independent input 1/2 verified, no swapped channel; explicitly start monitoring |
| P-02 | M1 | Dry full-duplex native monitor and gain/mute | Physical loopback report; no unbounded work on callback; wired output audible; direct monitor on interface distinguished from app monitor |
| P-03 | M1 | Embedded YouTube visible player with independent volume | Mic continues while player plays; mute/volume independently audible on common output; no false PCM meter or master claim; unsupported embed handled |
| P-04 | M2 | Local stereo PCM player + channel bank and MAIN | Local track fully in graph; actual PCM meter; mute, pan, fader, solo and MAIN match graph; repeatable source routing |
| P-05 | M2 | Channel DSP | HPF/LPF, 4-band PEQ, compressor, gate, de-esser, FX sends; DSP bypass and parameters audible and graph consistent |
| P-06 | M2 | FX buses and master | Reverb/delay first; returns with own fader; linked stereo bus; limiter and clip indicator; no destructive clipping in normal use |
| P-07 | M2 | Full contextual UX | MIX, GAIN, selected channel, PEQ, COMP, GATE, FX SENDS, player, I/O; no oversized permanent panels; one tap/back to mixer |
| P-08 | M2 | Persistence and recovery | Versioned session atomically written; previous successful explicit setup preferred; user changes retained; no unrelated mute on player or device failure |
| P-09 | M3 | AUX and multichannel routing | Actual backend channels determine availability; mono/stereo patching, pre/post sends, hardware output mapping; no fabricated buses |
| P-10 | M3 | Overview, snapshots, local recording | Real levels, peak hold, scene recall with channel safes, stereo PCM bus recording; multitrack only exposed where supported |
| P-11 | M4 | Advanced USB backend, capture, remote, advanced DSP | Separate capability tests; no promise of system-wide audio interception or protected YouTube PCM |

M1 is a narrow proof, not public release. M2 is minimum professional FIELD candidate after M1 evidence; M3/M4 expand only validated paths. No compulsory USB driver purchase. No requirement to use VB-Cable, root or external PC. Optional licensed driver integration depends on technical and license evaluation.

## 4. GUI / UX
Soundcraft reference: [phone demo](https://www.soundcraft.com/ui24-software-demo/phone.html), [official demo page](https://www.soundcraft.com/ui24demo/). Figma [V2 board](https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN?node-id=11-2). Screen content uses logical dp, not raw hardware pixels.
- Landscape-first at available 873×393 dp; 102dp stereo strip body + 6dp separation (108dp pitch), 116dp fixed master; 7 strips + MAIN at that width; 5 with 165dp bus selector. Fit actual insets; horizontal bank/scroll, no forced squeezing. Wide view test 960×432, narrow 640×360, portrait 360/393/412dp with fewer channels and pinned master; preserve selection and audio.
- Main fader owns almost all vertical real estate. 44–48dp compact command rail, narrow footer. Visual cap can be small while drag region is broad. Aim 48dp nonoverlapping controls where practical. Compact M/S legend is a state indicator; select channel for accessible explicit action. Test touch with real fingers, multitouch and font scaling, not just screenshot. Don't claim 48dp on tiny V2 graphic.
- Shared channel deck changes parameter context: MIX fader, GAIN digital trim, AUX/FX selected send. Clearly distinguish modes by colors, labels and values. Meters show actual signal tap. MAIN stays pinned in mixing views. Full editor takes rest of screen. Live gain and routing never conflated with hardware preamp capability.
- YouTube mode keeps player visible and meaningful controls (at least 200×200 CSS px), independent volume 0–100, no simulated PCM meter. Native master labeled DSP bus, not global YouTube master. Full editor while YouTube plays only if compliant visible split; otherwise offer pause and return. Local PCM may play throughout editor/rotation.
- Mute/solo/clip, routing and hardware availability are distinct, clear states. Unavailable input disabled individually with reason. No generic muted error covering whole mixer.
- Keep original ArSonMix PNG fader caps, pan and hardware textures as production visual assets. V2 editable components are provisional geometry/material references; do not mistake them for approved assets.
- Avoid Soundcraft trademarks, proprietary artwork and direct copied code. Own visual assets, similar functional organization.

## 5. Definition of FIELD acceptance
Exact-source installable APK, setup on at least three physical Android phones across two OEMs with two class-compliant interfaces, actual loopback audio evidence and measured round-trip latency per route, 30-minute stress session, reconnect and route change, user-selected state preserved, real independent mic/YouTube volume on qualified route, tested local media and core DSP, no uncontrolled acoustic feedback during recovery. Publish measured compatibility table and known gaps. Visual approval from owner after actual screenshots. No unsupported device guarantees.
