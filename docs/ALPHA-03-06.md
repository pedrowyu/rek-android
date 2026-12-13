# Alpha 03–06 — consolidated implementation

- Stability: opt-in for Material3 experimental FilterChip API (the exact Alpha 02 Kotlin error). Nonblocking microphone reads to avoid indefinite stop on a muted input.
- Call diagnostics: report audio mode, routing, client silencing and permitted playback levels. Compare MIC, UNPROCESSED and VOICE_RECOGNITION. Default filter Off for baseline. This does not capture remote voice by itself.
- Gaming: choose 480p/720p/1080p/1440p by short edge while preserving aspect ratio (1440p may upscale; does not create source detail), 24/30/60 FPS, 2–24 Mbps, H264. These are requested settings, not measured device capabilities; unsupported combinations can fail. Independent mix controls for voice and permitted game/media playback; no playback rerouting or global volume modification.
- Identity: AMOLED black with blue-to-cyan header, provisional rabbit icon, bilingual interface. Final approved artwork and design polish remain pending.
- Accessibility research: official Android sharing-input rules describe possible sharing for actual accessibility services. This is not unrestricted call audio access. No accessibility service added as a workaround; no restricted permissions or call interception. A real user-facing accessibility feature must have its own justification and consent. Remote audio and concurrent microphone capture are unverified.
- Test 20–30 seconds at 1080p/30/8 Mbps, Off, gain +12 dB, AGC on, microphone MIC. Repeat outside and during Discord and WhatsApp calls with consent. Report system silence, audio mode, route and playback level. Repeat with AI on. Then test 60 FPS and larger resolutions. Keep orientation fixed.
- Known limitations: approximate synchronization, mono mix, 10-minute test limit, no pause/replay, no measured real device performance, no guarantee of remote audio or successful codec combinations.

Official docs: https://developer.android.com/media/platform/sharing-audio-input
https://developer.android.com/media/grow/media-projection

Resolution combinations are checked against advertised H.264 encoder size, frame rate and bitrate support. An unsupported combination produces an explicit error rather than silently lowering quality. Actual recording performance still needs device testing.
