# REK Kick chat relay

This optional single-channel service relays official signed Kick webhooks to REK. It is not a streaming server. No provider credential is embedded in the APK, and no chat history is written to disk.

## Setup

1. Use Node.js 22 or later on a trusted host with a public HTTPS reverse proxy. Bind the relay to loopback only.
2. Register an application in Kick's developer settings. Configure its public HTTPS webhook endpoint as `https://YOUR_RELAY_HOST/kick/webhook`.
3. With the broadcaster's permission, subscribe to the official `chat.message.sent` event (version 1), and optionally the supported moderation and livestream-status events. Follow the official event subscription documentation for the required authorization and scopes. The relay verifies the event signature using Kick's official public key and filters by broadcaster ID.
4. Configure the following environment variables outside source control:
   - `KICK_BROADCASTER_ID`: the numeric ID of the authorized broadcaster.
   - `REK_CHAT_READ_TOKEN`: a private randomly generated token of 32–256 URL-safe characters. Generate one with `openssl rand -hex 32`.
   - `PORT`: optional, defaults to 8787.
5. Run `node server.mjs`. Configure the proxy to forward only `GET /messages` and `POST /kick/webhook`, preserve the exact webhook body and signature headers, require HTTPS, disable caching, redact authorization headers and avoid logging sensitive payloads. Rate-limit requests.
6. In REK, configure the Kick chat relay's public HTTPS origin and its private read token. The app polls the authenticated `/messages` endpoint. This token is distinct from the platform OAuth credential.

The service keeps at most 30 recent messages for two minutes in process memory. A restart clears history. Each relay is bound to one broadcaster; do not share a read token across unrelated users or channels.

## Validation

```sh
node --check server.mjs
node --test server.test.mjs
```

The integration tests use generated RSA keys and loopback HTTP. They check signatures, expiration, replay handling, broadcaster filtering, moderation, retention and authenticated polling. They do not substitute for an authorized end-to-end test with the real Kick service.

Official developer documentation: https://docs.kick.com/

No public server or provider subscription is created by this repository. Deployment requires a host, an authorized developer application and real broadcaster consent. Do not commit secrets, tokens or stream keys.
