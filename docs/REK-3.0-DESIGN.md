# REK 3.0 — Studio identity

Approved direction: black and red, replacing the original blue branding. The mark combines a screen frame, a play triangle, and a red recording indicator. The Android adaptive foreground and in-app mark use the same geometry. Neutral surfaces: #000000, #101012, #19191D; accent #FF4B55, primary actions #B81F32 to #D32D40; text #F7F5F5. Green and amber remain functional meter/status colors. The REK Studio title, capture card, settings grouping, and floating mixer follow the shared palette. No change to recording or audio processing behavior. Streaming and scene editing are not yet implemented.

## Workspace redesign

Four bottom destinations: capture, Studio, gallery and settings. Diagnostics remains accessible from settings. The Studio tab uses the actual existing mixer and voice controls; no simulated meters or pretend streaming controls. Capture has a fixed brand/status header, larger elapsed time and shortcuts. Gallery offers actual storage totals and device/app filters. The app icon remains the symbol alone. Streaming requires a separate implementation and device validation.

## Four-tab navigation and independent audio
- Home: recording and broadcast shortcuts, recording result and gallery. Recording: capture, sources, video, call, mic, volumes and saving. Live: destination, quality, separate audio and production tools. Options: updates and diagnostics.
- Live audio and safe video/source defaults use live-prefixed settings; recording settings are untouched. Stream credentials are in-memory only.
- Basic and Advanced follow relative Android volume indices (capped at unity, zero/mute silences). Mixer is independent; Advanced multiplies phone gain by saved mixer gain. Basic disables mixer sliders and retains the saved base gains. Real split call follows call volume; combined audio follows media. The pre-fader isolated tracks retain raw audio except explicit channel/master mutes.
- Solo/Call uses the same pinned input request in Shizuku and mixed normal live routes; Android can reject it and voice-only encoder route cannot pin. Real-time ducking/recording post-production auto-balance are not parity claims. Device/route tests are required in addition to CI.
