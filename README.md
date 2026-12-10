# ArSonPlay — Android live digital mixer

Design work only; audio engine and Android APK are not implemented yet.

## Visual source of truth
- ArSonMix PC source: https://github.com/masarray/arsonmix/tree/f52434f8ac2f28b8e7f75eb272baad1631ae0024
- Original Figma mixer deck: https://www.figma.com/design/fI4OYD8s0Tj91TmIZKQpcW?node-id=11-2
- Isolated Android Figma destination: https://www.figma.com/design/1KfF1I2yDrN9oPJN8DBCZN (native editable asset transfer pending).
- V0 mobile mock rejected. Do not use it as implementation baseline.

## Design contract
Reuse original hardware artwork byte-for-byte and original meter/fader visual rules; adapt layout, not artwork. No newly drawn replacement caps, controls, or fake meters. Phone widths are logical dp, not physical pixels. Review at 360×800, 393×873, 412×915 and 873×393; use actual insets, font scaling, and multi-window width. Keep MAIN reachable, use horizontal channel banking, contextual FX, separate player workspace with optional split. Minimum 48dp interactive targets without inflating visible hardware. No fake PCM level on player-controlled sources. No Android audio implementation or device testing claimed.

References: [Android window classes](https://developer.android.com/develop/adaptive-apps/guides/use-window-size-classes), [touch targets](https://support.google.com/accessibility/android/answer/7101858), [Mixing Station](https://mixingstation.app/docs/custom-layouts/), [Audio Evolution mixer](https://www.audio-evolution.com/manual/android/html/TheMixerScreens.html).
