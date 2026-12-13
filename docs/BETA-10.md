# Beta 10 — Shizuku advanced mode

Status: Implemented, CI. Not validated on device.

## Why
Beta 06–09 on the Galaxy A54 (Android 16): during a Discord call the app's own microphone capture received silence or no frames with every source (MIC, DEFAULT, VOICE_RECOGNITION), even with the accessibility service enabled. Discord's remote voices are call audio that ordinary apps cannot capture.

## How
- Shizuku runs app code with ADB shell identity (uid 2000) after the user starts it via Wireless debugging and approves REK.
- AOSP `packages/Shell/AndroidManifest.xml` grants shell CAPTURE_AUDIO_OUTPUT, RECORD_BACKGROUND_AUDIO and MODIFY_AUDIO_ROUTING. scrcpy notes that shell may capture USAGE_VOICE_COMMUNICATION since Android 14.
- `RekShellService` (AIDL `IRekShell`) writes two 16-bit mono tracks to files the app passes as file descriptors:
  - mic (user's chosen non-privacy-sensitive source, so the call app keeps its microphone);
  - playback loopback (media, game, unknown, voice communication) with ROUTE_FLAG_LOOP_BACK_RENDER so audio keeps playing.
- The app mic keeps running too; REK keeps the mic track with more real audio.

## Setup (user)
1. Install Shizuku from the Play Store.
2. Enable Developer options (tap Build number 7 times).
3. In Shizuku: pair via Wireless debugging, then Start.
4. In REK › Advanced mode (Shizuku): allow REK, enable "Use Shizuku for recordings".
After reboot Shizuku must be started again.

## Test
Discord call, record 1 minute talking while a friend talks. Share the report: look for `Shizuku start`, `Mic audio present: app X% vs Shizuku Y%`, `Using Shizuku mic track` and the "Game + call" meter.
Tell call participants before recording.
