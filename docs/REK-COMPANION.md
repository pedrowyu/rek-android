# REK 3.0 — Companion & Remote Camera (design proposal)

Status: pairing, remote-camera preview and single-camera live composition beta integrated; physical-device validation pending. Program preview, chat, multi-peer live and remote-control milestones remain planned.

## Flexible workspaces
The same Android app should offer a Studio host mode and a Companion mode. One host owns the actual broadcast, program composition and audio mixer. The host can pair multiple additional Android devices. A companion is not permanently tied to one role: each paired device chooses camera, program monitor, chat, remote controls, or a compatible combination. Support two-phone and three-phone setups without an artificial three-device limit; enforce practical limits based on the host's resources and network.

Examples:
- Host: gameplay + encode/upload. Companion: front/rear camera + program preview + chat.
- Host: gameplay + encode/upload. Companion A: camera. Companion B: program preview + chat + permitted scene controls.
- Host: gameplay. Two companions: camera sources; either may also display chat or the program monitor when resources allow.

Provide independent layouts: camera fullscreen; split camera/chat; split program/chat; camera + program + chat; monitor-only and control-only. Keep the camera position, size, visibility and cropping configurable on the host; companion UI must never be included in camera frames. Prioritize the host stream if companion load rises.

## Local program monitor and cameras
- Preview the actual composited program (scenes, overlays, avatars, cameras and transitions), not a second screen capture. Use a lower-resolution/bitrate copy of the host program; avoid exposing stream keys or relying on delayed public platform playback.
- Camera mode sends video only by default. Optional remote mic requires separate explicit permission and a separate host mixer source. Mute companion program audio by default to avoid feedback.
- Pair and operate over Wi-Fi/LAN or compatible hotspot. Use adaptive resolution, bitrate and frame rate, bounded jitter buffers, and disconnect recovery. Show camera/monitor status and measured delay. Start with a private local test; evaluate WebRTC or equivalent low-latency encrypted media before choosing implementation.
- External UVC/IP camera input is a separate compatibility path. Never imply that a device or camera is supported without testing.

## Chat
Support chat as an independent optional panel through platform-supported APIs/authentication or approved embed mechanisms. Each platform has different capabilities, scopes, eligibility, and moderation policies. Read-only first; authorized posting/moderation only with explicit scopes and actions. Support switching streams and combined chat where allowed, clearly labeling the origin. Keep chat credentials separate from the RTMP stream key. Local camera/monitor should work even when chat is unavailable. Never scrape private chats or expose access tokens.

## Pairing, trust and controls
Host starts an explicit pairing window, shows an expiring QR/code, and approves each device and its requested roles. Authenticate encrypted media/control connections with a per-session secret and distinct peer identity; reject expired/replayed codes. No public listener or mandatory relay/cloud. Do not assume a local network is trusted. Show connected devices, roles, connection status and revoke/disconnect controls. Camera capture requires Android permission and visible on-device controls; no hidden or remotely triggered camera recording without affirmative local consent.
Use least-privilege roles: preview/chat do not grant control; scene changes and mixer actions are separate opt-in capabilities; never share the stream key. Sensitive operations (start/end broadcast, permissions, recording changes) require host confirmation. Stop media and revoke credentials at end of session.

## Acceptance and delivery order
1. Host/companion discovery, authenticated pairing, revocation, disconnect and secure local transport.
2. One companion camera and one actual composited program monitor, combined camera + monitor layout.
3. Multi-peer and per-device layouts (including three phones), load adaptation and independent role permissions.
4. Chat integration by platform and optional remote scene/mixer controls.
5. Validate with two and three Android devices, hotspot and shared Wi-Fi, camera permission denied, reconnect, expired QR, revoked peer, network loss, orientation, audio feedback, latency, thermal load and long-session stability. Keep the standard recorder and existing live pipeline unaffected.

## Related Live Studio roadmap
OBS-style cut, fade, swipe and custom stinger transitions; browser sources for donation alerts/Pix widgets, chat and goals; custom images and positioning; native facecam; audio-reactive PNGTuber; VTuber tracking and model import (2D/3D as feasible); USB/IP cameras. Keep all compatible recording audio controls available in live sessions, including microphone priority Solo/Call and Basic/Mixer/Advanced volume behavior. All features remain free, without mandatory watermark, paid subscription or mandatory intermediate server. Treat all unimplemented or untested integrations as planned, not available.

## Pairing-only beta implementation

Open Companion from Studio while neither recording nor streaming. Choose the host's private IPv4 interface, start an ephemeral TLS listener, and copy the one-use invitation to the other device (same Wi-Fi/hotspot). The invitation includes a 128-bit random secret and SHA-256 certificate pin; expires after two minutes and is consumed after successful authentication. The client verifies the host certificate before sending the secret, then waits up to 45 seconds for host approval. The host can decline or revoke each connection; the client measures round-trip PING/PONG time. Eight simultaneous sockets bound resource usage, including unapproved requests. No media, chat, stream keys or remote commands are transmitted. Closing the panel, leaving the Activity foreground, starting capture or ending the session closes sockets. QR scanning, background service lifecycle, media transport and reconnect remain future steps. Verify Android Keystore TLS compatibility, same-network/hotspot access, expiry/replay, rejection, revocation, and network loss on real devices. Treat the copied invite as a secret; clipboard access depends on Android/keyboard and users should clear it after transfer.

## Foreground remote-camera preview beta (protocol v2)

After TLS pairing and host approval, the host separately authorizes receiving camera video from each peer. The companion explicitly grants camera permission before pairing (optional) and presses Start camera sharing; nothing starts the camera remotely. Camera2 supplies rotated front/rear frames at up to 640x480 equivalent and 10 FPS, compressed as bounded JPEGs (256 KiB maximum) on its worker. The authenticated TLS connection uses one frame per acknowledged request, no audio, and a latest-only queue. The host bounds JPEG dimensions and frame rate and decodes only the selected peer's preview off the UI thread. Revocation, disconnect, explicit stop or leaving the foreground clears frames and closes capture; stale previews expire after 1.8 seconds. Both devices must use the new protocol version. This preview is not yet composited into the live video. It cannot remain connected while a broadcast is active. QR, media service lifetime, optimized codecs, adaptation and actual program preview remain pending. Physical tests should cover permission refusal, foreground/background, camera switch before capture, stop/revoke, malformed frames, rate limits, TLS identity, thermal load and packet delay.

## Remote camera in Live Studio (protocol v3)

The Companion sender must explicitly enable Allow public broadcast before starting camera sharing; preview-only JPEGs are never accepted for composition. Stop sharing to revoke consent. On the host, choose an authorized peer in Live Studio and confirm the broadcast. A single-use in-process lease transfers the selected host connection from the foreground Activity to the live service during MediaProjection consent, with a two-minute timeout and cancellation cleanup. Pairing closes and other peers disconnect in this beta. The host stays connected during gameplay, while the sender keeps the Companion panel open in the foreground. The bounded decoder polls fresh authorized frames and feeds a dedicated OpenGL layer above local facecam and below browser source. Placement, scale, opacity and visibility are adjustable during live. Missing/stale (1.2 s), preview-only or disconnected frames blank the layer; hiding preserves the network connection, disconnecting closes it. Ending the live closes the lease. Both normal and Shizuku streams and local MP4 use the same composition. Both phones need protocol v3. No remote microphone, multi-camera, reconnect, QR or actual program preview yet. On-device verification is required, including consent and revocation, canceled permissions, background host, sender foreground loss, layer hiding, RTMP and local MP4, latency and thermals. Prior v2 limitations apply only to that historical milestone.
