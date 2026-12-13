# Beta 06 — Call guard, gallery and new interface

Status: **Implemented** and **CI** (compiles, unit tests pass). Not yet validated on the Galaxy A54.

## User report (Beta 03, Galaxy A54)
With REK capturing the microphone, joining a Discord voice channel left Discord stuck connecting; friends could not hear the user and the recording had no voice.

## Hypothesis and fix
REK's AudioRecord was open before Discord opened its own (VOICE_COMMUNICATION) input. On some devices the second input fails or is reconfigured. Beta 06 adds `CallGuard`:
- Watches `AudioManager.getActiveRecordingConfigurations()` (other apps appear anonymized, which is enough).
- When a new user capture appears or the mode becomes IN_COMMUNICATION/IN_CALL, REK closes its mic and reopens after 2.5 s.
- If another capture is reported silenced while REK captures, REK closes for 10 s; after 3 times it stays off until the call app stops.
- The recording timeline is padded so video stays in sync.
Whether this fixes the Discord stall must be confirmed on the device.

## Test
1. REK Control on. Start REK, then join Discord. Does Discord connect? Do friends hear you? Is your voice in the video?
2. Same, but join Discord first, then start REK.
3. Repeat 1–2 with REK Control off.
4. Share the call report (Diagnostics drawer) for each run: look for "guard:" lines.
