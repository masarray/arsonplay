# ArSonPlay engineering contract

## Availability and reliability

- Keep the console and accepted mix responsive during device probes, route retries, browser renderer recovery and source errors. A blocked route worker may retain one latest pending intent. Never wait for routing, network or capture setup on the UI or audio callback.
- Preserve a verified output across isolated input loss or source interruptions. Admit a replacement output independently from its input. A removed or faulted route recovers through a safe fallback, and mic monitoring remains gated by explicit intent and a verified endpoint.
- Browser PCM routing is a preference until the native output can take over. Direct listening stays available during negotiation or loss, respecting explicit user mute. Preserve source ownership, bounded queues and honest meter/fader status.

## Audio ownership — non-negotiable
- ArSonPlay is the Android ArSonMix counterpart; approved Figma is the visual authority. Preserve working source routing and user settings.
- Live microphone/USB monitoring is a separate deadline-critical domain. No SonKu/HRTF/HRIR, spatial reverb, heavy convolution, media decode or network I/O in its graph or AAudio callback.
- 8D SonKu is entertainment processing ONLY: app-owned player PCM and future authorized YouTube PCM. Never a MAIN/master insert; never arbitrary physical capture. Preserve original upstream DSP and approved preset. Decoder/media worker owns all heavy processing before the bounded PCM queue; callback only consumes ready PCM. No extra queue unless justified by measured needs. No wait/lock/allocation/I/O in RT callback.
- Unsupported rate, absent PCM, preparation failure, denied mic permission or input failure must not silence healthy sources. Bypass only the affected effect. Direct YouTube remains audible through Android media policy; no fabricated meters or unauthorized extraction. Do not claim PCM processing without evidence.
- Output route recovery must not needlessly restart healthy sources. AUTO selection and explicit user intent are authoritative; protect against acoustic feedback without blocking ordinary playback.
- Before editing/merging refresh live main, relevant PRs and rules; preserve concurrent work. Run targeted tests including media isolation regression. Distinguish source, CI artifact, physical acceptance and public release.

## PLAYER acceptance (owner correction)
- Product requirement: YouTube is intended as a real mixer source, not a browser with an Android device-volume proxy. Direct playback is a compatibility fallback only, not fulfillment of this requirement. Keep its ruby fader usable for Android media volume (explicitly labeled), even when PCM is unavailable. Never disable playback or its ordinary volume control just because independent PCM is not admitted. Do not auto-raise a deliberately zero device volume; the user may move the fader immediately. Never declare PLAYER/P1 acceptance or public release on CI alone while direct audio bypasses the graph.
- Required evidence on the intended Android device: real YouTube source PCM, independent source fader and genuine meters, MAIN mute/fader/DSP governing audible playback with no parallel dry output, mic-independent music, and SonKu only in authorized media worker. No fabricated telemetry or unsafe capture/feedback workaround. Ordinary playback routing and listening-time effects are the intent, not downloading/editing files. Identify specific backend capability limits and feasible alternatives.
- Preserve clean full-height video viewport between the approved strips. No persistent secondary button row below video. Put optional actions in the contextual PLAYER header menu.

## Core reconciliation
- Follow upstream ArSonMix native accepted-state, stable IDs, independent source ingress and bounded scalar/structural publication semantics. Migrate incrementally; fixed Android slots remain a transitional ABI. Preserve existing DSP, device lifecycle, persistence and frozen Figma. ACR source integration is independent of browser qualification. Do not restart unchanged Media3 or DSP research. Distinguish compile, integrated PCM proof and physical acceptance.

## Android console scope — owner clarification
- No WIRE or free-form node graph UI on Android. Follow Soundcraft Ui workflow: source-to-channel input patch, channel-to-MAIN by default, dedicated AUX and FX send mixes (pre/post where applicable), FX returns and explicit output patch. Retain approved artwork, not desktop workflow complexity. Implement actual send/return signal paths before claiming them active.
- Priority is audible YouTube playback and functional ruby fader immediately; then independent browser PCM and real mixer DSP/meter/MAIN control. Do not defer first sound behind unrelated parity, WIRE, dynamic roster, or qualification work. Direct Android volume fallback is not independent source gain. No fake meters. Preserve mic-independent playback.

## Non-blocking playback transitions
- Requested route is not accepted route. USB return pending, missing permission, unpatched or failed output must not mute or lock healthy browser direct playback. Use actual capture/output readiness to switch controls; request mute before native return publication and restore direct after route loss. Explicit user Silent stays silent. Never force device volume up or invent native PCM. Actual A/V exclusivity during hardware transition needs device verification.
- ACR-1/2 accepted native MAIN graph are preserved. ACR-3: independent source ingress and non-blocking source transitions; ACR-4: Soundcraft Ui-style input/output patches, real AUX/FX sends/returns and DSP parity; ACR-5: one integrated FIELD artifact. No WIRE, unnecessary dynamic graph framework, or unrelated qualification as a prerequisite for usable playback. Independent YouTube PCM remains an explicit acceptance item, not replaced by direct fallback. Required checks remain intact; optional unchanged qualification must not delay unrelated fixes.

## Integrated Android console
- Independent Player and Browser decoder lanes own PCM and SonKu state; share one MAIN render. Browser reserve ID 102, existing identities preserved. Keep generic WebView direct controls working when independent PCM is not supported. Native send/return processing is bounded conventional console FX, not SonKu or convolution on live inputs. AUX output patch selects one stereo endpoint signal, do not imply simultaneous multi-output routing. Preserve no-WIRE scope and existing artwork.
