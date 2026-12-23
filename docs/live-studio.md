# REK Live Studio — first beta

This branch adds a separate screen broadcast foreground service using [RootEncoder 2.4.5](https://github.com/pedroSG94/RootEncoder/tree/2.4.5), Apache-2.0, pinned for the project's Kotlin 1.9 / Android 34 build. Credentials are entered each session, not persisted; callback reasons and URLs are not displayed. RTMPS validates both the platform trust chain and DNS SAN. Plain RTMP warns before starting. The user grants MediaProjection and audio permissions, explicitly confirms the destination, and may stop via the notification or Studio.

Initial pipeline: H.264/AAC 30 FPS, screen + either microphone or Android-authorized internal playback; optional local MP4 from the same stream. It is separate from the existing advanced recorder; no simultaneous separate recorder, call splitting, AI, multitrack, camera, overlays, or transitions in this beta. Local stream recordings are app gallery files, not multitrack masters. Orientation changes and long sessions still require device validation. Do not broadcast confidential information; obtain permission to capture other people's audio.

Test with a private/test RTMP server or unlisted platform broadcast, verify video, audio, stop notification, invalid keys and revoked screen permission, TLS host mismatch, and local playback. Confirm actual server playback, not only a connected status. No external endpoint has been tested yet.

## Platform presets and real audio control

YouTube (720p30 / 8 Mbps), Twitch (720p30 / 3 Mbps), and Kick (720p30 / 4 Mbps) start from published encoder/mobile guidance; Facebook, TikTok and Instagram have provisional conservative settings, not certified integrations. Each still requires the user's dashboard URL/key. For TikTok and Instagram, vertical capture is advised where appropriate; no automatic rotation/composition yet. Sources: https://support.google.com/youtube/answer/2853702 ; https://help.twitch.tv/s/article/broadcasting-guidelines ; https://help.kick.com/en/articles/15159752-settings-and-stream-quality-on-the-kick-go-live-app . No platform login or claim of official partnership.

Single active source now has real PCM gain/mute and post-fader peak; the mixed result is sent to the encoder and optional MP4. This is not the separate-channel REK recorder mixer yet. Audio source sample synchronization, AI and Shizuku call splitting require a shared audio engine.

## Dual-source audio beta

Microphone-only, internal-only and microphone + Android-permitted media feed the same encoded master. Independent gain, mute, post-fader peak and master clipping. Reuses MicCapture, DF3/GTCRN, PrecisionNoiseGate and MicGain, output 48-kHz AAC. GTCRN dual capture uses native 16-kHz input and the existing Upsampler; mic-only uses preliminary averaging decimation. A bounded 200-ms FIFO drops stale voice and pads underruns; not yet timestamp-locked. Android may silence concurrent mic capture; reported where detectable. Shizuku call capture, dynamic live voice balance, isolated local tracks and scenes remain separate work. Test actual audio/video sync, device compatibility and platform playback before release.

## Shizuku three-channel beta

An explicit per-live opt-in enables call capture on Android 14+ when Shizuku is ready and the existing shell service confirms voice communication playback. The advanced path uses one MediaProjection with RootEncoder GenericStream and a custom PCM source; it does not open a competing Android playback AudioRecord. The shell result determines split versus combined internal audio. Real split exposes independent voice, game and call gain/mute/peaks plus master; fallback labels game/media/call combined. If communication capture is unavailable, fail visibly rather than claim call audio. Voice DSP is reused; advanced shell PCM is mono and encoded as stereo dual-mono, with provisional bounded buffering, not timestamp-locked. Setup and cleanup are serialized off main; no recorder may start during teardown. Consent is required for participants' audio. Validate on the user's Android device with a private/unlisted stream, including call routing, mute, disconnect, failure and return to recording. Independent local tracks remain pending.

## Scenes beta (OpenGL)

Five scene presets: plain gameplay, gameplay with a customizable title/subtitle lower or upper third and optional frame, Starting, Intermission and Ending. Scene artwork is rendered as an ARGB bitmap, with a capped texture size preserving orientation, and applied through one coalescing GL image filter on both live paths. Opaque slates replace the underlying picture, while the audio continues unchanged. No mandatory watermark. Scene settings persist locally and the editor previews the actual artwork, not screen content. The session starts in plain gameplay; switch explicitly while live. A GL-upload acknowledgment is not remote playback confirmation, and neither a slate nor a scene switch is a privacy shield. Test both capture paths, portrait/landscape, alpha compositing, static screens, rapid switches, CPU/GPU performance and local recording on-device. Facecam, external image assets, animated transitions and arbitrary layer editing are subsequent work.

## Extended Studio roadmap

See [Companion & Remote Camera](REK-COMPANION.md) for flexible multi-device camera, program monitor, chat and remote controls, as well as the extended sources/transition roadmap. Design only; not yet implemented.

## Scene transitions beta

Cut, Fade, Swipe (horizontal wipe), and Fade to Black use a two-texture GPU compositor instead of repeated bitmap uploads. Each destination scene stores the selected transition and duration (200–1500 ms for animations). The filter blends the prior and next artwork with the same live gameplay frame, respects premultiplied transparency and acknowledges GL completion; the stream and local MP4 share the compositor. Static-screen render cadence is temporarily increased during transitions and restored afterward. Custom stinger clips, actual remote player latency, GL shader/alpha/orientation verification and on-device performance remain pending.

## Custom artwork beta

Each editable scene can import one static PNG, JPEG or WebP image through Android's content picker before broadcasting. The importer limits source size to 16 MiB and decoded pixel count to 40 million, preserves transparency, scales to a 960-pixel maximum side and stores an atomic PNG in private no-backup storage. Importing replaces the previous artwork for that scene. Horizontal/vertical position, aspect-preserving size, visibility and opacity are saved per scene; artwork sits below the built-in frame/title. Preview and encoded composition use the same renderer. Import is disabled while live to reduce exposure of private picker content; previously imported assets can be edited/applied live. No external URLs or dynamic sources in this beta. Test PNG alpha, portrait and landscape, replacement, invalid files, GL output and storage cleanup on-device.
