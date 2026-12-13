# Beta 05 — Call mode and new controls

Status legend: **Implemented** = code written. **CI** = compiles and unit tests pass on GitHub Actions. **Device** = confirmed on a real phone. Nothing in this beta is marked Device yet.

## What Android allows (official rules)
Source: https://developer.android.com/media/platform/sharing-audio-input

- A voice call is active when `AudioManager.getMode()` is `MODE_IN_CALL` or `MODE_IN_COMMUNICATION` (Discord and WhatsApp use the latter).
- During a call the call app always receives audio. Another app can capture the microphone **only if it is an accessibility service** (or a pre-installed app with `CAPTURE_AUDIO_OUTPUT`).
- `VOICE_COMMUNICATION` and `CAMCORDER` are privacy-sensitive: an app using them can take the microphone from another app. REK never uses them, so friends keep hearing you normally.
- Remote call audio (`USAGE_VOICE_COMMUNICATION`) cannot be captured by `AudioPlaybackCapture` in ordinary apps. Friends' voices reach the recording only when the app plays them as media/game audio (some in-game voice chats) or when the microphone picks them up from a speaker (not with a wired headset).
- Samsung's built-in recorder is a privileged system app; REK cannot get the same access.
- Glip's public store text asks users to enable accessibility to talk with teammates while recording, which is consistent with the rule above.

## What changed
| Area | Change | Status |
|---|---|---|
| Mic in calls | REK Control accessibility service; mic opened in the same app | Implemented, CI |
| Recovery | Reopen mic after errors / 3 s without frames, backoff, max 8 restarts | Implemented, CI |
| Silencing | AudioRecordingCallback + polling; one rotation MIC → VR → UNPROCESSED during calls | Implemented, CI |
| Sync | Mic and internal tracks padded with silence across gaps (trigger 300 ms, cushion 100 ms) | Implemented, CI, unit tested |
| Gain | Per-sample limiter, ramped makeup gain | Implemented, CI, unit tested |
| MP4 finalization | Block PCM reader | Implemented, CI, unit tested |
| Controls | New overlay (timer, MIC/GAME indicators, pause, mute, stop, minimize, edge snap) | Implemented, CI |
| Settings | Persist between launches | Implemented, CI |

## Device test checklist (Galaxy A54)
1. Enable REK Control (Settings › Accessibility › Installed apps). If greyed out: App info › ⋮ › Allow restricted settings.
2. Without a call: record 30 s with a game; confirm voice, game audio and sync.
3. Discord voice channel, wired headset: record 2 min talking. Share the call diagnostic. Check "System silenced checks" and "Events".
4. Repeat with REK Control disabled to compare.
5. Repeat on WhatsApp.
6. Ask friends whether your voice to them changed.
7. Test the floating controls: drag, minimize, pause, mute, stop, during a game.
