# REK Live Studio — first beta

This branch adds a separate screen broadcast foreground service using [RootEncoder 2.4.5](https://github.com/pedroSG94/RootEncoder/tree/2.4.5), Apache-2.0, pinned for the project's Kotlin 1.9 / Android 34 build. Credentials are entered each session, not persisted; callback reasons and URLs are not displayed. RTMPS validates both the platform trust chain and DNS SAN. Plain RTMP warns before starting. The user grants MediaProjection and audio permissions, explicitly confirms the destination, and may stop via the notification or Studio.

Initial pipeline: H.264/AAC 30 FPS, screen + either microphone or Android-authorized internal playback; optional local MP4 from the same stream. It is separate from the existing advanced recorder; no simultaneous separate recorder, call splitting, AI, multitrack, camera, overlays, or transitions in this beta. Local stream recordings are app gallery files, not multitrack masters. Orientation changes and long sessions still require device validation. Do not broadcast confidential information; obtain permission to capture other people's audio.

Test with a private/test RTMP server or unlisted platform broadcast, verify video, audio, stop notification, invalid keys and revoked screen permission, TLS host mismatch, and local playback. Confirm actual server playback, not only a connected status. No external endpoint has been tested yet.

## Platform presets and real audio control

YouTube (720p30 / 8 Mbps), Twitch (720p30 / 3 Mbps), and Kick (720p30 / 4 Mbps) start from published encoder/mobile guidance; Facebook, TikTok and Instagram have provisional conservative settings, not certified integrations. Each still requires the user's dashboard URL/key. For TikTok and Instagram, vertical capture is advised where appropriate; no automatic rotation/composition yet. Sources: https://support.google.com/youtube/answer/2853702 ; https://help.twitch.tv/s/article/broadcasting-guidelines ; https://help.kick.com/en/articles/15159752-settings-and-stream-quality-on-the-kick-go-live-app . No platform login or claim of official partnership.

Single active source now has real PCM gain/mute and post-fader peak; the mixed result is sent to the encoder and optional MP4. This is not the separate-channel REK recorder mixer yet. Audio source sample synchronization, AI and Shizuku call splitting require a shared audio engine.

## Dual-source audio beta

Microphone-only, internal-only and microphone + Android-permitted media feed the same encoded master. Independent gain, mute, post-fader peak and master clipping. Reuses MicCapture, DF3/GTCRN, PrecisionNoiseGate and MicGain, output 48-kHz AAC. GTCRN dual capture uses native 16-kHz input and the existing Upsampler; mic-only uses preliminary averaging decimation. A bounded 200-ms FIFO drops stale voice and pads underruns; not yet timestamp-locked. Android may silence concurrent mic capture; reported where detectable. Shizuku call capture, dynamic live voice balance, isolated local tracks and scenes remain separate work. Test actual audio/video sync, device compatibility and platform playback before release.
