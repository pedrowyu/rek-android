# Changelog

## 0.1.0-beta06 (compiled in CI; not validated on device)
- Call guard: REK releases its microphone when Discord/WhatsApp opens theirs (2.5 s grace) and when the phone enters call mode, then reopens. If the call app is reported silenced while REK captures, REK backs off and, after 3 attempts, stays off until the call ends. Addresses Beta 03 report: Discord stuck connecting and friends unable to hear the user.
- Hotword listeners (e.g. Bixby) and REK's own internal-audio capture are ignored by the guard.
- Save to gallery: automatic (default) or manual button; final MP4 with voice + game goes to Movies/REK.
- Master recording volume in addition to voice and game volumes; levels up to 150% with clipping protection; adjustable during recording.
- Mic sensitivity adjustable live during recording.
- New interface: header, large record button with timer, quick toggles, live meters, collapsible drawers (Call mode, Video, Volumes, Microphone & AI, Saving & controls, Diagnostics), last-recording card.

## 0.1.0-beta05 (compiled in CI; not validated on device)
- Call mode: microphone reopened automatically after errors or missing frames, with backoff.
- When Android silences the mic during a call, REK tries the other safe sources (MIC, VOICE_RECOGNITION, UNPROCESSED) once. VOICE_COMMUNICATION and CAMCORDER are never used, so the call app keeps its microphone.
- AudioRecord marked non-privacy-sensitive and monitored with AudioRecordingCallback.
- Mic and internal-audio tracks padded with silence across stalls so they stay in sync with the video.
- Smooth per-sample limiter replaces frame-level gain steps (less distortion at high gain).
- MP4 finalization reads PCM in 64K-sample blocks instead of two syscalls per sample.
- New floating controls: timer, mic and game-audio indicators, pause, recording-only mute, stop, minimize to bubble, remembered position with edge snap. Hosted as an accessibility overlay when REK Control is enabled.
- Notification shows a running chronometer.
- Call-mode card in the main screen; settings persist between launches.
- Diagnostic report lists source switches, restarts, padding and accessibility state.

## 0.1.0-beta04
- AMOLED contrast fix (Material3 Surface + explicit colors).

## 0.1.0-alpha06 (unvalidated)
- Fix Material3 opt-in; add call diagnostics, video settings, independent mixer, and gradient header.
- Accessibility research documented; no remote call capture guarantee.

## 0.1.0-alpha02
- Single-session screen capture, permitted playback and microphone mux.

## 0.1.0-alpha01
- Import Poise and microphone DSP.
