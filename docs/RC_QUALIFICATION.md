# ArSonPlay 0.24 RC qualification

Use the FIELD artifact from the Android workflow. Its application ID is `com.arsonplay.mixer.rc`, so it installs alongside the previous ArSonPlay app and starts with its own session. The artifact includes source commit, APK SHA-256, and signing certificate details. Use the session import/export controls to back up and move sessions from builds with schema 5 or later. FIELD 0.23 did not expose session export in the app.

## Signing

The Android workflow can sign exact `main` artifacts from a manual dispatch with `stable_rc_signing`. Configure repository secrets `ARSONPLAY_RC_KEYSTORE_B64`, `ARSONPLAY_RC_STORE_PASSWORD`, and `ARSONPLAY_RC_KEY_PASSWORD`. Set repository variables `ARSONPLAY_RC_KEY_ALIAS` and `ARSONPLAY_RC_CERT_SHA256` to the alias and verified SHA-256 fingerprint of the dedicated RC certificate. Keep the keystore and password outside Git. The job validates the certificate before artifact upload. Default FIELD debug artifacts use ephemeral signing. Install two versions signed by the pinned certificate and confirm the current mix and a saved snapshot survive the upgrade.

## RC6 audio profiling

In Smart I/O, start **Profile Audio** after the route becomes active. Run a 30-minute mix with the intended mic, media, FX and RTA in use. Stop profiling and use **Copy Diagnostics**. Record the actual input and output, output buffer, xrun delta and sampled callback p99. The route apply time includes worker and UI handoff and is distinct from audible dropout. Measure the dropout and round-trip latency externally by recording a wired or USB loopback. Repeat for each device, route, and USB reconnect. Assign an existing AUX mix to USB 3/4 for Monitor Mix and verify that changing Me/Band leaves MAIN 1/2 unchanged.

## Offline Browser audio check

Open **Player → Browser menu → Browser audio check**. Use the **Browser PCM → mixer** audio source and start with a low listening level. Press **Play stereo test** and watch Browser and MAIN meters as the bundled signal cycles left, right, then stereo. Lower the Browser fader, restore it, and mute MAIN. On the MAIN output patch, each control must silence the tone. Verify that a failed or unsupported Browser source stays silent and that the mic or local file remains independently usable. Use **Smart I/O → Copy Diagnostics** to capture the active route and Browser status without including site URLs. Stop the test or press Browser Back to return to the previous page.

This checks the installed WebView version and actual mixer route without network, account, or microphone permission. Qualify public streaming pages separately.

## FX parameter entry

Open **FX → FX EDIT**, then tap a value below a knob. Enter 2.00 s for Reverb Decay and 38% for Delay Feedback (type the number only). Verify the knob, readout, and audible effect reflect the edit. Attempt an out-of-range value, then cancel. The current effect setting should remain as it was. Save a session, relaunch, and confirm that the edited values return.

## Physical acceptance

| Test | Pass evidence |
|---|---|
| Player ownership | Play with mic permission denied and output patch on MAIN. YouTube and MAIN meters move. MAIN mute silences the phone, including any parallel dry playback. Unmute restores audio. Verify seek and transitions between ad/content and between tracks. |
| Channel tone and FX | In a file and mic mix, listen to HPF/LPF, PEQ, de-esser, COMP, and FX return. Reset and bypass restore the expected dry response. Check each source fader and at least one AUX PRE/POST transition. |
| SonKu | On compatible decoded FILE or permitted direct audio, compare on/off with headphones. Keep mic gain and routing unchanged. |
| 4-channel USB | Use a device advertising at least four outputs. Verify signal physically at MAIN 1/2 and AUX or PFL 3/4. PFL must remain audible with the channel fader down without changing MAIN. Confirm stereo fallback keeps MAIN after losing the USB route. |
| MAIN level | Validate the limiter with signal and a true-peak meter. Sample mode adds no limiter delay. True Peak mode uses a 4× detector and 32 samples of delay. Record measured results for the connected route. |
| Recovery and repeatability | Wired loopback, input and output changes, USB reconnect, TWS playback recovery, and a 30-minute session with the device matrix in the PRD. Capture app diagnostics from I/O without media URLs. |

Track physical evidence in [issue #17](https://github.com/masarray/arsonplay/issues/17). Treat Android emulator tests as signal-path evidence. Physical sound, USB pair ordering, latency, and public YouTube distribution remain separate acceptance items.
