# Changelog

## 4.0
- Smart Mic automatic Solo/Call, with optional REK Control microphone + Shizuku playback hybrid mode.
- Recording orientation: Auto (native clips), Portrait, Landscape.
- Persistent recording diagnostic history.
- Existing microphone processing and volume controls preserved.

## 2.0
- Volume modes Básico/Mix/Avançado: recording follows the phone media and call
  volumes, the REK mixer, or both. Proportional curve, zero silences the game.
- Precise noise gate (spectral + broadband expander, Leve/Padrão/Forte),
  DeepFilter/GTCRN strength 0-100%, silence decay, voice monitoring.
- Anti-duplication: speaker bleed cancelled against the internal track,
  stronger above 80% media volume; post-MossFormer2 silence gate.
- MossFormer2 post cleanup much faster (DSP rewrite, parallel lanes, silence
  and stationary-noise skip, time estimate in the UI).
- Mic priority Solo/Call and mic source dropdown with full names; cleaner,
  minimalist Microfone e IA settings.


## 1.1.0-beta6 (test)
- Precision noise gate (new, Ajustes > Microfone e IA > Gate de ruído preciso:
  Desligado/Leve/Padrão/Forte, default Padrão, changeable live): two calibrated
  layers after the live model / MossFormer2 and before gain/AGC, also when the AI
  model is Off. (1) Spectral expander: per-frequency noise floor by minimum
  statistics over ~1.3 s, Wiener-style per-bin gain, stronger suppression above
  6 kHz in pauses; voice bins pass untouched. (2) Broadband expander with
  adaptive threshold above the tracked room floor, 250 ms hang, smooth slope.
  Speech presence from voice-band bin SNRs, so hiss alone does not open it and
  quiet speech still does. Unit tests: pause hiss -12 dB or more (Forte), voice
  level within 1.5 dB, quiet speech preserved.
- DTLN evaluated as a third live model: MIT, <1M params, ONNX/TFLite, 16 kHz,
  32 ms window/8 ms hop. Feasible on the A54 via the existing ONNX Runtime, but
  it needs its own stateful two-stage integration and device validation, so it
  was not stacked into this beta; the gate fixes the pause-hiss cause directly.

## 1.1.0-beta5 (test)
- Anti-duplication: speaker bleed in the voice track is cancelled offline against the
  recorded internal/call reference (two-pass NLMS adaptive filter + residual duck in
  bleed-only stretches), in the final mix, the MossFormer2 cleanup and its preview.
  Two passes mean the first second is already clean; headphones (no correlation)
  leave the voice untouched. Diagnostic/detail line reports delay/correlation/dB.
- Anti-hiss: MossFormer2 output now goes through the silence gate (-28 dB floor)
  before gain/AGC, which previously lifted residual hiss in every pause; live
  DeepFilter/GTCRN gate floor deepened -20 -> -24 dB.
- Live-model research: NVIDIA Broadcast is proprietary/RTX-only and Krisp is a paid
  SDK; open real-time options (DeepFilterNet3 48 kHz, GTCRN, DTLN 16 kHz MIT,
  RNNoise BSD) do not beat the current DF3/GTCRN live + MossFormer2 post pairing on
  the A54, so no new model was stacked in.

## 1.1.0-beta4 (test)
- Volume follow curve proportional to volume index (Samsung dB curve was compressed:
  50/100/150 sounded identical, only zero changed).
- Denoise regression fix: residual dry blend back to 0, fixed gate thresholds/floor
  (beta1), room-echo AEC default OFF (it broke DeepFilter/GTCRN on the A54).
- MossFormer2 post faster: XNNPACK EP when available, 6 intra-op threads, 3.5 s hop
  (0.5 s crossfade). Live MossFormer2 not viable: 4 s window + inference latency/CPU
  on A54 would delay/desync the recording; post cleanup is the right place.

## 1.1.0-beta3 (test)
- Fix beta2 denoise regression: dry blend 12% -> 4%, adaptive gate floor rises 10x
  slower and caps lower (it was gating quiet speech out), Android NoiseSuppressor
  removed (AEC only; NS fought DeepFilter/GTCRN).
- Fix duplicated/clipping game audio at high media volume: media/call follow gain
  capped at 1.0 (never amplifies past the reference) and effective game/call mix
  gain capped at 1.0 in the final mix.

## 1.1.0-beta2 (test, not validated on device)
- Volume control modes in Volumes: Basic (phone media = game, call volume = split
  call friends, mixer hidden/disabled), Mix (mixer only), Advanced (media + call +
  mixer together). Call-volume automation is timestamped and preserved in sidecar,
  final mix and MossFormer2 remix/preview, like media volume.
- Silence gate: adaptive room-noise floor, stronger -26 dB pause floor; DeepFilter/
  GTCRN dry blend 12% to reduce robotic voice. MossFormer2 silent windows now -26 dB.
- Room echo reduction toggle (default on): Android AcousticEchoCanceler +
  NoiseSuppressor on REK's own mic session (not on RAW/UNPROCESSED source).

## 1.1.0-beta1 (test, not validated on device)
- "Follow phone media volume" option in Volumes: lowering the phone media volume now
  lowers the game in the recording too (zero silences it in that stretch), relative to
  the volume at recording start, with timestamped automation preserved in the final mix,
  the tracks sidecar and the MossFormer2 remix/preview. Split call is never followed;
  combined game+call follows together, as the UI warns. Live mixer bars show the
  effective game level.
- Silence gate after DeepFilter/GTCRN: pauses fade down 20 dB after a 350 ms hang and
  the AGC freezes on residual noise instead of lifting it. GTCRN bypass VAD aligned to
  -50 dBFS so quiet speech is cleaned, not bypassed.
- MossFormer2 cleanup skips near-silent windows (peak/RMS thresholds, -20 dB instead of
  inference) and reports windows/skipped/model/DSP/total time after cleanup.

## 1.0.0
- First stable release, graduating the Beta 22 feature set validated on the Galaxy A54:
  screen + internal audio + microphone on separate tracks, game/call/voice separation
  with Shizuku (honest combined fallback), OBS-style live mixer with per-stretch mute,
  draggable side-strip floating panel with invisible mode and notification controls,
  MossFormer2 noise cleanup on the voice track only with A/B preview, live DeepFilterNet3/
  GTCRN voice AI, automatic voice/call balance and a built-in gallery.
- Fix: the bottom-bar "Diagnóstico" label could overlap its icon on narrow phones /
  large font scales; icon and one-line label now keep separate rows. Diagnostic rows
  also gained spacing and top alignment so long values never crowd their labels.
- Visible beta wording removed from the app (call diagnostic report header, old-recording
  cleanup notice).

## 0.1.0-beta22 (not validated on device)
- OBS-style live audio mixer while recording: one channel per real track — "My voice" and
  "Game + call (friends)" / "Internal audio (game)" — each with a live VU bar
  (green/yellow/red), held peak marker, clip lamp that stays lit for 3 s after an overload,
  volume slider and mute. Levels are post-fader (after the slider), like OBS.
- Game and call are one internal track in every capture mode today (Android playback capture
  and the Shizuku loopback both deliver them already mixed), so the mixer shows two honest
  channels instead of a fake separate call channel.
- The mixer lives on the Record tab during recording and inside the floating panel (≡ button:
  VU bar, -/+ and mute per channel), without changing the invisible-panel mode.
- Moving the voice slider during a recording turns automatic voice/call balance off for that
  recording (manual adjustment wins); the game/call slider and mutes apply to the final video
  and are written to the Beta 21 tracks sidecar, so MossFormer2 cleanup remixes the same way.
- Peaks are true sample peaks of each track, measured live (app mic, Shizuku mic, playback
  capture and Shizuku loopback); unit tests cover meter zones, clipping, peak hold and mute.

- Follow-up after Pedro's device test (2026-12-16): mixer bars no longer feel stuck —
  per-track peaks are published every ~50 ms (20 Hz) and the app animates the bars per
  frame (~60 fps) with OBS-style ballistics (instant attack, 30 dB/s fall); the floating
  panel updates its bars every 50 ms while the mixer is open and visible.
- Game and call separation attempt (Shizuku, Android 14+): one AudioPolicy with two
  loopback mixes of disjoint usages (call = VOICE_COMMUNICATION only, game =
  MEDIA/GAME/UNKNOWN) gives three real tracks and three mixer channels with independent
  slider/mute; ducking lowers only the game, automatic balance compares voice vs call,
  and the tracks sidecar keeps the call track so MossFormer2 cleanup remixes the same.
  Any failure falls back automatically to the combined "Game + call" channel with the
  reason in diagnostics. Not device-confirmed yet: silent-but-initialized sink, channel
  leakage, doubled playback and call/game sync need the A54 test.
- Mute fix after Pedro's A54 test (2026-12-16, "o mute não tá pegando"): game/call mute
  was only read once at finalize time, so muting mid-recording and unmuting before
  stopping left the whole track audible in the MP4. Every mute toggle (voice, call, game,
  combined fallback; app and floating panel) is now timestamped on the recording timeline
  and the final mix silences exactly the muted stretches, restoring the slider level on
  unmute. The stretches are saved in the tracks sidecar, so the MossFormer2 cleanup remix
  and its A/B preview silence the same parts. Muting still only affects the recording:
  the user keeps hearing game/call and friends keep hearing the user. Unit tests cover
  the tracker, gain, sidecar encoding and the sample gate.

- Panel fix after Pedro's A54 test (2026-12-17; mixers OK, panel buggy): dragging the
  side strip to the left edge crashed the app — snap/tap reordered the overlay children
  synchronously inside the grip's own touch handler, detaching the touched view
  mid-gesture. Snap/tap now run after touch dispatch, and child reordering is skipped
  when the order already matches. The strip is visibly smaller (52 dp wide, 34 dp
  buttons; mixer card narrowed too) and Invisible now sits right under REC/timer
  (REC, Invisible, Pause, Voice, Mixer, Stop). The recording notification now carries
  Parar / Pausar (Continuar) / Abrir painel (Fechar painel): opening restores the strip
  visible even if it was minimized/invisible/closed, closing hides the whole overlay
  without touching the recording; the voice-mute notification action gave up its slot
  (Android shows at most 3 actions; voice mute stays on the panel/mixer).

- Side-strip floating panel (preview C, chosen by Pedro from previews A/B/C on
  2026-12-16): narrow vertical strip docked to the left or right edge — REC + timer,
  pause/resume, quick voice mute, Mixer, Invisible, Stop — with the mixer card opening
  beside the strip on the inner side (three channels when split, two in the combined
  fallback; fluid bars, -/+, % and per-channel mute with timestamped mute automation).
  Dragging the REC/timer grip switches sides and repositions vertically to stay clear
  of game action buttons; side and position persist and the strip is clamped back on
  screen on rotation (portrait/landscape). Tapping the grip minimizes to the bubble;
  the Beta 19 invisible mode is unchanged and nothing of the panel appears in the
  recording. Unit tests cover side choice, edge docking and vertical clamping.

## 0.1.0-beta21 (not validated on device)
- "Limpar ruído (IA)" in the gallery player: MossFormer2_SE_48K offline cleanup of the microphone
  track only, with a 15 s before/after preview, background job with progress and cancel, and a new
  REK_<date>_limpo.mp4 copy in Movies/REK. The original recording is never modified and internal
  game/call audio is remixed untouched. See docs/BETA-21.md.
- The model is an optional 94 MB in-app download (Settings › Microphone & AI), pinned and
  SHA-256-verified, deletable; nothing is uploaded. ONNX Runtime Android added; APK grows by the
  runtime only, not the model.
- New recordings keep a tracks sidecar (offsets + mix settings) so cleanup remixes match the
  original; older recordings are matched by track file names with default volumes, stated in UI.
- Beta 20 was validated by the user on the Galaxy A54 on 2026-12-15.

## 0.1.0-beta20 (compiled in CI; screens reviewed as CI renders; not validated on device)
- Faster saving: the AAC encoder loop waited 10 ms per pass and drained one output frame at a time, so audio encoding ran at about 2x real time (a 1-hour recording could take ~30 min). It now drains all ready output and never blocks long on input.
- The final MP4 is written straight into the gallery (Movies/REK) instead of being written in the app and copied again.
- Voice and call levels for automatic balance are measured live; no extra pass over the audio files when saving.
- Saving shows a percentage and progress bar; the report states how long saving took.
- New Gallery tab: REK recordings (gallery and app-only) with thumbnail, duration, date and size; built-in player with share, open-in and delete.

## 0.1.0-beta19 (compiled in CI; not validated on device)
- Floating panel invisible mode: new "◌" button makes it fully transparent (also absent from the recording). A tap where it sits reveals it for 4 s; a second tap opens the panel; dragging reveals it too.
- Settings › Saving & panel › "Start invisible".
- Test APKs are now signed with a fixed REK test key, so future betas install over the previous one (one last uninstall needed when moving from older betas).

## 0.1.0-beta18 (compiled in CI; screens reviewed as CI renders; not validated on device)
- New layout with three tabs: Record (timer, record button, what-to-record grid, call readiness card, last recording), Settings (Calls, Video, Volumes, Voice & AI, Saving & panel), Diagnostics (audio state, report, version).
- Shizuku and REK Control merged into one "Calls" section with short, current texts (old texts said call audio could not be captured).
- Record button: solid stop square with a breathing red halo instead of fading the whole button; header status pill (Ready / REC / Paused / Saving).
- Badges no longer wrap; drawer titles stay on one line.
- CI renders the screens (Robolectric + Roborazzi) as the "rek-screens" artifact for design review.

## 0.1.0-beta17 (compiled in CI; not validated on device)
- Automatic voice/call balance: at mix time REK measures the active level of the voice and of the game/call track and sets the voice 2 dB above the call (-6 to +12 dB). On by default; manual sliders still apply on top.
- 10-minute limit removed: safety cap of 3 hours; recording stops cleanly when free storage drops below 500 MB.
- Shizuku voice is denoised and levelled live in the pull thread (like the app mic), so long recordings finalize fast; the end-of-recording stitch remains as fallback.
- Live meter and report show the Shizuku mic levels.
- Definitive logo: original geometric rabbit whose head is a record button, brand gradient; adaptive launcher icon.

## 0.1.0-beta16 (compiled in CI; validated by the user on Galaxy A54, Android 16, Discord call, Shizuku mode)
- Beta 15 tracks (voice_merged / treated): the cuts are already in the raw voice, as exact-silence runs of 100–600 ms during the call, so the AI is not the cause.
- Likely cause: during calls Android only lets the latest non-call capture through. REK's own app mic kept reopening (source rotation, call guard) and took that slot from the Shizuku mic.
- When the Shizuku mic starts successfully, the app mic is no longer opened; Shizuku is the only voice capture.
- Device result (user report, 70 s Discord call): Shizuku mic audio present 97%, call audio captured with voice-communication loopback, no stitching needed; user confirmed clean voice and call audio.

## 0.1.0-beta15 (compiled in CI; not validated on device)
- Beta 14 test: call audio captured cleanly through Shizuku and voice cuts are gone, but the voice sounded robotic during calls only.
- Likely cause: the Beta 13 stitch switched between the Shizuku and app captures every 10 ms without alignment while Android kept silencing one of them, mixing two copies a few ms apart at different levels.
- Stitching now aligns the app capture to the Shizuku capture (envelope cross-correlation, ±150 ms), matches its level and crossfades every switch (2.5 ms).
- Report shows the share of voice filled from the app capture, number of switches, measured lag and level.

## 0.1.0-beta14 (compiled in CI; not validated on device)
- Beta 13 test report: no Shizuku events at all and accessibility disabled; the app mic got 0% audio for the whole call. Shizuku had most likely stopped (it stops on every reboot), and REK recorded without it silently.
- Main screen warns when Shizuku is enabled in REK but not running or not authorized, with Open Shizuku / Check buttons.
- Report always states Shizuku wanted/status/used.

## 0.1.0-beta13 (compiled in CI; not validated on device)
- Beta 12 test: voice louder, but with cuts (exact-zero gaps of 20 ms–2 s during the call), and no call audio. The call loopback now failed with "startRecording() called on an uninitialized AudioRecord": the policy sink was attributed to REK's package.
- Shell environment now always sets ActivityThread app info/context to the shell package (as scrcpy does). If the policy sink is still uninitialized, REK builds the REMOTE_SUBMIX record itself with the shell context.
- Voice track: Shizuku and app captures are stitched per 10 ms block (Shizuku first; app fills silenced blocks), then denoised and levelled.

## 0.1.0-beta12 (compiled in CI; not validated on device)
- Beta 11 test (A54, Discord call, Shizuku): the shell microphone worked during the call — first time the user's voice is recorded in a call. The call loopback failed ("null cannot be cast to AudioRecord"): start() ran on a Binder thread, so AudioPolicy checked the REK app's permissions instead of the shell's. Shell calls now clear the calling identity.
- Voice priority (ducking), recording only: while the user talks the game/call track drops by a configurable amount (default 6 dB).
- AGC target raised from -20 to -16 dBFS.
- Mixer: "Game and call (friends)" label; voice priority slider; longer Shizuku error text.

## 0.1.0-beta11 (compiled in CI; not validated on device)
- Beta 10 test: Shizuku connected but both shell captures failed to start ("Shizuku: failed"). Likely cause: the app passed file descriptors of files in its private storage to the shell process, which SELinux may refuse.
- Shell audio now stays in memory in the shell process and the app drains it over Binder every 20 ms into WAV files; no file descriptors cross processes.
- Shell environment errors are caught and returned; the live card shows the exact Shizuku failure reason.

## 0.1.0-beta10 (compiled in CI; not validated on device)
- Beta 09 test (A54): no source delivered the user's voice during the Discord call, with or without the USB headset. Ordinary apps are blocked there on this phone.
- New optional advanced mode with Shizuku (user-started through Wireless debugging; ADB shell permissions; no root, Knox untouched):
  - RekShellService runs as shell (uid 2000). The AOSP Shell package holds CAPTURE_AUDIO_OUTPUT, RECORD_BACKGROUND_AUDIO and MODIFY_AUDIO_ROUTING; since Android 14 shell may capture USAGE_VOICE_COMMUNICATION.
  - Mic captured by the shell in parallel with the app mic; after recording REK keeps the track that actually holds audio and applies AI denoise + gain offline.
  - Call + game + media playback captured through an AudioPolicy loopback that keeps playing on the device (technique from scrcpy, Apache-2.0). Friends' voices included when Android allows it.
  - Pause and recording-only mute forwarded to the shell; live meters; report shows shell start/stop results and which mic track was used.
- Shizuku drawer with status, permission request and setup steps.

## 0.1.0-beta09 (compiled in CI; not validated on device)
- Beta 08 test (A54, built-in mic, Discord call): DEFAULT delivered frames but 0% audio (silenced); VOICE_RECOGNITION delivered real audio (35% non-zero in a 3 s segment). First evidence of the user's voice during a call.
- Call chain now VOICE_RECOGNITION > DEFAULT > MIC; the source that delivered audio in a call is remembered per phone and tried first next time.
- A source that delivered audio in the current call gets 3x more time before rotating, and rotation returns to it.

## 0.1.0-beta08 (compiled in CI; not validated on device)
- Beta 07 test: during the Discord call VOICE_RECOGNITION and MIC on the USB headset delivered 0% of frames.
- Call chain is now DEFAULT > VOICE_RECOGNITION > MIC, following public reverse engineering of Glip (RootEncoder issue #2067): with an accessibility service connected, DEFAULT shares the mic with VOICE_COMMUNICATION apps.
- Microphone captured as 16-bit PCM (Glip's format) instead of float.
- REK no longer forces its record onto the call's input device; the report shows the routed device per segment.
- "Default" source selectable in the UI.

## 0.1.0-beta07 (compiled in CI; not validated on device)
- Beta 06 test (Galaxy A54, Discord, USB headset): Discord connected and friends heard the user, but the recording was digital silence for the whole call (27–66 s). REK used MIC on the built-in mic while Discord used the USB headset.
- AOSP audio policy (AudioPolicyService::updateUidStates_l) allows an accessibility app next to a privacy-sensitive call only with source VOICE_RECOGNITION while its process is top/foreground-service. During calls REK now switches to a call chain starting with VOICE_RECOGNITION.
- REK's own AudioRecord prefers the input device the call app uses (from active recording configurations, else the communication device).
- Dead-audio detection: exact-zero frames or <50% delivered samples count as silenced; rotation continues with 3/6/12/20 s intervals.
- Report: padding aggregated; per-source segments with delivered and non-zero percentages.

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
