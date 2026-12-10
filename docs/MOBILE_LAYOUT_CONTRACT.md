# ArSonPlay V1 — mobile hardware reuse candidate

Run: clone the repo and open prototype/index.html in a modern browser. It is an audio-less interactive design reference, not an Android app. No PCM levels are fabricated.

## Layout
Use logical dp viewport widths 360, 393, 412, 873 and 1024; physical pixels are not design units. Original 70px optical meter housing + 27px cap pocket + calibrated ruler remain. Preferred 130dp minimum strip footprint; narrower devices page input channels rather than miniaturize. MAIN pinned. 360dp gives one source plus MAIN; 393/412dp two source strips plus MAIN before insets; landscape gives more channels. All actual sizes need browser and device verification. Compact height removes optional quick controls and transport, keeping fader travel; player separate. 48dp touch targets for buttons and fader hit area independent of artwork. No desktop file or repository edits.

## Provenance
See prototype/asset-provenance.json for exact upstream Git blobs. Fader/meter/keys/artwork styles are copied intact; mobile.css controls shell and responsive layout. Original embedded fader PNGs and MUTE/SOLO sprite are used, additional PFL/PAN source assets retained for later context editor. Full photographic source layer transfer from Figma remains incomplete; shell material is not certified pixel-identical. Do not call the candidate approved or native Android-ready.

## Acceptance pending
- Real screenshots at 360×800, 393×873, 412×915, 873×393 and 1024×600.
- Check tick labels, real hitboxes, master clipping, fader motion, bank/rotation and player view.
- Owner visual approval; editable Figma source asset transfer into separate file.
- Android native audio implementation and field tests independent.
