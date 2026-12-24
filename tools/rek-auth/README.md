# REK account authorization broker

OAuth broker for YouTube, Twitch and Kick live setup. Android never receives
provider tokens or client secrets; it holds only an opaque broker session
handle (persisted on-device encrypted under AndroidKeyStore). This service
holds provider refresh tokens server-side, refreshes access tokens itself,
and revokes provider access on disconnect. It never relays media.

**Not deployed and not validated against real provider accounts.** Do not
claim login works until every item in "Real-account validation" passes.

## Session model

- Pending browser authorization: 10 minutes, one-use state + browser cookie
  binding, PKCE S256 for all three providers.
- Connected session: 30 idle days sliding, 90-day absolute cap. Android
  renews by calling `GET /v1/session`; prepare also renews.
- Refresh: server-side `grant_type=refresh_token`, single-flight per session,
  rotated refresh tokens are stored, explicit provider 401 forces one refresh
  + retry, `invalid_grant`/revocation deletes the session and returns
  `reauth_required`. Twitch tokens are validated hourly as Twitch requires.
- Disconnect (`DELETE /v1/session`) revokes at the provider first
  (Google `/revoke`, Twitch `/oauth2/revoke`, Kick `/oauth/revoke`), then
  deletes locally either way and reports `{ok, revoked}`.
- Errors are stable codes, never provider bodies: `invalid_request`,
  `provider_not_configured`, `session_expired`, `reauth_required`,
  `scope_missing`, `no_channel`, `live_not_enabled`, `quota_exceeded`,
  `rate_limited`, `category_not_found`, `unsupported_ingest`,
  `provider_forbidden`, `provider_rejected`, `provider_unavailable`,
  `not_ready`, `not_found`.

## Persistence (required in production)

Connected sessions survive restarts only with the encrypted store:

- `REK_AUTH_STORE_PATH`: file on a persistent volume, single instance only.
  AES-256-GCM encrypted, atomic replace, mode 0600, session handles stored
  only as SHA-256 hashes. Prepared destinations (which contain a stream key)
  are inside the same encrypted file and expire after 24 h.
- `REK_AUTH_STORE_KEY`: base64 of exactly 32 random bytes, from the host
  secret manager, never in git. Losing or changing it invalidates every
  stored session (users reconnect; nothing else breaks).
- `NODE_ENV=production` refuses to start without both. Without them the
  broker still runs for local tests, memory-only, and `/healthz` reports
  `"persistent": false`.

This is a single-replica design. Do not run two instances against one store
file; scaling out needs a real database with the same encryption-at-rest and
hash-only handle rules.

## Deployment requirements

- Node 20+, process bound to `127.0.0.1:$PORT` (default 8788) behind a
  trusted HTTPS reverse proxy on the exact public origin in
  `REK_AUTH_BASE_URL` (origin only, no path, no trailing slash).
- Proxy: valid TLS certificate, HSTS, rate limiting on `/v1/connect/*` and
  `/oauth/callback/*`, request body size cap, and **access logs disabled or
  stripped of query strings, cookies and Authorization headers** (Kick
  revocation carries the token as a query parameter, per Kick's docs; OAuth
  codes also travel in callback query strings).
- No response caching anywhere. Secrets only in the host environment/secret
  manager. Back up the encrypted store file; back up the store key
  separately. Monitor `/healthz` (reports persistence + which providers are
  configured, no secrets).
- Build Android with repository variable `REK_AUTH_BASE_URL` set to the same
  public origin (public value, not a secret; empty = manual RTMP only).

## Provider registration

Register these exact redirect URIs (replace the origin with yours):

- `https://AUTH_ORIGIN/oauth/callback/youtube`
- `https://AUTH_ORIGIN/oauth/callback/twitch`
- `https://AUTH_ORIGIN/oauth/callback/kick`

Environment (see `.env.example`): `GOOGLE_CLIENT_ID/SECRET`,
`TWITCH_CLIENT_ID/SECRET`, `KICK_CLIENT_ID/SECRET`. A provider with missing
credentials returns `provider_not_configured`; the others keep working.

### YouTube (Google Cloud)

1. Create/select a Google Cloud project; enable **YouTube Data API v3**.
2. Google Auth Platform: branding (app name, support email, logo), audience
   **External**, data access scope only
   `https://www.googleapis.com/auth/youtube.force-ssl`.
3. Create an OAuth client of type **Web application**; add the exact redirect
   URI above. No JavaScript origins are needed.
4. While the app is in **Testing**, only listed test users can connect and
   Google refresh tokens expire after 7 days — long sessions only work after
   publishing. Publishing with this sensitive scope requires Google OAuth
   verification: verified domain in Search Console, privacy policy and terms
   URLs on that domain, per-scope justification and a demo video of the
   consent + live-setup flow.
5. Default YouTube quota applies to the whole project (all users combined).
   More quota requires the YouTube API Services audit/quota extension form.
6. The connecting channel must have live streaming enabled (phone-verified;
   first activation can take up to 24 h) or prepare returns
   `live_not_enabled`.
7. Flow: `access_type=offline` + `prompt=consent` (refresh token), channel
   identification, non-reusable `liveStreams` insert (RTMPS ingestion
   address + stream name), `liveBroadcasts` insert with explicit title,
   description (max 5000), privacy and `selfDeclaredMadeForKids`, bind,
   `enableAutoStart/Stop`. Failed prepares delete the broadcast/stream
   best-effort; a prepared-but-cancelled event must be deleted in YouTube
   Studio.

### Twitch (Developer Console)

1. Twitch account with 2FA; register an application, client type
   **Confidential**, add the exact redirect URI above, copy Client ID and
   generate a Client Secret.
2. Scopes are requested by the broker, not configured in the console:
   `channel:read:stream_key` + `channel:manage:broadcast`. Both are checked
   on the validation endpoint at connect and hourly afterwards.
3. `force_verify=true` so the user can pick the right account. Title max 140
   chars; optional category is resolved by exact name via Helix
   `search/categories` to `game_id`, then `PATCH /helix/channels`; stream key
   from `GET /helix/streams/key`; ingest
   `rtmps://ingest.global-contribute.live-video.net/app`.

### Kick (Developer settings)

1. Kick account with 2FA enabled; create a developer application in account
   developer settings, add the exact redirect URI above, copy Client ID and
   Client Secret. No webhook is needed for login/live setup.
2. OAuth 2.1 with mandatory PKCE S256. Scopes: `user:read`, `channel:read`,
   `channel:write`, `streamkey:read`.
3. Title via `PATCH /public/v1/channels` `stream_title`; optional category
   resolved by exact name via `GET /public/v2/categories` to `category_id`;
   stream URL/key read back from the channel's `stream` object (only present
   with `streamkey:read` on the owner's channel). If the API omits the URL,
   the documented global RTMPS ingest is used as fallback — verify against a
   real account before trusting it.

TikTok is intentionally not implemented here: no public third-party LIVE
publishing entitlement has been established. Manual RTMP remains available.

## Privacy policy must disclose

Refresh-token storage encrypted on the broker, 30-day idle / 90-day absolute
retention, deletion + provider revocation on disconnect, prepared stream
keys encrypted for up to 24 h for idempotent retries, account/channel name
storage, and that Google/Twitch/Kick receive the OAuth requests. Link the
platforms' connected-apps pages for manual revocation.

## Real-account validation (all required before calling this working)

For each provider, with a real channel and a private/unlisted test first:
connect, wrong-account selection, denied consent, prepare with/without
category, wrong category name, actual RTMPS ingest reaching the platform,
stop, reconnect after app restart, reconnect after broker restart, access
token expiry refresh, disconnect + confirm grant gone in platform settings,
revoke from platform settings + confirm REK asks to reconnect, and (YouTube)
privacy/kids values visible in YouTube Studio plus quota behavior. Also
verify the proxy logs contain no codes, tokens, cookies or stream keys.

## References

- https://developers.google.com/identity/protocols/oauth2/web-server
- https://developers.google.com/youtube/data/live/reference/rest/v3/liveBroadcasts/insert
- https://developers.google.com/youtube/data/guides/quota_and_compliance_audits
- https://dev.twitch.tv/docs/authentication/getting-tokens-oauth/
- https://dev.twitch.tv/docs/api/reference/#get-stream-key
- https://github.com/KickEngineering/KickDevDocs
