# REK account authorization (experimental)

Not deployed. This is a short-lived, process-memory OAuth broker, not a production identity service. Run Node 20+ behind a trusted public HTTPS reverse proxy with rate limiting, disabled request/response logging for OAuth paths, and no caches. No client secrets or provider tokens are included in APKs. Build Android with the public REK_AUTH_BASE_URL environment variable (HTTPS origin only, no path). Without that variable the account panel explains that RTMP manual is available. Sessions expire within ten minutes; reconnect for later preparation. This version does not retain refresh tokens or promise persistent sign-in. Disconnect deletes the local session, not provider authorization; users can revoke grants in their platform settings.

## Register providers before enabling

Use the same HTTPS origin plus /oauth/callback/youtube, /oauth/callback/twitch, /oauth/callback/kick and /oauth/callback/tiktok respectively as registered redirect URIs. Set environment variables outside git:
- REK_AUTH_BASE_URL, PORT (optional)
- GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET (web OAuth client; YouTube Data API enabled, consent screen/test users and verification as applicable)
- TWITCH_CLIENT_ID, TWITCH_CLIENT_SECRET (confidential application)
- KICK_CLIENT_ID, KICK_CLIENT_SECRET (developer application with 2FA)
- TIKTOK_CLIENT_KEY, TIKTOK_CLIENT_SECRET (approved Web Login Kit for the broker; also register Android details as required)

Start with node server.mjs. The application opens authorization in the system browser; the server validates a one-use state and browser cookie, exchanges the code, identifies the account and exposes the authenticated destination only to the original opaque bearer session. Android never receives provider OAuth tokens. No real broadcasting is performed by this service.

YouTube: prepares a nonreusable stream and a broadcast with explicit privacy and made-for-kids selection, binds them and requests automatic start/stop on ingest. The user still confirms media projection in REK; a prepared event may exist if capture is cancelled (delete it in YouTube Studio). Twitch and Kick: update title and obtain the authorized stream key, use RTMPS; Kick response schema/ingest compatibility needs testing against a real authorized account. TikTok: profile login only; no public live-publishing entitlement has been established. Do not request video.publish as a substitute. Ask TikTok LIVE for authorized third-party publishing access and its official partner documentation. RTMP manual remains available where the account provides a supported destination.

Production gates: verify all callback settings, platform scopes, rate limits and consent/privacy requirements; real-account provider tests, token revocation/refresh, lifecycle cleanup, secure deployment, signing and app reviews. Never log secrets, URLs containing stream keys, OAuth codes or session handles. No deployment or registered credentials are provided here.

References:
- https://developers.google.com/youtube/data/live/guides/implementation/broadcasts-and-streams
- https://dev.twitch.tv/docs/authentication/getting-tokens-oauth/
- https://dev.twitch.tv/docs/api/reference/#get-stream-key
- https://github.com/KickEngineering/KickDevDocs
- https://developers.tiktok.com/docs/en/login-kit-overview/

TikTok automatic sign-in is deferred for this release. Do not configure TikTok credentials; manual RTMP remains available.
